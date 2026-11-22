"""The sttd speech-to-text provider, with faster-whisper replaced by a fake so
no GPU or model download is needed."""

from __future__ import annotations

import io
import sys
import types
import wave
from types import SimpleNamespace

import pytest

np = pytest.importorskip("numpy")

from core.registry import ConfigError
from server.providers import STT
from server.providers.stt import sttd
from server.providers.stt.sttd import SttdSTT, is_hallucination


def seg(text, no_speech_prob=0.0, avg_logprob=-0.2):
    return SimpleNamespace(text=text, no_speech_prob=no_speech_prob, avg_logprob=avg_logprob)


class FakeWhisper:
    """Stands in for the faster_whisper module. ``segments`` is what every
    transcription returns; ``seconds`` is the length of what its own decoder
    returns (only used for files that aren't 16-bit PCM WAV)."""

    def __init__(self):
        self.segments = [seg(" what time is it")]
        self.seconds = 3.0
        self.loads = []  # (model name, kwargs) of each WhisperModel(...) call
        self.transcribes = []  # kwargs of each transcribe(...) call
        self.fail_on = set()  # device names whose load raises
        self.uncached = False  # local_files_only=True raises until the model is "downloaded"
        outer = self

        class WhisperModel:
            def __init__(self, name, **kwargs):
                outer.loads.append((name, kwargs))
                if kwargs["device"] in outer.fail_on:
                    raise RuntimeError("no such device")
                if outer.uncached and kwargs.get("local_files_only"):
                    raise RuntimeError("not cached")

            def transcribe(self, audio, **kwargs):
                outer.transcribes.append(kwargs)
                return iter(outer.segments), None

        self.module = types.ModuleType("faster_whisper")
        self.module.WhisperModel = WhisperModel
        self.module.decode_audio = lambda *_args, **_kwargs: np.zeros(int(outer.seconds * 16000), dtype=np.float32)


@pytest.fixture
def whisper(monkeypatch):
    fake = FakeWhisper()
    monkeypatch.setitem(sys.modules, "faster_whisper", fake.module)
    monkeypatch.setattr(sttd, "cuda_available", lambda: False)
    return fake


def wav(seconds=3.0, rate=16000, channels=1, width=2, samples=None) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(channels)
        w.setsampwidth(width)
        w.setframerate(rate)
        w.writeframes(samples if samples is not None else b"\0" * width * channels * int(rate * seconds))
    return buf.getvalue()


def test_is_registered_and_listed_in_the_shipped_config():
    assert "sttd" in STT.names
    assert STT.resolve("sttd") is SttdSTT


async def test_transcribes_with_the_configured_settings(whisper):
    stt = STT.create("sttd", {"device": "cpu", "vocabulary": ["Kolar", "S.E.C.U.R.E"], "beam_size": 2})
    assert await stt.transcribe(wav()) == "what time is it"
    call = whisper.transcribes[-1]  # the warm-up is the first call
    assert call["hotwords"] == "Kolar, S.E.C.U.R.E" and call["beam_size"] == 2
    assert call["language"] == "en" and call["condition_on_previous_text"] is False


async def test_uses_the_cpu_model_when_there_is_no_gpu(whisper):
    stt = SttdSTT(device="auto", model="large-v3-turbo", cpu_model="small.en")
    assert (stt.device, stt.model_name) == ("cpu", "small.en")
    name, kwargs = whisper.loads[0]
    assert name == "small.en" and kwargs["compute_type"] == "int8" and kwargs["cpu_threads"] == 8


def test_uses_the_gpu_model_when_there_is_one(whisper, monkeypatch):
    monkeypatch.setattr(sttd, "cuda_available", lambda: True)
    stt = SttdSTT(device="auto")
    assert (stt.device, stt.model_name) == ("cuda", "large-v3-turbo")
    assert whisper.loads[0][1]["compute_type"] == "float16"


def test_a_gpu_that_fails_to_load_falls_back_to_the_cpu_model(whisper, monkeypatch):
    monkeypatch.setattr(sttd, "cuda_available", lambda: True)
    whisper.fail_on = {"cuda"}
    stt = SttdSTT(device="auto", cpu_model="base.en")
    assert (stt.device, stt.model_name) == ("cpu", "base.en")


def test_the_cuda_libraries_are_loaded_before_the_gpu_is_used(whisper, monkeypatch):
    loaded = []
    monkeypatch.setattr(sttd, "preload_cuda_libraries", lambda: loaded.append(True))
    SttdSTT(device="cuda")  # an explicit "cuda" must not skip it
    SttdSTT(device="cpu")
    assert loaded == [True]


def test_a_gpu_you_asked_for_explicitly_does_not_fall_back(whisper):
    whisper.fail_on = {"cuda"}
    with pytest.raises(RuntimeError):
        SttdSTT(device="cuda")


def test_downloads_the_model_when_it_is_not_cached(whisper):
    whisper.uncached = True
    SttdSTT(device="cpu")
    assert [kwargs.get("local_files_only") for _, kwargs in whisper.loads] == [True, None]


def test_a_bad_device_is_a_config_error(whisper):
    with pytest.raises(ConfigError, match="device"):
        STT.create("sttd", {"device": "tpu"})


async def test_drops_text_whisper_made_up_from_silence(whisper):
    whisper.segments = [seg(" Thanks for watching.", no_speech_prob=0.9, avg_logprob=-1.5), seg(" turn it up")]
    assert await SttdSTT(device="cpu").transcribe(wav()) == "turn it up"


@pytest.mark.parametrize("said", ["Thank you.", "you", "Go go go go go"])
async def test_drops_stock_phrases_from_a_short_recording(whisper, said):
    whisper.segments = [seg(said)]
    assert await SttdSTT(device="cpu").transcribe(wav(1.0)) == ""


async def test_keeps_a_stock_phrase_in_a_long_recording(whisper):
    whisper.segments = [seg("Thank you.")]
    assert await SttdSTT(device="cpu").transcribe(wav(4.0)) == "Thank you."
    assert await SttdSTT(device="cpu", filter_hallucinations=False).transcribe(wav(1.0)) == "Thank you."


async def test_replacements_fix_whole_words_in_any_case(whisper):
    whisper.segments = [seg(" Hey  Secure, is secured ok?")]
    stt = SttdSTT(device="cpu", replacements={"secure": "S.E.C.U.R.E", "ok": r"\g<0>!"})
    assert await stt.transcribe(wav()) == r"Hey S.E.C.U.R.E, is secured \g<0>!?"


def test_decode_wav_reads_the_pi_format_without_av():
    pcm = np.array([0, 16384, -16384, 32767], dtype="<i2").tobytes()
    audio = sttd.decode_wav(wav(samples=pcm))
    assert audio.dtype == np.float32 and audio.tolist() == pytest.approx([0, 0.5, -0.5, 32767 / 32768])


def test_decode_wav_mixes_stereo_down_and_resamples_to_16k():
    stereo = np.array([[1000, 3000]] * 8000, dtype="<i2").tobytes()  # 1 s at 8 kHz
    audio = sttd.decode_wav(wav(rate=8000, channels=2, samples=stereo))
    assert len(audio) == 16000 and audio[0] == pytest.approx(2000 / 32768) and audio[-1] == pytest.approx(2000 / 32768)


def test_decode_wav_leaves_other_formats_to_faster_whispers_decoder(whisper):
    whisper.seconds = 2.0
    assert len(sttd.decode_wav(wav(width=3, seconds=0.1))) == 32000  # 24-bit WAV
    assert len(sttd.decode_wav(b"fLaC not a wav")) == 32000


def test_is_hallucination():
    assert is_hallucination("Thank you.") and is_hallucination("  THANKS ")
    assert is_hallucination("la la la la")
    assert not is_hallucination("thank you for the update") and not is_hallucination("go go go")


# --- plugins/sst.py (python main.py): [standalone] stt picks the engine ---


@pytest.fixture
def sst(monkeypatch, whisper):
    # plugins/sst.py imports SpeechRecognition at the top, which isn't needed here.
    monkeypatch.setitem(sys.modules, "speech_recognition", types.ModuleType("speech_recognition"))
    monkeypatch.delitem(sys.modules, "plugins.sst", raising=False)
    from plugins import sst as module

    monkeypatch.setattr(module, "_sttd_engine", None)
    return module


def use_config(monkeypatch, tmp_path, text):
    path = tmp_path / "secure.config"
    path.write_text(text)
    monkeypatch.setenv("SECURE_CONFIG", str(path))


@pytest.mark.parametrize("config,expected", [
    ('[standalone]\nstt = "sttd"\n', True),
    ('[standalone]\nstt = "faster_whisper"\n', False),
    ('[standalone]\n', False),  # no choice made: the original engine
    ('[server]\n', False),
])
def test_standalone_engine_choice(sst, monkeypatch, tmp_path, config, expected):
    use_config(monkeypatch, tmp_path, config)
    assert sst._use_sttd() is expected


def test_standalone_without_a_config_file_keeps_the_original_engine(sst, monkeypatch, tmp_path):
    monkeypatch.setenv("SECURE_CONFIG", str(tmp_path / "missing.config"))
    assert sst._use_sttd() is False


def test_standalone_builds_sttd_from_the_stt_sttd_options_once(sst, whisper, monkeypatch, tmp_path):
    use_config(monkeypatch, tmp_path, '[stt.sttd]\ndevice = "cpu"\ncpu_model = "base.en"\n'
                                      'replacements = { "secure" = "S.E.C.U.R.E" }\n')
    engine = sst._get_sttd()
    assert engine is sst._get_sttd()  # loaded once, then reused
    assert (engine.device, engine.model_name) == ("cpu", "base.en")
    whisper.segments = [seg(" hello secure")]
    assert engine.transcribe_audio(np.zeros(16000, dtype=np.float32)) == "hello S.E.C.U.R.E"


async def test_unload_frees_the_model_and_the_next_recording_loads_it_again(whisper):
    stt = SttdSTT(device="cpu")
    assert len(whisper.loads) == 1
    stt.unload()
    stt.unload()  # twice is harmless
    assert stt._model is None
    assert await stt.transcribe(wav()) == "what time is it"
    assert len(whisper.loads) == 2
    assert whisper.loads[1][0] == stt.model_name
