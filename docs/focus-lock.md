# Focus lock

**More > Focus** in the Android app stops the apps that waste your time, and leaves every other app alone.

| | |
| --- | --- |
| **Banned for good** | Instagram (and Instagram Lite), plus **every app that declares itself a game** (the manifest's `appCategory="game"` or the older `isGame` flag). Most games do, but it's optional and the Play Store doesn't require it, so a game that doesn't is not caught automatically; ban it by hand. New installs are checked the moment they finish installing. You can ban more apps here too. A ban can never be lifted from the app. |
| **Blocked** | Apps you add. They stay blocked until you unblock them. **Unblocking is instant while you're testing the lock; afterwards it will take 24 hours.** The waiting is already built in (`FocusPlan.UNBLOCK_DELAY_MS`). Every browser other than Chrome is put here the first time S.A.F.E sees it, including ones installed later, because only Chrome can be told to refuse websites. One you unblock stays unblocked. |
| **Chrome** | Always refuses instagram.com and the big browser-game sites (poki.com, crazygames.com and others), including in incognito, through Chrome's own managed-browser settings. You can add sites; those can be removed again. |
| **Never touched** | Every other app. S.A.F.E, the home screen, phone, messages, contacts, Settings, the keyboard, the clock and the camera can never be blocked. |

Android itself enforces the blocks through S.A.F.E's **device owner** rights. A blocked app is greyed out, refused if
opened, and closed if open. The blocks stay in force even if S.A.F.E isn't running or the phone restarts. While the lock
exists:
- S.A.F.E can't be uninstalled, archived, force-stopped or cleared.
- No second user or Secure Folder can be added (the blocks wouldn't reach it).
- Safe mode and factory reset from Settings are off.

## Lifting the blocks: call your trusted person

In **More > Focus > Call to unlock** you enter one person's number. To lift the blocks you have to call them, and they
have to **pick up**: even a one-second answered call counts. Then tap **"I called, lift the blocks"** within the hour.
S.A.F.E checks the phone's call log for an outgoing call to that number with a connected time of at least a second,
made after the number was entered.

- **Lifting deletes nothing.** Every app and site is unblocked at once, but the banned and blocked lists stay, and
  S.A.F.E stays device owner (it still can't be uninstalled).
- **Uninstalling is optional.** Only while the blocks are lifted, the Focus screen offers **Uninstall S.A.F.E**. After
  you confirm, S.A.F.E gives up the lock (Android won't uninstall a device owner) and Android asks you to confirm the
  uninstall. If you cancel Android's prompt, S.A.F.E stays as an ordinary app without the lock; setting it up again
  needs the USB step. While the blocks are on, there's no such button.
- **The number is used up.** To turn the blocks back on, enter a number again (the same or a new one). Every block
  returns at once, and from then on only an answered call to *that* number lifts them.
- **While a number is in force, it can't be changed.** Saving one asks you to check it first. With a wrong number, the
  7-day wait is the only way to lift the blocks.
- **A call nobody answers doesn't count:** Android logs it with 0 seconds. A voicemail that picks up does count.
- **Call-log access:** S.A.F.E grants itself this as device owner, and it's fixed, so there's no prompt and it can't be
  switched off. The call log is read only at that moment, only for the last hour, and nothing is kept.

## The second way: wait a week

**More > Focus > Or wait a week**: start the 7-day wait, and every block lifts by itself 7 days later, even with
S.A.F.E closed (one exact alarm), and a notification says so. As with the call, nothing is deleted, and entering a
number turns the blocks back on.
- **Cancelling is instant** and throws the wait away. Starting again means a whole new week, never the time left over.
- **Tapping start again** while a wait runs changes nothing.
- **Date and time are locked:** while the lock exists, they can't be set by hand, so the clock can't be moved to skip
  the week. Automatic network time keeps working.

Nothing else in the app lifts the blocks, and nothing in the app removes the lock itself. For the testing period only, a USB command can remove it completely (the
instructions are kept outside the repo); the final version deletes that. The lockdown password's wipe doesn't remove
the lock either: its rules live in `no_backup/focus/`, which the wipe leaves alone.

## Battery

There's no polling, no timer, no sensor and no wake lock.
- **Install watcher:** a small background service (`FocusWatchService`, silent minimized notification) sleeps until
  Android reports an install, then re-checks once. Android only tells running apps about installs, so this is needed
  to catch a new game at once.
- **Safety check:** once an hour (`FocusWorker`, batched by Android with other background work), in case Android
  stopped the watcher.
- **Other wake-ups:** the lock also re-checks when S.A.F.E opens and after a restart. An alarm is only set when an
  unblock is waiting to come due.

## One-time setup

Android only lets an app become device owner when the phone has no accounts and no second user.
1. Note your Google and Samsung passwords. Then go to **Settings > Accounts and backup > Manage accounts** and remove
   every account. This only signs the phone out; no files, photos or apps are deleted. Secure Folder and Dual
   Messenger count as extra users and would also need removing (move their contents out first).
2. With the phone on USB: `adb shell dpm set-device-owner com.studyplanner.app/.focus.FocusAdmin`
3. Sign back into your accounts.
4. In **More > Focus**, check the banned list and block anything else you want.

## Code

`focus/`:
- `FocusEngine`: applies the lock.
- `FocusPlan`: pure decisions, unit-tested.
- `FocusRules`: the rules and their file.
- `FocusWatchService`, `FocusWorker` and `FocusAlarmReceiver`: when it re-checks.
- `FocusAdmin`.
- `FocusRemoveReceiver`: the testing-only USB removal.

The screen is `ui/FocusScreen.kt`.
