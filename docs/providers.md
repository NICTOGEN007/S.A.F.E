# Swapping components (providers)

Every part of the assistant is a **provider** that you choose in `secure.config`.
Switching never needs a code change: edit the `provider = "..."` line and that
provider's options table, then restart.

```toml
[stt]
provider = "groq"          # was "deepgram"

[stt.groq]
model = "whisper-large-v3-turbo"
api_key_env = "GROQ_API_KEY"   # the key itself goes in .env
```

Built-in providers are imported only when selected. A package that a provider
needs (e.g. `faster-whisper`) only has to be installed if you use that provider.

## What you can swap

| Component | Section | Working | Placeholder (fill in to use) |
|---|---|---|---|
| AI model | `[llm]` | `claude`, `ollama` (local), `openai_compatible` (OpenAI, Groq, OpenRouter, LM Studio, llama.cpp, vLLM), `echo` (test) | `gemini` |
| Speech-to-text | `[stt]` | `deepgram`, `openai`, `groq`, `google_web` (free), `faster_whisper` (local, CPU), `sttd` (local, GPU) | `assemblyai`, `speechmatics`, `gladia`, `google_cloud`, `azure`, `elevenlabs` |
| Text-to-speech | `[tts]` | `piper` (free, on the VPS), `openai`, `none` (Pi speaks offline) | `elevenlabs`, `google_cloud`, `azure` |
| Notifications | `[notify]` | `telegram`, `console` | `whatsapp` |
| Web search | `[search]` | `builtin` (Claude's own), `tavily`, `brave`, `searxng`, `duckduckgo`, `none` | `serpapi`, `exa` |
| Trigger (Pi) | `[client.trigger]` | `keyboard` (press Enter) | |
| Recorder (Pi) | `[client.recorder]` | `silero_vad`, `fixed_duration` | |
| Speaker (Pi) | `[client.player]` | `sounddevice`, `none` | |
| Offline voice (Pi) | `[client.fallback_voice]` | `pyttsx3`, `print` | |

"Working" providers are implemented. `claude`, `ollama`, `openai_compatible`
and `echo` are covered by the test suite. The cloud speech providers follow
each service's documented API but haven't been tested against the live
services from this repo, so run `python -m tools.check_setup` after switching.

### Common switches

**A different voice** (free, Piper on the VPS): listen to the samples at
https://rhasspy.github.io/piper-samples/ and set the name; it downloads on the
next start. "high" voices sound better but take a little longer to generate.

```toml
[tts.piper]
voice = "en_GB-alan-medium"
speed = 1.1
```

**Local model or Claude**: the default is a local model through Ollama
(free, see [local-llm.md](local-llm.md)). For Claude:

```toml
[llm]
provider = "claude"     # and ANTHROPIC_API_KEY in .env
```

**Gemini, before its placeholder is written**: Gemini has an
OpenAI-compatible endpoint, so this works today:

```toml
[llm]
provider = "openai_compatible"

[llm.openai_compatible]
base_url = "https://generativelanguage.googleapis.com/v1beta/openai"
model = "gemini-2.5-flash"
api_key_env = "GEMINI_API_KEY"
```

**Free speech-to-text with no key**: `provider = "google_web"`. This is the same
unofficial Google API `plugins/sst.py` used. It's fine for personal use but
rate-limited.

**Local speech-to-text, two engines** (both free, no audio leaves the machine).
Switch between them by changing one line, then restart:

```toml
[stt]
provider = "sttd"            # or "faster_whisper"
```

`faster_whisper` is the simple one: `small.en` on the CPU. `sttd` is the engine
from the Speech-to-Text repo: `large-v3-turbo` on the NVIDIA GPU (about 0.3 s
for an 11 s question on an RTX 4060, against several seconds on the CPU), with
an automatic fallback to a small CPU model, hints for your own words, and
filters for text Whisper makes up from noise. Its options are in `[stt.sttd]`:

```toml
[stt.sttd]
model = "large-v3-turbo"     # downloaded once (~1.6 GB)
device = "auto"              # auto | cuda | cpu
vocabulary = ["S.E.C.U.R.E"]                 # words it should favour
replacements = { "secure" = "S.E.C.U.R.E" }  # fix words it keeps getting wrong
```

Install: `uv pip install faster-whisper nvidia-cublas-cu12 nvidia-cudnn-cu12`
(the two `nvidia` packages are only for the GPU). The model stays loaded in
memory, so it takes GPU memory (about 2 GB) all the time; with a local AI model
on the same 8 GB card, check `nvidia-smi`, or set `device = "cpu"`.
Try it alone with `python -m tools.debug stt --provider sttd`.

The offline `python main.py` mode has its own switch, `[standalone] stt = "sttd"` (or
`"faster_whisper"`), and reads the same `[stt.sttd]` options.

**Starting to listen another way**: the only built-in trigger is `keyboard`
(press Enter). To add your own (a button, a hotword, a network message), write
a class with `start(on_triggered)` and `stop()` and select it with
`[client.trigger] provider = "my_trigger:MyTrigger"`.

## Filling in a placeholder

Each placeholder file (e.g. `server/providers/stt/assemblyai.py`) has a TODO
list at the top. Implement the methods, then remove `Placeholder` from the
class's bases. Until then, selecting it stops the program at startup with a
message naming the file.

## Writing your own provider

1. Write a class with the methods of the interface below. Its `__init__`
   keyword arguments are its config options.
2. If it needs the server's shared HTTP client, add an `http` parameter and
   it will be passed in. Read secrets with
   `core.config.require_env("MY_KEY_ENV", "what it's for")`.
3. Select it in one of two ways:
   - Add it to the registry in `server/providers/__init__.py` or
     `pi_client/providers/__init__.py` to use a short name, or
   - Point at it directly without touching this repo:
     ```toml
     [stt]
     provider = "my_stt:MySTT"     # module:Class, importable from the repo root

     [stt.options]                 # passed to MySTT(**options)
     language = "en"
     ```

### Interfaces

Each folder's `base.py` is the authoritative definition.

| Component | Method(s) | Contract |
|---|---|---|
| AI model | `async generate(system, messages, tools=(), run_tool=None, on_text=None) -> LLMReply` | `messages` alternate user/assistant `{"role", "content"}`; for each tool call the model makes, `await run_tool(name, args)` and send the result back, until it answers; return `LLMReply(text)` or `LLMReply("", refused=True)`; raise on failure; optionally `await on_text(piece)` as the answer is written so the Pi can start speaking early |
| Speech-to-text | `async transcribe(wav_bytes) -> str`; optional `async transcribe_stream(chunks, sample_rate) -> str` | 16 kHz mono WAV in; `""` if nothing was said. `transcribe_stream` gets raw 16-bit PCM chunks while the user talks (live transcription); without it, streamed audio is collected and passed to `transcribe` |
| Text-to-speech | `async synthesize(text) -> bytes \| None` | WAV bytes, or `None` to let the Pi speak offline |
| Notifications | `async send(text) -> None` | raise on failure |
| Web search | `async search(query, max_results) -> list[SearchResult]` | best first; raise on failure |
| Trigger | `start(on_triggered)`, `stop()` | `start` returns at once and waits in the background, calling `on_triggered` each time the user asks to talk; `stop` releases anything held and is safe to call twice |
| Recorder | `record() -> bytes \| None`; optional `on_audio` parameter | blocks; WAV bytes, or `None` if nothing was said. A recorder that accepts `on_audio` calls it with raw 16-bit PCM pieces (at its `sample_rate`) from the moment speech starts, so they can be streamed |
| Speaker | `play_wav(wav)`, `play_cue(name)`, `stop()` | cue names: `listening`, `done`, `error`; `stop()` is called from another thread to cut playback off when you interrupt |
| Offline voice | `speak(text)` | must not raise |

Memory, the system prompt and timekeeping live in `server/agent.py` and work
the same with every AI model. A new LLM provider only has to send messages,
run the tool calls it's given (that's how memory and web search work, see
[memory.md](memory.md)), and return text. A provider that ignores `tools`
still chats; it just can't remember or search. To have spending counted, fill
`LLMReply.usage` with the tokens each request used (see
[search-and-budget.md](search-and-budget.md)).
