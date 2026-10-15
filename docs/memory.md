# Memory and reminders

Everything the assistant remembers is in four JSON files on the VPS, in
`data/memory/` (set by `[memory] dir` in `secure.config`). The folder is
readable only by the server user (`700`, files `600`) and is never committed
to git.

| File | Holds | How things get in | What the AI sees |
|---|---|---|---|
| `facts.json` | Lasting facts about you | The AI saves them on its own and says it will remember | All facts, in every request |
| `notes.json` | Things you dictate | "Note that..." | Only what it finds with `search_notes` |
| `reminders.json` | Reminders, pending and past | The AI reads back the text and time; saved after you say yes | What it lists with `list_reminders` |
| `conversation.json` | Today's chat | Every exchange | The last `history_turns` (20) turns |

The conversation starts fresh each day at `day_starts_at` (4 AM), so a chat
at 1 AM still counts as the previous day. It survives server restarts.
Facts, notes and reminders are never reset.

## Example contents

```json
{
  "version": 1,
  "facts": [
    {"id": "f1", "text": "User's sister is Aisha",
     "created": "2026-10-15T09:12:00+05:30", "updated": "2026-10-15T09:12:00+05:30"}
  ]
}
```

```json
{
  "version": 1,
  "reminders": [
    {"id": "r1", "text": "Call the bank", "due": "2026-10-16T15:00:00+05:30",
     "repeat": null, "status": "pending", "created": "...", "delivered": null}
  ]
}
```

`status` is `pending`, `delivered` or `cancelled`. `repeat` is `null`,
`"daily"` or `"weekly"`.

## Editing by hand

You can open the files and edit them while the server runs. Changes are
picked up on the next request.

- Every save writes a temporary file and swaps it in, so a crash can't leave a
  half-written file. The previous version is kept as `<name>.json.bak`.
- If a hand edit breaks the JSON, the server keeps using the last good copy
  and refuses to save to that file. This means your edit isn't overwritten.
  The AI will say it couldn't save. Fix the file, or restore it from `.bak`.
- If a file is corrupt when the server starts, it won't start, and the error
  names the file.

## What you can say

| You say | What happens |
|---|---|
| "My sister's name is Aisha." | Saved as a fact: "I'll remember that." |
| "What do you know about me?" | Reads back your facts |
| "Actually, she goes by Ash now." / "Forget my sister's name." | Updates or deletes the fact |
| "Note that the spare key is under the blue pot." | Saved as a note |
| "Where did I say the spare key was?" | Searches notes |
| "Remind me to call the bank tomorrow at 3." | "I'll remind you to call the bank on Friday at 3 PM. Okay?" → "Yes" → saved |
| "Remind me to take medicine every day at 9 PM." | Repeating reminder (`daily` or `weekly`) |
| "What reminders do I have?" / "Cancel the bank reminder." / "Snooze that for 10 minutes." | Lists, cancels or snoozes |

The AI is told not to save passwords, PINs or card numbers as facts.

## How reminders are delivered

A scheduler on the server checks every `check_interval_s` (15 seconds) for
due reminders. Each one is:

1. **Spoken on every connected Pi.** If you're in the middle of talking to it,
   the reminder plays right after the reply.
2. **Sent through the notifier.** Set `[notify] provider = "telegram"` so
   reminders reach your phone too. The default, `console`, only writes to the
   server log.

A reminder is marked delivered once at least one of those worked; otherwise
it retries on the next check. Reminders that came due while the server was
down are delivered when it starts, as "Missed reminder from 3 PM: ...".

## Limits (in `secure.config`)

`max_facts` (200), `max_fact_chars` (300), `max_notes` (1000),
`max_note_chars` (2000) and `[reminders] max_pending` (200). Facts are sent
with every request, so their limit keeps each request small and cheap. When
memory is full, the AI asks you which fact to forget.

## Which AI providers support memory

Memory works through tool calling. `claude` and `openai_compatible`/`ollama`
support it. Small local models are often unreliable at tool calling. If yours
errors, set `tools = false` in its config section; chat still works, but memory
won't. `echo` and the placeholders don't use memory.

## Backups

Copy `data/memory/` somewhere safe from time to time, e.g. a nightly
`tar czf memory-$(date +%F).tgz data/memory`. It's the only copy of what the
assistant knows about you.
