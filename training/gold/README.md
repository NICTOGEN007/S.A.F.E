# Your gold examples (how to fill these in)

The chat model (Qwen) learns your style from a **small set of examples you write yourself**. The computer then writes
thousands more like them (using Ollama on this PC), filters out the bad ones, and you spot-check a few. Your examples count
5 times in training, so quality matters more than quantity. About an hour of writing is enough.

Every file has 1-3 **example rows** with `"example": true`. They show the format. Leave them in or delete them; rows marked
`"example": true` are used for the smoke test only and are skipped in real training. Your own rows must NOT have that key.

Write one JSON object per line (JSONL). Keep each on a single line. Use `\n` inside a string for a line break.

## voice.jsonl (about 40 rows)
`{"question": "...", "answer": "..."}` is how S.A.F.E should answer in chat.
- Short and direct: 1 to 3 sentences, plain words, no "Certainly!", no lists, no markdown.
- If it can't know (live scores, news, weather, anything on the internet, your private data) say **"I don't know"** and why, in
  one line. Never make things up.
- Mix: facts, study help, maths, "can you do X" (things it can't do: alarms, calls, apps, internet), time/date questions
  (the app tells it the time in its prompt), small talk, and a few questions it can't know.

## news.jsonl (about 10 rows)
Two kinds. Write the output in the format the app's prompt asks for (check `Prompts.brief` and `Prompts.article` in
`android/.../ai/local/Prompts.kt`; right now both ask for "- " bullets; if the app changes the brief to a paragraph, write a
paragraph and the data filters follow the app automatically).
- `{"kind": "brief", "stories": [{"title","source","snippet"}, ...], "output": "..."}`: about 13 stories in, the brief out.
  Use only what the stories say; snippet may be `""`.
- `{"kind": "article", "title": "...", "text": "...", "output": "- ...\n- ..."}`: 3 to 5 short bullets, only facts from the text.
Write about 6 briefs and 4 articles. Real headlines from the News tab are fine.

## notes.jsonl (about 10-20 rows)
- `{"kind": "summary", "note": "...", "output": "- ...\n- ..."}`: 3 to 5 short bullets.
- `{"kind": "ask", "note": "...", "question": "...", "output": "..."}`: answer **only from the note**.
  When the note does not contain the answer, the output must be **"The note doesn't say."** Write at least 4 of these.
- Use made-up notes only (fake passwords, fake plans). Never paste real private notes.

## phrasings.txt (about 30-50 lines)
Your real ways of asking for each action. It is a **test** for the action model (FunctionGemma); it is never trained on.
See the instructions at the top of that file. To save time run `gold/propose_labels.py`: it proposes a label for each line
and you confirm or fix it. Final labelled lines go in `gold/phrasings.labeled.txt` (text TAB tool TAB json-args).

## After writing
1. Check JSON is valid: `.venv-train/bin/python -c "import json,sys; [json.loads(l) for l in open('gold/voice.jsonl') if l.strip()]"`
2. Run the generator: see step "Qwen" in the main `training/README.md`.
