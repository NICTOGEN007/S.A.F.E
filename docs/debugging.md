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
| Microphone | `python -m tools.debug mic` | records one command (like after the wake word) and plays it back |
| Speaker | `python -m tools.debug speaker` | plays the three cues |
| Wake word | `python -m tools.debug wake` | prints a line each time it hears the wake word |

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
