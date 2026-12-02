"""The app's tools.prompt.txt must be the training rendering of tools.json (run functiongemma.render_decls after edits)."""
import pytest

from functiongemma import render_decls as R


def test_asset_matches_tools_json():
    try:
        tok = R.tokenizer()
    except Exception as e:  # no checkpoint and no cached base model
        pytest.skip(f"no FunctionGemma tokenizer: {e}")
    assert R.OUT.exists(), "run: python -m functiongemma.render_decls"
    assert R.OUT.read_text(encoding="utf-8") == R.render(tok), "tools.json changed: run python -m functiongemma.render_decls"


def test_example_matches():
    import json
    try:
        tok = R.tokenizer()
    except Exception as e:
        pytest.skip(f"no FunctionGemma tokenizer: {e}")
    assert json.loads(R.EXAMPLE.read_text(encoding="utf-8")) == R.example(tok), "run: python -m functiongemma.render_decls"
