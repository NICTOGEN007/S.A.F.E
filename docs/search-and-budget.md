# Web search and spending caps

## Web search

Ask about anything recent, such as news, weather, scores, prices or opening
hours. The AI decides when a question needs a search, then answers in a
sentence or two without reading out links.

Choose how it searches in `secure.config`:

```toml
[search]
provider = "builtin"
```

| Provider | Key | Cost | Notes |
|---|---|---|---|
| `builtin` (default) | none extra | $0.01 a search + tokens | Claude searches by itself. Best answers. Only works with `[llm] provider = "claude"` |
| `tavily` | `TAVILY_API_KEY` | 1,000 free a month, then about $0.008 | Made for AI assistants. Works with any AI model |
| `brave` | `BRAVE_API_KEY` | Check Brave's current plans | Independent index |
| `searxng` | none | Free | Self-hosted, see below |
| `duckduckgo` | none | Free | `pip install ddgs`. Unofficial, so it can be rate-limited or break |
| `none` | | | No web search |
| `serpapi`, `exa` | | | Placeholders: fill in `server/providers/search/<name>.py` |

**After switching**, run `python -m tools.check_setup`. It runs a test search
with any provider except `builtin`. Add `--search` to test `builtin` as well;
that costs about 3 cents.

**With a local AI model or Gemini**, use a separate provider such as `tavily`.
The AI then calls a `web_search` tool the server runs. Small local models may
not use tools reliably.

**Built-in search options** go in `[search.builtin]`:

- `max_uses` is the maximum number of searches per question.
- `allowed_domains` limits results to the sites you trust.
- `user_location` makes "near me" and weather searches local.
- `version`: newer versions filter results more cleverly but are slower.

### Running SearXNG on the VPS (free, private)

```bash
docker run -d --name searxng --restart unless-stopped -p 127.0.0.1:8888:8080 \
  -v /opt/searxng:/etc/searxng searxng/searxng
# In /opt/searxng/settings.yml, under "search:", set:  formats: [html, json]
docker restart searxng
```

Then set `[search] provider = "searxng"`.

### Writing your own search provider

Write a class with `async search(query, max_results) -> list[SearchResult]`
(see `server/providers/search/base.py`). Select it with
`provider = "my_module:MySearch"`, as described in [providers.md](providers.md).

## Spending caps

The server estimates what every request costs and keeps a running total for
each day:

- **AI model:** tokens × price per million tokens, for each model
- **Speech-to-text:** minutes of audio × price per minute
- **Text-to-speech:** characters spoken × price per 1,000
- **Web search:** searches × price per search

```toml
[budget]
daily_usd = 2.00       # 0 = no limit
monthly_usd = 30.00
warn_at_percent = 80
```

**When a limit is reached:**

- The assistant answers every request with "I've reached today's spending
  limit...". It doesn't call any paid service; the Pi says the message in its
  offline voice.
- **Reminders keep working.** They're cheap, and missing one is worse than a
  few cents.
- The daily limit resets at midnight in your `timezone`. The monthly limit
  resets on the 1st.

**Notifications:** you get one notification (e.g. Telegram) the first time a
day or month passes `warn_at_percent`, and one when it reaches the limit.

**Checking spending:**

- Ask "How much have you cost today?"
- Run `python -m tools.usage`, or `python -m tools.usage --days 30`, for a
  day-by-day table.
- The raw totals are in `data/usage.json`.

### Prices

Prices live in `[budget.prices]` and come pre-filled for the default providers.
Providers change their prices, so check them now and then.

```toml
[budget.prices.llm."claude-opus-5-5"]   # USD per million tokens
input = 4.00
output = 20.00
cache_read = 0.20
cache_write = 5.00

[budget.prices.stt]       # per minute of audio
deepgram = 0.0077   # live (streamed) audio; about 0.0043 if [client] stream_audio = false

[budget.prices.tts]       # per 1,000 characters
piper = 0.0
openai = 0.015

[budget.prices.search]    # per search
builtin = 0.01
```

- Models are matched by name, or by the start of the name, so
  `claude-opus-5-5` also covers dated versions.
- Anything with no price counts as free. The server log, `check_setup` and
  "how much have you cost" all list what wasn't counted.
- For a local model, you don't need to add a price; it costs nothing per
  request.

### Typical cost of one question with Claude Opus 5.5

| Step | Rough cost |
|---|---|
| Speech-to-text (5 s, Deepgram live) | $0.0006 |
| AI: about 3,000 input tokens (instructions, facts, today's chat) and 60 output tokens | about $0.013 |
| Text-to-speech (Piper, on your VPS) | free ($0.002 with OpenAI's voice) |
| A web search, when needed | $0.01, plus about $0.02 for reading the results |

So expect 1 to 2 cents a question, and 3 to 5 cents with a search. The input
grows as the day's conversation gets longer, because the last 20 turns are
sent each time. Lowering `history_turns` makes each request cheaper. To cut
costs further, switch `model` to `claude-sonnet-5-5` or `claude-haiku-5-5` in
`[llm.claude]`.

### Limits of the estimate

- It's an estimate from your configured prices. Your providers' dashboards
  are the real bill, so set a monthly spending limit in the Anthropic console
  (and the others) as a backstop.
- A single request that is already running finishes even if it crosses the
  limit. The limit applies from the next request.
- With refusal fallbacks on, a declined request may be retried on another
  model. It's priced by the model name the API reports, so give that model a
  price too.
