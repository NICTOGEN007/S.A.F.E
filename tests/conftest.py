import pytest

TOKEN = "t" * 40


@pytest.fixture(autouse=True)
def _env(monkeypatch):
    monkeypatch.setenv("ASSISTANT_TOKEN", TOKEN)
