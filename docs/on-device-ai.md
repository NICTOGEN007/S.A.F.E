# On-phone AI

The Android app can run two small models on the phone itself, with no internet and no server. It is **off by default**.
Everything here is in the app's `ai/local/` package; the settings are under **More > Settings > On-phone AI**.

You bring the models. They are meant to be **your own fine-tunes**, and the app also has a stock model for each so you can
try the features before yours are ready.

## The two models and their jobs

| Slot | Model | Format | Size | Used for |
|---|---|---|---|---|
| **Chat model** | **Qwen3.5 0.8B** | 4-bit (your fine-tune) | about 0.5-0.6 GB | Offline Ask, the news "Today in brief", Summarize in the reader, Summarize / Ask in a vault note |
| **Action model** | **FunctionGemma 270M** | 8-bit (your fine-tune) | about 0.3 GB | Turning "remind me to ..." into a reminder (a `create_reminder` function call) |

Only one model is in memory at a time (a 6 GB phone has no room for both): asking for the other one frees the loaded one
first. FunctionGemma is not a chat model, so it is never used for chat or summaries.

| Where | What it does |
|---|---|
| **Ask tab, offline** | When your PC can't be reached, a typed question is answered by the chat model. Those answers carry a small "On phone" label. Voice needs the PC, so the Talk button says "Offline: type below"; if Voice is on, Android's own text-to-speech reads the answer. |
| **Reminders by asking** | "Remind me to call mum at 6pm tomorrow" (offline) shows a card with **Add / Edit / Dismiss**. Add puts it in the app's **To-do list as a plain entry with no alarm**. Nothing is saved until you tap. While your PC is connected, reminders are handled by the server as before. |
| **News** | A "Today in brief" tile at the top of the Brief, written from the day's headlines and their feed descriptions, and a **Summarize** button in the article reader. |
| **Vault notes** | **Summarize** and **Ask about this note** inside a note. |

### How a reminder is made

1. The rule-based `ReminderParser` reads the sentence first: instant, exact, no model.
2. If it can't, and an **action model** is installed, FunctionGemma is asked. It answers with a `create_reminder` call.
3. The call's arguments are checked (`ReminderJson.fromFields`): a real title, a real time, a date that is real and not in
   the past. Anything else is thrown away.
4. If there is no action model (or it gave nothing usable) and a **chat model** is installed, the chat model is asked for
   JSON instead, checked the same way.
5. The result goes into the confirmation card. Saving still makes a to-do with **no alarm**, only after you tap Add.

If the action model calls some other function (see below), the app says "I can't do that yet." and does nothing.

## Models in Settings

Each slot shows whether a model is installed, its size and where it came from, with **Delete** to free the space.

| Slot | Download | Import |
|---|---|---|
| **Chat model** | Google's stock **Qwen3.5 0.8B** `Qwen3.5-0.8B_mixed48_h1024.litertlm` (mixed 4/8-bit, about 0.5 GB), from `litert-community/Qwen3.5-0.8B`. Apache-2.0, not gated. Needs LiteRT-LM 0.20 or later, which the app has. | Your own fine-tuned 4-bit `.litertlm` |
| **Action model** | Google's example `functiongemma-mobile-actions_q8_ekv1024.litertlm` (8-bit, about 0.3 GB, from `litert-community`). Not gated. It was trained on Google's own phone actions, not on ours, so it is only a stand-in for trying the flow. | Your own fine-tuned 8-bit `.litertlm` |

Downloads use a link pinned to one Hugging Face commit, over HTTPS, resumable, with the exact size and SHA-256 checked,
and carry no login or token. Models live in the app's private storage (`filesDir/models/`). The app is about 20 MB larger
than without the AI because of the model runtime (Google's LiteRT-LM); the model files are not part of the APK.

The older Gemma 3 1B and Gemma 4 E2B downloads are gone. If an earlier version left them on the phone they are deleted the
next time the app starts, and a file you had imported yourself becomes the chat model. The old "which model" setting is
dropped.

If a model won't load ("Not enough memory for this model"), close other apps. **Test chat** loads the chat model, writes a
short answer and reports words per second and whether it ran on the GPU or the CPU. **Test action** asks the action model
for a sample reminder and shows the call it made.

## The off switch

- **On-phone AI** (master switch) is off until you turn it on. While it is off no model is ever loaded, none of the
  buttons or tiles above appear anywhere, and the Ask tab behaves exactly as it did before.
- Under it, three switches turn the features on or off separately: **Answer in Ask when offline**, **Summary of the news
  brief**, **Notes helper**. The chat features also stay hidden until a chat model is installed; reminders work with either model.
- Turning the master switch off unloads the model at once.

## Privacy

- The models, your questions and your notes never leave the phone. The only network use is downloading a stock model
  (Hugging Face sees that one-time download and nothing else) and the news feeds the app already read.
- The on-phone AI is for the **real** profile only. The decoy planner never shows it, offers it or runs it.
- A vault note's text goes from memory straight into the model. The answer exists only on the note's screen; nothing is
  saved, and nothing a model reads or writes is ever logged. Locking the app stops the model and drops the answer.
- The brief summary is made from public headlines, so it is kept between runs (until the next refresh).
- The engine's only cache holds compiled GPU code, never prompts.
- A lockdown wipe removes the model files with everything else.

## Battery and memory

- A model is loaded only when a feature asks for it, and only while the app is open.
- The **chat model is loaded fresh for every request and freed straight after.** Qwen3.5 is a recurrent model, and an
  engine that has run one conversation carries its state into the next (LiteRT-LM issue 3165), so a note question could
  leak into the next answer. A new engine each time prevents that, at the cost of a short start each time (the GPU program
  cache makes it quick after the first run; the very first GPU start on a phone can take a while).
- The action model stays loaded for **2 minutes** idle, and is freed when the app **locks** or **leaves the screen**.
- No service or background job ever runs a model. Answers are capped in length.
- Qwen3.5 can "think" aloud before answering. The app switches that off (`ThinkingConfig(enableThinking = false)`), and as a
  second guard `ThinkFilter` removes any `<think>...</think>` text from the stream (even if the closing tag arrives much
  later or is split between pieces) and the `<|im_end|>` end-of-turn token, so the person never sees them.

## Making your own models

### Action model: FunctionGemma 270M, 8-bit

1. Follow Google's guide, [Fine-tune FunctionGemma for mobile actions](https://ai.google.dev/gemma/docs/mobile-actions):
   fine-tune `google/functiongemma-270m-it` with TRL's `SFTTrainer` (the guide's Colab notebook is the full workflow), then
   convert and quantize it to an 8-bit `.litertlm` with the LiteRT-LM export tools the guide links to. The model on Hugging
   Face is gated (accept Google's licence with your own account; the app never carries anyone's login).
2. Train on the format below, using **the same `tools.json` the app uses** so the tool list can't drift.
3. Copy the `.litertlm` to the phone and tap **Import** on the Action model row. Build it with a **1,024-token** window
   like Google's builds (the app asks for 1,024).

**The tool list** is one file, `android/app/src/main/assets/ai/tools.json`, in Google's tool format (a JSON array of
`{name, description, parameters}`; the chat template shows the types in upper case, `STRING`, `OBJECT`). The app gives the
whole list to the model and your training reads the same file.

| Tool | Arguments | Wired |
|---|---|---|
| `create_reminder` | `title` string (required); `time` string, optional, as said; `date` string, optional, as said; `repeat_days` list of `mon`..`sun`, optional | **yes** |
| `create_note` | `text` | not yet |
| `open_news` | `topic` optional: `world`, `tech`, `science`, `jobs` | not yet |
| `refresh_news`, `turn_on_flashlight`, `turn_off_flashlight`, `lock_app`, `open_camera` | none | not yet |

Only `create_reminder` does anything. A call to another declared function (or to an unknown one) gets "I can't do that
yet." and nothing happens. Wiring one later means adding it to `ActionDispatcher` in `FunctionCall.kt`.

**`create_reminder`, in detail.** A 270M model is poor at arithmetic ("half past 10" is 10:30, "8.55pm" is 20:55, "20/4"
is which year?), so it never converts anything: it **copies the time and the day exactly as the person said them** and the
app does the reading.

- `time`: the time words as said: `6pm`, `half past 10`, `20.35`, `noon`, `7 in the evening`. Left out when no time was said
  (the app then uses 9:00). `HH:MM` still works. A bare hour with no am/pm is guessed (1 to 6 evening, 7 to 11 morning);
  the confirmation card shows the result and has **Edit**.
- `date`: the day words as said: `today`, `tomorrow`, `friday`, `next monday`, `20/4`, `march 3rd`, `the 15th`, or
  `YYYY-MM-DD`. A day and month with no year mean the next time that date comes round. Left out for a repeating reminder or
  when no day was said (then it is the next time that clock time comes). An unreadable date rejects the reminder; an
  unreadable or missing time is 9:00. The reader is `ReminderParser.parseTimePhrase` / `ReminderParser.resolveDate`, the
  same code that reads a typed sentence.
- `repeat_days`: any of `mon tue wed thu fri sat sun` ("every day" is all seven, "weekdays" mon to fri, "weekends" sat and
  sun); a repeating reminder ignores `date`.
- `title`: short, without the time or day words, never starting with "About" or "To".

The phrase reader exists twice, in Kotlin (`ReminderParser.kt`) and in Python (`training/functiongemma/phrases.py`, used by
the eval and the data checks). One fixture, `android/app/src/test/resources/ai/phrases.json`, is read by a Kotlin unit test
and by `training/tests/test_phrases.py`, so the two cannot drift: change both together and extend the fixture.

**The prompt and the answer** are in FunctionGemma's own format (`Prompts.action` in `Prompts.kt` builds the first part):

```
developer: Current date and time given in YYYY-MM-DDTHH:MM:SS format: 2026-11-27T10:00:00
           Day of week is Friday
           You are a model that can do function calling with the following functions
           <start_function_declaration>declaration:create_reminder{...}<end_function_declaration> ...
user:      Remind me to call mum at 6pm tomorrow
model:     <start_function_call>call:create_reminder{title:<escape>Call mum<escape>,time:<escape>6pm<escape>,date:<escape>tomorrow<escape>}<end_function_call>
```

Strings are `<escape>...<escape>`, keys are not quoted, a list is `[<escape>mon<escape>,<escape>thu<escape>]`. More examples:

```
"remind me every Monday and Thursday at 7:30am to take vitamins"
  call:create_reminder{title:<escape>Take vitamins<escape>,time:<escape>7:30am<escape>,repeat_days:[<escape>mon<escape>,<escape>thu<escape>]}
"set a reminder for friday 5pm submit the report"
  call:create_reminder{title:<escape>Submit the report<escape>,time:<escape>5pm<escape>,date:<escape>friday<escape>}
"remind me on 20/4 at half past 9 to buy a gift"
  call:create_reminder{title:<escape>Buy a gift<escape>,time:<escape>half past 9<escape>,date:<escape>20/4<escape>}
"remind me to drink water every day"
  call:create_reminder{title:<escape>Drink water<escape>,repeat_days:[<escape>mon<escape>,<escape>tue<escape>,<escape>wed<escape>,<escape>thu<escape>,<escape>fri<escape>,<escape>sat<escape>,<escape>sun<escape>]}
```

In training data, the model turn is `{"tool_calls":[{"function":{"name":"create_reminder","arguments":{...}}}]}`, which the
chat template renders as the call above; generation stops at `<end_of_turn>` or `<start_function_response>`.

**How the app reads the answer.** LiteRT-LM's native engine has FunctionGemma support (it parses calls for a model whose
metadata says `function_gemma`), and the app asks it for calls with `automaticToolCalling = false`, so the call comes back
as data and nothing is executed by the engine. If the engine returns text instead (a fine-tune it doesn't recognise), the
app reads the text itself (`FunctionCallParser`), which also copes with the wrapper tags being missing or other words
around the call.

### Chat model: Qwen3.5 0.8B, 4-bit

1. Fine-tune `Qwen/Qwen3.5-0.8B` however you like, then convert it with the LiteRT converter, `litert-torch`
   ([github.com/google-ai-edge/litert-torch](https://github.com/google-ai-edge/litert-torch), which has the Qwen3.5 export
   recipes, including the mixed 4/8-bit one the stock file uses). The model card for the stock file
   ([litert-community/Qwen3.5-0.8B](https://huggingface.co/litert-community/Qwen3.5-0.8B)) lists the exact commands and the
   runtime it needs (LiteRT-LM 0.20 or later).
2. Copy the `.litertlm` to the phone and tap **Import** on the Chat model row.
3. **Test chat** to check it loads and how fast it is.

Keep the chat template that comes with the export (ChatML). If you fine-tuned on a different instruction style, change the
`system` strings in the **Chat model** section of `Prompts.kt`; that file is the only place any prompt text lives, with one
clearly marked section per model.

## Where the code is

| File | What it does |
|---|---|
| `LocalModel.kt` | Wraps the LiteRT-LM engine: one model in memory, GPU with CPU fallback, streaming, a new engine per chat request, thinking off, 2-minute idle unload for the action model |
| `ModelFiles.kt` | The two slots, the stock models (pinned), the model files on disk, tidying up older versions' files |
| `ModelStore.kt` | Resumable download with checksum, import, delete |
| `LocalPrefs.kt` | The switches (DataStore) |
| `LocalAi.kt` | Ties them together behind the master switch |
| `Prompts.kt` | Every prompt (a section per model), the reminder tool notes, and the input trimming (about 1,500 words) |
| `FunctionCall.kt` | Reads FunctionGemma's calls, the tool list loader, the dispatcher, `create_reminder` into a reminder |
| `ThinkFilter.kt` | Removes `<think>` text and end-of-turn tokens from a stream |
| `ReminderParser.kt` | "remind me to ..." into a to-do by rules; date words; the checks for a model's reminder |
| `LocalSpeaker.kt` | Android text-to-speech for offline spoken answers |
| `assets/ai/tools.json` | The one list of tools the action model is declared and trained on |

The database moved to version 6 for this (a feed description on each news story, and the "On phone" flag on a chat line);
the migration keeps your to-dos and chat. The app now uses Kotlin 2.4 because LiteRT-LM requires it.
