"""Spending caps: estimates what each request costs from the prices in
secure.config, keeps a running total per day in data/usage.json, and stops
answering (except reminders) once the daily or monthly limit is reached.

The estimate is only as good as the prices you set in [budget.prices]: check
them against your providers' pricing pages. Your providers' own dashboards
remain the source of truth, so set spending limits there too.
"""

from __future__ import annotations

import asyncio
import io
import logging
import wave
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Callable
from zoneinfo import ZoneInfo

from core.registry import ConfigError
from server.memory.jsonfile import JsonFile
from server.providers.llm.base import TokenUsage
from server.providers.notify.base import Notifier

log = logging.getLogger(__name__)

CATEGORIES = ("llm", "stt", "tts", "search")
KEEP_DAYS = 400
TOKEN_FIELDS = ("input", "output", "cache_read", "cache_write")


@dataclass
class Prices:
    """USD prices from [budget.prices]. Anything without a price counts as free."""

    # model name -> {"input"|"output"|"cache_read"|"cache_write": USD per million tokens}
    llm: dict[str, dict[str, float]] = field(default_factory=dict)
    stt: dict[str, float] = field(default_factory=dict)  # provider -> USD per minute of audio
    tts: dict[str, float] = field(default_factory=dict)  # provider -> USD per 1,000 characters
    search: dict[str, float] = field(default_factory=dict)  # provider -> USD per search

    @classmethod
    def from_config(cls, table: dict[str, Any]) -> "Prices":
        def numbers(name: str) -> dict[str, float]:
            values = table.get(name, {})
            try:
                return {k: float(v) for k, v in values.items()}
            except (TypeError, ValueError, AttributeError) as exc:
                raise ConfigError(f"[budget.prices.{name}] must map provider names to numbers") from exc

        llm: dict[str, dict[str, float]] = {}
        for model, rates in table.get("llm", {}).items():
            unknown = set(rates) - set(TOKEN_FIELDS)
            if unknown:
                raise ConfigError(f'[budget.prices.llm."{model}"] has unknown keys {sorted(unknown)}; '
                                  f"use {', '.join(TOKEN_FIELDS)}")
            llm[model] = {k: float(v) for k, v in rates.items()}
        return cls(llm=llm, stt=numbers("stt"), tts=numbers("tts"), search=numbers("search"))

    def model_rates(self, model: str) -> dict[str, float] | None:
        """Exact match, else the longest configured name the model starts with
        (so "claude-opus-5-5" also prices "claude-opus-5-5-20261001")."""
        if model in self.llm:
            return self.llm[model]
        matches = [name for name in self.llm if model.startswith(name)]
        return self.llm[max(matches, key=len)] if matches else None

    def llm_cost(self, u: TokenUsage) -> float | None:
        rates = self.model_rates(u.model)
        if rates is None:
            return None
        tokens = {"input": u.input_tokens, "output": u.output_tokens,
                  "cache_read": u.cache_read_tokens, "cache_write": u.cache_write_tokens}
        # Missing cache rates fall back to the input rate.
        return sum(tokens[k] * rates.get(k, rates.get("input", 0.0)) for k in TOKEN_FIELDS) / 1_000_000


def wav_seconds(wav: bytes) -> float:
    try:
        with wave.open(io.BytesIO(wav)) as w:
            return w.getnframes() / float(w.getframerate())
    except (wave.Error, EOFError, ZeroDivisionError):
        return len(wav) / 32000  # 16 kHz, 16-bit mono


class Budget:
    def __init__(
        self,
        path: str | Path,
        timezone: str = "UTC",
        daily_usd: float = 0.0,
        monthly_usd: float = 0.0,
        warn_at_percent: float = 80.0,
        prices: Prices | None = None,
        notifier: Notifier | None = None,
        clock: Callable[[], datetime] | None = None,
    ) -> None:
        """A limit of 0 means no limit."""
        self.tz = ZoneInfo(timezone)
        self.daily_usd = daily_usd
        self.monthly_usd = monthly_usd
        self.warn_fraction = warn_at_percent / 100
        self.prices = prices or Prices()
        self._notifier = notifier
        self._clock = clock or (lambda: datetime.now(self.tz))
        self._file = JsonFile(Path(path), {"version": 1, "days": {}, "notices": {}})
        self._file.read()  # fail at startup if the file is corrupt
        self._lock = asyncio.Lock()
        self._unpriced: set[str] = set()

    # ---- reading -------------------------------------------------------------------

    def today(self) -> str:
        return self._clock().astimezone(self.tz).date().isoformat()

    def day(self, date: str | None = None) -> dict[str, float]:
        entry = self._file.read()["days"].get(date or self.today(), {})
        return {k: float(entry.get(k, 0.0)) for k in CATEGORIES}

    def spent_today(self) -> float:
        return sum(self.day().values())

    def spent_this_month(self) -> float:
        month = self.today()[:7]
        days = self._file.read()["days"]
        return sum(float(v) for date, entry in days.items() if date.startswith(month)
                   for k, v in entry.items() if k in CATEGORIES)

    def limit_message(self) -> str | None:
        """What to say when a limit is reached, or None if there's room left."""
        if self.daily_usd and self.spent_today() >= self.daily_usd:
            return (f"I've reached today's spending limit of {self.daily_usd:.2f} dollars, so I'm paused "
                    "until midnight. Reminders still work.")
        if self.monthly_usd and self.spent_this_month() >= self.monthly_usd:
            return (f"I've reached this month's spending limit of {self.monthly_usd:.2f} dollars, so I'm "
                    "paused until next month. Reminders still work.")
        return None

    def summary(self) -> str:
        def limit(value: float) -> str:
            return f" of {value:.2f} USD" if value else " (no limit)"

        parts = ", ".join(f"{k} {v:.3f}" for k, v in self.day().items() if v)
        text = (f"Today: {self.spent_today():.3f} USD{limit(self.daily_usd)}"
                f"{' (' + parts + ')' if parts else ''}. "
                f"This month: {self.spent_this_month():.3f} USD{limit(self.monthly_usd)}.")
        if self._unpriced:
            text += f" Not counted (no price set): {', '.join(sorted(self._unpriced))}."
        return text

    # ---- recording -----------------------------------------------------------------

    def _unpriced_once(self, what: str) -> None:
        if what not in self._unpriced:
            self._unpriced.add(what)
            log.warning("No price for %s in [budget.prices]; its cost is not counted", what)

    async def record_llm(self, usage: list[TokenUsage], search_provider: str = "builtin") -> None:
        llm = search = 0.0
        for u in usage:
            cost = self.prices.llm_cost(u)
            if cost is None:
                self._unpriced_once(f"model {u.model}")
            else:
                llm += cost
            if u.web_searches:
                search += self._per_unit(self.prices.search, search_provider, "search", u.web_searches)
        await self._add({"llm": llm, "search": search})

    async def record_stt(self, provider: str, wav: bytes) -> None:
        await self.record_stt_seconds(provider, wav_seconds(wav))

    async def record_stt_seconds(self, provider: str, seconds: float) -> None:
        await self._add({"stt": self._per_unit(self.prices.stt, provider, "speech-to-text", seconds / 60)})

    async def record_tts(self, provider: str, text: str) -> None:
        await self._add({"tts": self._per_unit(self.prices.tts, provider, "text-to-speech", len(text) / 1000)})

    async def record_search(self, provider: str, count: int = 1) -> None:
        await self._add({"search": self._per_unit(self.prices.search, provider, "search", count)})

    def _per_unit(self, table: dict[str, float], provider: str, kind: str, units: float) -> float:
        if provider not in table:
            self._unpriced_once(f"{kind} {provider}")
            return 0.0
        return table[provider] * units

    async def _add(self, costs: dict[str, float]) -> None:
        costs = {k: v for k, v in costs.items() if v}
        if not costs:
            return
        async with self._lock:
            today = self.today()
            data = self._file.read()
            days = dict(data["days"])
            entry = dict(days.get(today, {}))
            for k, v in costs.items():
                entry[k] = round(float(entry.get(k, 0.0)) + v, 6)
            days[today] = entry
            cutoff = (datetime.fromisoformat(today) - timedelta(days=KEEP_DAYS)).date().isoformat()
            days = {d: e for d, e in sorted(days.items()) if d >= cutoff}
            self._file.write({**data, "days": days})
        await self._maybe_notify()

    async def _maybe_notify(self) -> None:
        """Tell the user once per day/month when spending nears or reaches a limit."""
        today = self.today()
        checks = [
            ("day", today, self.daily_usd, self.spent_today(), "today's"),
            ("month", today[:7], self.monthly_usd, self.spent_this_month(), "this month's"),
        ]
        for scope, period, limit, spent, label in checks:
            if not limit:
                continue
            if spent >= limit:
                key, message = f"{scope}-limit", (
                    f"S.E.C.U.R.E reached {label} spending limit ({spent:.2f} of {limit:.2f} USD). "
                    "It is paused until the limit resets; reminders still work.")
            elif spent >= limit * self.warn_fraction:
                key, message = f"{scope}-warn", (
                    f"S.E.C.U.R.E has used {spent:.2f} of {label} {limit:.2f} USD budget.")
            else:
                continue
            async with self._lock:
                data = self._file.read()
                if data["notices"].get(key) == period:
                    continue
                self._file.write({**data, "notices": {**data["notices"], key: period}})
            log.warning(message)
            if self._notifier:
                try:
                    await self._notifier.send(message)
                except Exception as exc:
                    log.warning("Could not send the budget notice: %s", exc)
