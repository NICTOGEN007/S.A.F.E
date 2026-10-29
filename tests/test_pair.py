"""tools.pair prints what the phone app needs, and refuses a weak token."""

from __future__ import annotations

from tools.pair import main, pairing_link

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


def test_tailscale_hostname_wins_over_the_others(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch,
              f"ASSISTANT_TOKEN={TOKEN}\nDUCKDNS_SUBDOMAIN=myname\nCLOUDFLARE_HOSTNAME=a.example.org\n"
              "TAILSCALE_HOSTNAME=pc.tail1234.ts.net\n")
    assert main([]) == 0
    assert "wss://pc.tail1234.ts.net/ws" in capsys.readouterr().out


def test_cloudflare_hostname_wins_over_duckdns(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch,
              f"ASSISTANT_TOKEN={TOKEN}\nDUCKDNS_SUBDOMAIN=myname\nCLOUDFLARE_HOSTNAME=assistant.example.org\n")
    assert main([]) == 0
    assert "wss://assistant.example.org/ws" in capsys.readouterr().out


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


def test_pairing_link_carries_host_and_token():
    assert pairing_link("pc.tail1.ts.net", TOKEN) == f"safe-pair://pair?address=pc.tail1.ts.net&token={TOKEN}"


def test_pairing_link_escapes_odd_characters():
    assert pairing_link("a b", "x&y=z") == "safe-pair://pair?address=a%20b&token=x%26y%3Dz"


def test_qr_flag_draws_a_code_without_putting_the_token_on_the_command_line(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch, f"ASSISTANT_TOKEN={TOKEN}\nTAILSCALE_HOSTNAME=pc.tail1.ts.net\n")
    calls = []
    monkeypatch.setattr("tools.pair.shutil.which", lambda name: "/usr/bin/qrencode")
    monkeypatch.setattr("tools.pair.subprocess.run", lambda cmd, **kw: calls.append((cmd, kw)))
    assert main(["--qr"]) == 0
    cmd, kw = calls[0]
    assert TOKEN not in " ".join(cmd)
    assert kw["input"].decode() == pairing_link("pc.tail1.ts.net", TOKEN)


def test_qr_flag_reports_a_missing_qrencode(tmp_path, monkeypatch, capsys):
    write_env(tmp_path, monkeypatch, f"ASSISTANT_TOKEN={TOKEN}\nTAILSCALE_HOSTNAME=pc.tail1.ts.net\n")
    monkeypatch.setattr("tools.pair.shutil.which", lambda name: None)
    assert main(["--qr"]) == 1
    assert "qrencode" in capsys.readouterr().err
