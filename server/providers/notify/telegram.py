"""Telegram bot messages. See docs/remote-assistant.md for getting the token and chat id."""

from __future__ import annotations

import httpx

from core.config import require_env


class TelegramNotifier:
    def __init__(
        self,
        http: httpx.AsyncClient,
        bot_token_env: str = "TELEGRAM_BOT_TOKEN",
        chat_id_env: str = "TELEGRAM_CHAT_ID",
    ) -> None:
        self._http = http
        self._token = require_env(bot_token_env, "Telegram bot token")
        self._chat_id = require_env(chat_id_env, "Telegram chat id")

    async def send(self, text: str) -> None:
        response = await self._http.post(
            f"https://api.telegram.org/bot{self._token}/sendMessage",
            json={"chat_id": self._chat_id, "text": text},
        )
        if not response.is_success:
            # Don't let the URL (which contains the token) reach the logs.
            raise RuntimeError(f"Telegram returned HTTP {response.status_code}")
