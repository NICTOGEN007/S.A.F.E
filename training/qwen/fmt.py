"""Qwen3.5 chat formatting, NON-thinking: the prompt ends with an empty think block, so the model answers straight away and
the output never contains reasoning. A small share of rows (THINK_OPEN_SHARE) is trained the other way round: the prompt
is left open as the engine would render it with thinking enabled, and the completion starts with an EMPTY think block, so
the model also stays quiet if the app's engine does not switch thinking off."""
from __future__ import annotations

import random

THINK_OPEN_SHARE = 0.15
EMPTY_THINK = "<think>\n\n</think>\n\n"


def prompt_completion(tok, messages: list[dict], rng: random.Random | None = None, open_think: bool | None = None) -> tuple[str, str]:
    if open_think is None:
        open_think = bool(rng and rng.random() < THINK_OPEN_SHARE)
    ans = messages[-1]["content"].strip()
    if not open_think:
        prompt = tok.apply_chat_template(messages[:-1], tokenize=False, add_generation_prompt=True, enable_thinking=False)
        return prompt, ans + "<|im_end|>\n"
    prompt = tok.apply_chat_template(messages[:-1], tokenize=False, add_generation_prompt=True, enable_thinking=True)
    # thinking-enabled prompts may already end with "<think>\n"; finish the empty block accordingly
    if prompt.rstrip().endswith("<think>"):
        return prompt, "\n</think>\n\n" + ans + "<|im_end|>\n"
    return prompt, EMPTY_THINK + ans + "<|im_end|>\n"


def prompt_only(tok, messages: list[dict]) -> str:
    """For generation/eval: the non-thinking prompt."""
    return tok.apply_chat_template(messages, tokenize=False, add_generation_prompt=True, enable_thinking=False)
