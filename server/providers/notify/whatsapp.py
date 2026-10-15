"""WhatsApp — PLACEHOLDER, not implemented yet.

TODO:
  1. Use the WhatsApp Cloud API (Meta for Developers) or Twilio's WhatsApp API.
  2. Read the access token and your phone number id/recipient from .env via require_env.
  3. POST a text message; raise on a non-2xx response.
  Note: business-initiated WhatsApp messages need an approved template.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class WhatsAppNotifier(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def send(self, text: str) -> None:
        raise NotImplementedError
