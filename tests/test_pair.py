"""tools.pair prints what the phone app needs, and refuses a weak token."""

from __future__ import annotations

from tools.pair import main

TOKEN = "k" * 43


def write_env(tmp_path, monkeypatch, text: str) -> None:
    (tmp_path / ".env").write_text(text)
    monkeypatch.chdir(tmp_path)


def test_prints_address_and_token(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch, f"ASSISTANT_TOKEN={TOKEN}\nDUCKDNS_SUBDOMAIN=myname\n")
    assert main([]) == 0
    out = capsys.readouterr().out
    assert "wss://myname.duckdns.org/ws" in out
    assert TOKEN in out


def test_host_option_overrides_duckdns(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch, f"ASSISTANT_TOKEN={TOKEN}\n")
    assert main(["--host", "pc.example.org"]) == 0
    assert "wss://pc.example.org/ws" in capsys.readouterr().out


def test_refuses_a_short_token(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch, "ASSISTANT_TOKEN=short\nDUCKDNS_SUBDOMAIN=myname\n")
    assert main([]) == 1
    assert "shorter than 32" in capsys.readouterr().err


def test_needs_a_host(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch, f"ASSISTANT_TOKEN={TOKEN}\n")
    assert main([]) == 1
    assert "DUCKDNS_SUBDOMAIN" in capsys.readouterr().err
