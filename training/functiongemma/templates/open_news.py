import random

from ._base import Example, expand_all, pick, keywords_ok
from ..noise import add_noise, wrap_flavour

TOOL = "open_news"
WEIGHT = 1.8

# topic -> words people use for it
TOPIC_WORDS = {
    "world": ["world", "global", "international", "world affairs", "global"],
    "tech": ["tech", "technology", "gadget", "it", "tech"],
    "science": ["science", "scientific", "space and science", "research", "science"],
    "jobs": ["jobs", "job", "career", "careers", "employment", "hiring", "job market", "layoffs"],
}

WITH_TOPIC = [
    "{open|show|go to|take me to|bring up} the {T} news",
    "{open|show|read|get} {T} news",
    "{T} news {please|now|open|}",
    "{show|open|give} me {T} {news|stories|headlines}",
    "{show|open} {the |}news {about|on|for} {T}",
    "{i want|i'd like|let me see|let me read} {T} {news|headlines|stories}",
    "{what's|whats} {the |}{latest|new} in {T}",
    "{news|stories} {about|on} {T}",
    "{open|go to} the news tab {on|for} {T}",
    "{T} {headlines|stories}",
    "{can you|could you|please} {open|show} {T} news",
    "{any|latest|new} {T} {news|headlines|stories}{ today|}",
    "{T} {khabar|news} {dikhao|kholo|open karo}",
    "{switch|go} to {T} {news|stories|headlines}",
    "{pull up|bring up} {the |}{T} {news|headlines}",
    "{show me|let me see} {T} news",
    "{what's|whats} the {latest|new} {T} news",
    "{show|give} me the {latest|newest} {T} {news|headlines|stories}",
]
NO_TOPIC = expand_all([
    "{open|show|go to|take me to} the news",
    "{open|show} {my |}news {tab|page|feed|}",
    "news {please|now|open|tab|}",
    "{show|give} me the {news|headlines|stories}",
    "{i want to|let me|i'd like to} {read|see|check} the news",
    "{what's|whats} in the news",
    "{open|go to} the news tab",
    "{read|check} {the |}{news|headlines}",
    "{can you|could you|please} {open|show} the news",
    "{news|khabar} {kholo|dikhao|open karo}",
    "{bring up|pull up} the {news|headlines}",
    "{today's|todays} {news|headlines}",
    "{pull up|bring up|open up} the {latest |}{news|headlines}",
    "{show me|give me|let me see} the {latest |}{news|headlines}",
    "{what's|whats} the {latest |}news",
    "{show me|let me see} what's in the news",
    "{pull up|show|open} the news {tab|page|}",
])


def _topic_surface(ctx, topic):
    return pick(ctx, TOPIC_WORDS[topic])


def generate(ctx):
    rng = ctx.rng
    if rng.random() < 0.7:
        topic = rng.choice(list(TOPIC_WORDS))
        word = _topic_surface(ctx, topic)
        tpl = pick(ctx, expand_all(WITH_TOPIC))
        text = tpl.replace("{T}", word)  # "{T}" has no '|', so expand() leaves it as a slot
        args = {"topic": topic}
        prot = [word]
    else:
        text = pick(ctx, NO_TOPIC)
        args, prot = {}, []
    text = wrap_flavour(text, rng, 0.25)
    return Example(TOOL, args, add_noise(text, rng, prot))


def validate_paraphrase(text, args):
    low = text.lower()
    if not keywords_ok(text, r"news|headline|stories|khabar"):
        return False
    t = args.get("topic")
    if t:
        words = {"world": r"world|global|international", "tech": r"tech|gadget|\bit\b", "science": r"science|scientific|research|space",
                 "jobs": r"job|career|employ|hiring|layoff"}[t]
        import re
        return bool(re.search(words, low))
    return True
