"""Reads the app's own feed list out of NewsFeeds.kt at run time (never copied) and fetches real public RSS."""
from __future__ import annotations

import html
import re
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

import requests

from .tools import REPO_ROOT

NEWS_FEEDS_KT = (REPO_ROOT / "android/app/src/main/java/com/studyplanner/app/news/NewsFeeds.kt")
_FEED_RE = re.compile(r'NewsFeed\(\s*"([^"]+)"\s*,\s*"(https?://[^"]+)"\s*,\s*NewsTopic\.(\w+)')


@dataclass
class Feed:
    name: str
    url: str
    topic: str


@dataclass
class Story:
    title: str
    source: str
    snippet: str
    link: str
    topic: str


def parse_feed_list(kt_path: Path | str = NEWS_FEEDS_KT) -> list[Feed]:
    text = Path(kt_path).read_text(encoding="utf-8")
    feeds = []
    for name, url, topic in _FEED_RE.findall(text):
        feeds.append(Feed(name, url, topic.lower()))
    return feeds


_TAG = re.compile(r"<[^>]+>")
_WS = re.compile(r"\s+")


def clean_text(s: str | None) -> str:
    if not s:
        return ""
    s = html.unescape(s)
    s = _TAG.sub(" ", s)
    s = html.unescape(s)
    return _WS.sub(" ", s).strip()


def _local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def parse_rss(xml_bytes: bytes, source: str, topic: str) -> list[Story]:
    """Parses RSS 2.0, RDF and Atom into Stories (title + snippet). Bad XML gives an empty list."""
    try:
        root = ET.fromstring(xml_bytes)
    except ET.ParseError:
        return []
    out = []
    for item in root.iter():
        if _local(item.tag) not in ("item", "entry"):
            continue
        fields = {}
        for ch in item:
            name = _local(ch.tag)
            if name == "link":
                fields.setdefault("link", ch.get("href") or (ch.text or ""))
            elif name in ("title", "description", "summary", "encoded", "content"):
                fields.setdefault(name, ch.text or "")
        title = clean_text(fields.get("title"))
        snippet = clean_text(fields.get("description") or fields.get("summary") or "")
        body = clean_text(fields.get("encoded") or fields.get("content") or "")
        if not title:
            continue
        out.append(Story(title, source, snippet[:300], fields.get("link", "").strip(), topic))
        out[-1].body = body  # type: ignore[attr-defined]
    return out


def fetch_stories(feeds: list[Feed] | None = None, timeout: int = 15, per_feed: int = 12) -> list[Story]:
    feeds = feeds or parse_feed_list()
    stories: list[Story] = []
    for f in feeds:
        try:
            r = requests.get(f.url, timeout=timeout, headers={"User-Agent": "Mozilla/5.0 (training data fetch)"})
            r.raise_for_status()
        except requests.RequestException:
            continue
        stories.extend(parse_rss(r.content, f.name, f.topic)[:per_feed])
    return stories


def fetch_article_text(url: str, timeout: int = 15, max_chars: int = 6000) -> str:
    """Best-effort plain text of an article page (paragraphs only). Empty string on any failure."""
    try:
        r = requests.get(url, timeout=timeout, headers={"User-Agent": "Mozilla/5.0 (training data fetch)"})
        r.raise_for_status()
    except requests.RequestException:
        return ""
    paras = re.findall(r"<p[^>]*>(.*?)</p>", r.text, flags=re.S | re.I)
    text = "\n\n".join(p for p in (clean_text(x) for x in paras) if len(p.split()) >= 8)
    return text[:max_chars]
