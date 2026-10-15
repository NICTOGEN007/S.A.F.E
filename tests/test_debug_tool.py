"""tools/debug.py: trying one part of the assistant on its own."""

from __future__ import annotations

import pytest

from core.registry import ConfigError
from server.speech_stream import pcm_to_wav
from tools import debug

CONFIG = """
[llm]
provider = "echo"

[stt]
provider = "tests.fakes:FakeSTT"

[stt.options]
text = "turn on the lights"

[tts]
provider = "tests.fakes:FakeTTS"

[search]
provider = "tests.fakes:FakeSearch"

[budget]
enabled = false

[client.player]
provider = "none"
"""


@pytest.fixture
def workdir(tmp_path, monkeypatch):
    cfg = tmp_path / "secure.config"
    cfg.write_text(CONFIG)
    monkeypatch.setenv("SECURE_CONFIG", str(cfg))
    monkeypatch.chdir(tmp_path)
    return tmp_path


def test_overrides_change_provider_and_options():
    config = {"llm": {"provider": "ollama", "ollama": {"model": "a"}}}
    name = debug.apply_overrides(config, "llm", "ollama", None, ["model=llama3.1:8b", "max_tokens=50", "tools=false"])
    assert name == "ollama"
    assert config["llm"]["ollama"] == {"model": "llama3.1:8b", "max_tokens": 50, "tools": False}

    debug.apply_overrides(config, "stt", "deepgram", "groq", [])
    assert config["stt"]["provider"] == "groq"

    debug.apply_overrides(config, "client.recorder", "silero_vad", None, ["device=2"])
    assert config["client"]["recorder"]["silero_vad"] == {"device": 2}

    with pytest.raises(ConfigError):
        debug.apply_overrides(config, "llm", "ollama", None, ["no-equals-sign"])


def test_describe_hides_secrets():
    config = {"stt": {"provider": "x", "x": {"model": "m", "api_key_env": "SECRET_NAME"}}}
    assert debug.describe(config, "stt", "x") == 'x {"model": "m"}'


def test_llm_answers_and_reports(workdir, capsys):
    assert debug.main(["llm", "what time is it"]) == 0
    out = capsys.readouterr().out
    assert "You said: what time is it" in out
    assert "scratch copy" in out
    assert not (workdir / "data" / "memory").exists()  # nothing saved to the real memory


def test_llm_shows_tool_calls(workdir, capsys):
    args = ["llm", "--provider", "tests.fakes:FakeLLM", "--set", "text=Saved.",
            "--set", 'tool_calls=[["remember_fact", {text = "User likes tea"}]]', "remember I like tea"]
    assert debug.main(args) == 0
    out = capsys.readouterr().out
    assert 'tool call  remember_fact {"text": "User likes tea"}' in out
    assert "tool result Saved as f1." in out
    assert "assistant: Saved." in out


def test_llm_failure_is_summarized(workdir, capsys):
    assert debug.main(["llm", "--provider", "tests.fakes:FakeLLM", "--set", "fail=true", "hi"]) == 1
    out = capsys.readouterr().out
    assert "error:" in out and "Traceback" not in out


def test_tts_saves_the_audio(workdir, capsys):
    assert debug.main(["tts", "--no-play", "hello"]) == 0
    assert (workdir / "data" / "debug" / "tts.wav").read_bytes() == b"RIFFhello"


def test_stt_on_a_file_and_streamed(workdir, capsys):
    wav = workdir / "q.wav"
    wav.write_bytes(pcm_to_wav(b"\0\0" * 1600, 16000))
    assert debug.main(["stt", str(wav)]) == 0
    assert "heard: 'turn on the lights'" in capsys.readouterr().out
    # FakeSTT has no live mode, and says so instead of failing obscurely.
    assert debug.main(["stt", "--stream", str(wav)]) == 1
    assert "no live mode" in capsys.readouterr().out


async def test_stream_file_feeds_pcm_chunks():
    received = []

    class LiveSTT:
        async def transcribe_stream(self, audio, sample_rate):
            async for chunk in audio:
                received.append(chunk)
            return f"{sample_rate}"

    pcm = b"\1\0" * 3200  # 0.2 s at 16 kHz
    assert await debug.stream_file(LiveSTT(), pcm_to_wav(pcm, 16000)) == "16000"
    assert b"".join(received) == pcm and len(received) == 2


def test_search_and_notify(workdir, capsys):
    assert debug.main(["search", "weather"]) == 0
    assert "Sunny in London" in capsys.readouterr().out
    assert debug.main(["notify", "hi"]) == 0


def test_config_problems_are_reported(workdir, capsys):
    assert debug.main(["tts", "--provider", "no_such_tts", "hi"]) == 1
    assert "Config problem" in capsys.readouterr().out


def test_timing_prints_marks_and_a_summary(monkeypatch, capsys):
    from core import timing

    monkeypatch.setattr(timing, "ENABLED", True)
    watch = timing.begin("server", "text request")
    timing.mark("server", "asking the AI", "ask")
    timing.mark("server", "first words", "first_words")
    timing.mark("server", "first words again", "first_words")  # only the first one counts
    watch.summary([("AI first words", "ask", "first_words"), ("never happened", "ask", "missing")])
    out = capsys.readouterr().out
    assert "[timing] server ---- text request ----" in out
    assert "asking the AI" in out and "SUMMARY  AI first words 0.00s" in out
    assert "never happened" not in out


def test_timing_is_silent_when_off(monkeypatch, capsys):
    from core import timing

    monkeypatch.setattr(timing, "ENABLED", False)
    assert timing.begin("client", "turn") is None
    timing.mark("client", "anything")
    assert capsys.readouterr().out == ""
