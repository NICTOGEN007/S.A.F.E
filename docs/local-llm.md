# Running the AI model locally (Ollama)

By default the assistant uses a model running on your own machine through
[Ollama](https://ollama.com): no API key and no per-question cost. Claude is
still built in; switch back any time (see the end of this page).

## 1. Install Ollama (CachyOS / Arch)

Pick the package for your graphics card:

```bash
sudo pacman -S ollama-cuda    # NVIDIA
sudo pacman -S ollama-rocm    # AMD
sudo pacman -S ollama         # no GPU (CPU only, slower)
```

## 2. Settings that matter for this assistant

```bash
sudo systemctl edit ollama
```

Add these lines between the comments, then save:

```ini
[Service]
Environment="OLLAMA_CONTEXT_LENGTH=8192"
Environment="OLLAMA_KEEP_ALIVE=-1"
```

- `OLLAMA_CONTEXT_LENGTH`: the assistant sends its instructions, tool
  descriptions, your saved facts and today's conversation with every
  question. Ollama's default context is smaller than that, and it cuts
  overflow silently, so the model would forget its instructions.
- `OLLAMA_KEEP_ALIVE=-1`: keeps the model loaded. Otherwise the first question
  after five idle minutes waits several seconds while it reloads.

```bash
sudo systemctl enable --now ollama
```

## 3. Download a model

The model must be good at **tool calling**, because that's how it saves
memories, notes and reminders.

| Model | Download | Needs | Notes |
|---|---|---|---|
| `qwen2.5:3b` | 2 GB | CPU or 4 GB VRAM | Fast, but forgets to use tools more often |
| `qwen2.5:7b` (default) | 4.7 GB | 6-8 GB VRAM, or a fast CPU | Good balance |
| `llama3.1:8b` | 4.9 GB | 6-8 GB VRAM | Good alternative |
| `qwen2.5:14b` | 9 GB | 12 GB+ VRAM | Noticeably smarter, slower |

```bash
ollama pull qwen2.5:7b
```

If you choose another model, set its name in `secure.config`:

```toml
[llm.ollama]
model = "qwen2.5:7b"
```

## 4. Check it

```bash
python -m tools.check_setup
python -m tools.text_client "remember that my favourite colour is green"
python -m tools.text_client "what's my favourite colour?"
```

The timings show how quickly the first sentence arrives. On a GPU expect
well under a second; on a CPU, a few seconds.

To try the model without the server (and see its tool calls and token
counts), use `python -m tools.debug llm`; see [debugging.md](debugging.md).

## Starting everything

On a single machine, `./start.sh` starts the server in the background and the
voice client in the terminal; Ctrl+C stops both. `./start.sh --check` runs
the setup check first, `--text` lets you type instead of talking, and
`--server` starts only the server. The server's log is in
`data/logs/server.log`.

## Web search

Claude's built-in search doesn't work with local models, so the default is
`[search] provider = "duckduckgo"`: free and keyless (`uv pip install ddgs`,
already in `server/requirements.txt`). DuckDuckGo can rate-limit; if that
happens, use Tavily's free 1,000 searches a month (`provider = "tavily"` and
`TAVILY_API_KEY` in `.env`).

## If something's off

- **It doesn't remember things or create reminders:** the model isn't calling
  the tools. Try a bigger model, or one from the table.
- **Errors mentioning tools:** some models can't use tools at all. Set
  `tools = false` under `[llm.ollama]`. It will still chat, but memory and
  reminders won't work.
- **Slow or out of memory:** use a smaller model. Lowering
  `[assistant] history_turns` (e.g. to 10) also makes each request smaller.
- **Long rambling answers:** `max_tokens` under `[llm.ollama]` caps them (400
  by default).
- **Ollama on another computer** (e.g. a gaming PC on your network): set
  `base_url = "http://<that-pc>:11434/v1"` and, on that PC, add
  `Environment="OLLAMA_HOST=0.0.0.0"` to the Ollama service. Only do this on
  a trusted network: Ollama has no password.

## Switching back to Claude

```toml
[llm]
provider = "claude"

[search]
provider = "builtin"     # optional: Claude's own search
```

Then add `ANTHROPIC_API_KEY` to `.env`. Nothing else changes: memory,
reminders and the voice all work the same with either model.
