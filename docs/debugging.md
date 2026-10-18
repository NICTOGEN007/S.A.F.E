# Testing each part on its own

When something's wrong, find out which part it is. `tools.debug` runs one part
at a time, straight from `secure.config` and `.env`, **without starting the
server**. Run these from the repo folder with the venv's Python (on fish:
`source venv/bin/activate.fish` first, or use `venv/bin/python`).

| What | Command | Shows |
|---|---|---|
| AI model | `python -m tools.debug llm "what's 2+2?"` | the answer as it streams, tool calls and results, time to first words, tokens, cost |
| AI chat | `python -m tools.debug llm` | the same, typing several messages; the conversation is kept |
| Text-to-speech | `python -m tools.debug tts "Hello there"` | how long it took; plays it and saves `data/debug/tts.wav` |
| Speech-to-text | `python -m tools.debug stt` | records you from the mic and prints what it heard |
| Speech-to-text, file | `python -m tools.debug stt question.wav` | transcribes a WAV file |
| Speech-to-text, no mic | `python -m tools.debug stt --say "set a timer"` | makes the audio with text-to-speech, then transcribes it |
| Live speech-to-text | `python -m tools.debug stt --stream` | the live mode the server uses while you talk, and how soon after you stop the text is ready |
| Web search | `python -m tools.debug search "weather in London"` | the results |
| Notifications | `python -m tools.debug notify "test"` | sends one |
| Microphone | `python -m tools.debug mic` | records one command (like after you press Enter) and plays it back |
| Speaker | `python -m tools.debug speaker` | plays the three cues |
| Trigger | `python -m tools.debug trigger` | prints a line each time you press Enter to talk |

Audio is saved in `data/debug/` so you can listen to exactly what was made or
recorded.

## Options

- `-v` shows detailed logs and full errors (each HTTP request, retries,
  tracebacks).
- `--provider NAME` tries another provider just this once, without editing
  `secure.config`: `python -m tools.debug stt --provider groq`.
- `--set KEY=VALUE` changes one option just this once (repeatable). Values are
  read like in `secure.config`: `--set model=llama3.1:8b`, `--set max_tokens=100`,
  `--set speed=1.2`.

AI model only:

- Memory: by default it uses an empty scratch memory, so tests don't fill your
  real memory with junk (and reminders it sets won't fire). `--real-memory`
  uses your real memory files and saves to them.
- `--no-tools`: plain chat, without memory, search or other tools. If the
  answer is fine with it and wrong without it, the tools are confusing the model.
- `--show-prompt`: prints the full system prompt and messages sent to the model.
- Spending is counted in your budget as usual (it's real usage).

## Finding what's slow

```bash
./start.sh --timing          # or --text --timing to type instead of talking
```

Every step prints a line with how long after the start it happened, from the
client (trigger, recording, playback) and the server (speech-to-text, each
AI request, tools, text-to-speech), and each turn ends with a summary:

```
[timing] client + 1.30s  recording ended (the recorder waited 0.5s of silence to be sure you'd finished)
[timing] server + 0.31s  speech-to-text done (live): 'what time is it'
[timing] server + 2.95s  AI request #1: first token (the model has read the prompt)
[timing] server SUMMARY  speech-to-text 0.31s | AI first words 2.95s | AI whole answer 4.10s | first sentence to speech 0.40s | first audio sent 3.80s | total 5.20s
[timing] client SUMMARY  you stopped talking -> server heard you 0.32s | -> first sentence arrived 3.85s | -> you hear the reply 3.86s
```

How to read it:

- **AI first words** is long: the model takes a while to read the prompt.
  The first request after a pause also loads the model into the GPU (keep it
  loaded with `OLLAMA_KEEP_ALIVE=-1`, see [local-llm.md](local-llm.md)). A
  big "prompt tokens" count means a long prompt: lower `[assistant]
  history_turns`.
- **A tool call before the answer** (e.g. web search) adds a second AI
  request; the lines show how long the tool and each request took.
- **Answer tokens/s** is low (under ~20 on a GPU): the model is running on
  the CPU, or is too big for the GPU. Check with `ollama ps`.
- **No first words until the whole answer is done**: an old Ollama that
  doesn't stream when tools are offered. Update it.
- **first sentence to speech** is long: text-to-speech is slow; try a
  "low" or "medium" Piper voice.
- **recording ended** comes long after you stop talking: the recorder waits
  `pause_s` of silence (under `[client.recorder.silero_vad]`); background
  noise can keep it recording.

Timing also works when running parts separately: `SECURE_TIMING=1` before
the command (e.g. `SECURE_TIMING=1 venv/bin/python -m pi_client.main`).

## Finding the faulty part

1. `python -m tools.check_setup`: a quick pass over everything.
2. Try the part that misbehaves with `tools.debug` above.
3. Everything works alone but not together? Run the server with
   `./start.sh --debug` and watch `data/logs/server.log`. It then logs what
   was heard, what the AI was asked and answered, each tool call, and how long
   each step took. Debug logs contain what you said, so turn it off again
   afterwards (just start without `--debug`).
4. To test the server without the Pi: `./start.sh --text`, or with the server
   already running, `python -m tools.text_client "hello"`.

## Common results

- **llm: `ConnectError`**: Ollama isn't running (`systemctl status ollama`), or
  `base_url` is wrong.
- **llm: no `tool call` lines when you say "remember..."**: the model isn't
  using tools. Try a bigger model (`--set model=qwen2.5:14b`) or see
  [local-llm.md](local-llm.md).
- **stt: empty transcript**: listen to `data/debug/stt-input.wav`. Silent or
  very quiet means a microphone problem (`tools.debug mic`); clear audio means
  a provider problem (try `-v`).
- **mic: "Nothing was heard"**: wrong input device, or the voice detector is
  too strict: `--set vad_threshold=0.1`, or pick a device with `--set device=2`
  (list them with `python -m sounddevice`).
- **"Missing package"**: install the requirements it names, e.g.
  `uv pip install -r pi_client/requirements.txt`.
