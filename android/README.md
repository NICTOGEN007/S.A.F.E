# S.A.F.E

A personal Android app for your own phone. It looks like a plain study planner,
but behind a three-password lock it records your lectures on your class
timetable and keeps your images and files in an encrypted vault.

This README is the running explanation of the app. It covers **Milestones 1–7**,
all built and verified. The remaining nice-to-haves are listed in the roadmap.

---

## 1. What works today

**Recording**
- An always-on background service that records audio on your timetable.
- **Hourly clips, filed by day**: a lecture is cut at every clock hour and
  stored as `recordings/2026-10-27/090000.enc`, `100000.enc`, … The Recordings
  tab shows each day as a folder you can open, with a "keep the whole day" star,
  and playback rolls on from one hour into the next.
- **Starts a class already in progress**: add or edit a class while it's under
  way and recording begins immediately, not at the next occurrence.
- A schedule editor (classes, days, start/end) with **skip dates** for holidays
  and exam days.
- **Auto-delete after 30 days** unless you star a recording to **Keep**.
- A recordings list with play/stop (decrypts on the fly), Keep, and delete.
- Recording quality 64 / 96 / 128 kbps (Settings), and a 10-second test button.

**Security**
- A **three-password lock** (section 7):
  - your real password opens the real app;
  - a decoy password opens an innocent, separate study planner;
  - a lockdown password is a self-destruct: it instantly wipes everything on the phone (cloud copies stay).
- **Everything is encrypted** on the phone (section 6): recordings and vault
  files, with the keys protected by your password and the phone's secure chip.
- A one-time **recovery code**, your backup way in if you forget the real password.
- The app **auto-locks** whenever it leaves the foreground, plus a **Lock now**
  button. The one exception is the system file picker the app opens itself
  (vault import/export): it stays unlocked behind it for up to 90 seconds so the
  file can be saved, then locks anyway.
- **Intruder photo** (Settings → Security, on by default): every wrong password
  or recovery code on the lock screen quietly takes a front-camera photo into the
  vault, and Home tells you after your next real unlock.
- **Shake to lock** (More → Phone controls): a shake while the app is open locks
  it at once.
- **Focus lock** (More → Focus): Instagram and games (apps that declare themselves games) are banned for good
  (new installs included), apps you choose are blocked until you unblock them, and
  Chrome refuses Instagram's site and game sites. Every other app is untouched.
  Android enforces it as *device owner*: it can't be uninstalled or force-stopped.
  The blocks lift only after an answered call to one trusted person or a 7-day wait (nothing is deleted; entering a number blocks again). One-time USB setup; see
  [docs/focus-lock.md](../docs/focus-lock.md).

**Vault & cloud**
- An encrypted **vault** (section 9), laid out like a gallery with filters: import
  images (view them in-app) and any other files (store and export only), write
  encrypted **notes**, or take photos and **videos** with the built-in **vault
  camera**, which saves them only to the vault, never to the gallery. Long-press
  to select several items and export or delete them together. **Twist the phone
  twice** (Phone controls) to open the vault camera, even over the lock screen.
- Optional **cloud backup** over WebDAV (section 8): recordings are uploaded
  already-encrypted, and can be fetched back for playback if the local copy was
  cleaned up.

**Assistant**
- An **Ask** tab (real profile only) that talks to the assistant server running on
  your own PC: tap the mic and talk (it stops when you pause) or type. Spoken
  questions get spoken answers, typed ones get text, and the round button
  interrupts. The chat is kept in the real profile's database. Encrypted `wss://`
  only, the token is stored encrypted, and the connection closes when the app
  locks. Setup is in [`docs/mobile.md`](../docs/mobile.md) at the repo root.

**Look & feel.** The app uses a glassmorphism style: a deep gradient with soft
colour glows behind frosted, lightly-bordered translucent panels, a floating
glass navigation bar, and matching light/dark variants that follow the phone's
theme.

**Known limitations (honest list)**
- The glass look was built and compiled but **not yet checked on a real screen**;
  expect some spacing/contrast tweaks after the first look.
- Cloud backup was rewritten this round to use OkHttp (Android's built-in HTTP
  client cannot send the WebDAV commands) and is **untested against a real
  server** so far.
- **Fingerprint unlock** and an explicit **PIN-vs-password** toggle aren't built
  yet — the password field already accepts a numeric PIN, it just always shows a
  text keyboard.
- Recording/vault **metadata** (titles, times, file names) is stored in a local
  database that is *not* yet encrypted (SQLCipher is a later step). File
  *contents* are encrypted. On an unrooted phone that database isn't reachable by
  other apps, so this only matters against forensic extraction.
- Only the **WebDAV** cloud backend is implemented; Google Drive needs your own
  OAuth client set up and is not wired yet.
- The decoy/lockdown protection is enforced by the app, which is the right
  boundary for the roommate threat this is built for — not against a forensic lab.

---

## 2. How to build and install

You need the Android SDK and a JDK. On this machine they're already set up:

- JDK 21 at `/usr/lib/jvm/java-21-openjdk`
- Android SDK at `~/Android/Sdk` (recorded in `local.properties`)

Build the debug APK:

```bash
cd ~/Documents/projects/secure
ANDROID_HOME=~/Android/Sdk JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :app:assembleDebug
```

The APK lands at `app/build/outputs/apk/debug/app-debug.apk`.

Install it on your phone over USB:

1. On the phone: **Settings → About phone → Software information**, tap
   **Build number** seven times to unlock **Developer options**.
2. In **Developer options**, turn on **USB debugging**.
3. Plug the phone into this computer and accept the "Allow USB debugging?"
   prompt.
4. Install:

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

(Prefer not to use a cable? Turn on **Wireless debugging** in Developer options
and pair with `adb pair <ip:port>`, then `adb connect <ip:port>`.)

---

## 3. Phone setup after installing

For recording to survive in the background on a Samsung phone, do this once:

1. Open the app and grant **Microphone** and **Notifications** when asked.
2. Tap **Open settings** on the "Exact alarms off" card and allow exact alarms.
3. Keep Samsung from sleeping the app:
   - **Settings → Apps → S.A.F.E → Battery → Unrestricted.**
   - **Settings → Battery → Background usage limits → Never sleeping apps →**
     add S.A.F.E.
4. On first launch you'll set your three passwords and be shown your recovery
   code once — **write it down and keep it off the phone.**
5. (Optional) Turn on cloud backup in **Settings → Cloud backup** (section 8).

You'll see a permanent, quiet **"Timetable active"** notification whenever the
app is armed. That's required by Android for any app that can record in the
background — it can't be hidden. While a recording is actually happening,
Android also shows a green microphone dot in the status bar; no app can hide
that either.

---

## 4. How scheduled recording works (and its limits)

Android deliberately makes it hard for an app to switch on the microphone from
the background. The key rule: **you cannot *start* a microphone foreground
service from the background** — not even from an alarm. So the app is built
around that rule instead of fighting it:

- When you arm the timetable, the app starts **one foreground service**
  (`TimetableService`) while the app is open. It declares the `microphone`
  type, so it holds the right to use the mic. It then **stays running while the
  timetable is on and has at least one class**, even between classes, because
  Android would not let it start again by itself when the class comes. Between
  classes it does no work: it isn't recording, holds no wake lock and only wakes
  the phone at a class start, end or hourly cut.
- **With the timetable off, or no classes in it, nothing runs in the
  background.** The service stops itself, and opening the app doesn't restart
  it. Adding a class (with the timetable on) starts it again.
- At each class start/end, an **exact alarm** (`AlarmScheduler` →
  `AlarmReceiver`) simply tells that already-running service to begin or stop
  recording. No new mic service is started from the background, so the rule is
  never broken.
- The service records mono AAC (`Recorder`), cutting a new clip at every clock
  hour. Each finished clip is encrypted and indexed (`ClipFinalizer`).
- **One idea drives everything: reconcile.** `RecordingPlan` answers "which class
  should be recording right now?" from the timetable and the clock. The service
  compares that with what it is actually doing and fixes any difference — start
  a class that's in progress, stop one that ended, cut the hourly clip. It does
  this whenever anything might have changed: turning the timetable on, saving a
  class, an alarm, or opening the app. Because the check is idempotent, a missed
  alarm or a late edit can never leave a class unrecorded.
- A single exact alarm is kept armed for the *next moment anything changes* (a
  class start/end, or the next hour cut), and re-armed each time it fires.
- A clip interrupted by a crash or kill is saved in a format that stays playable
  and is finished off (encrypted, filed) the next time the service starts.

**Limits you should know about:**

- **After a reboot**, Android won't let the mic service restart on its own, so
  recording is paused until you open the app once. The app posts a reminder
  notification after boot (`BootReceiver`). This is the one unavoidable manual
  step.
- If Samsung's battery manager kills the app, recording stops until you reopen
  it. This is the most likely reason a class goes unrecorded. The Home screen
  shows a **"Keep recording in the background"** card that opens the system
  prompt to exempt the app; accept it, and also do the battery settings in
  section 3. If a class is due and the service isn't running, you get a
  "Class time" notification — tap it and recording starts straight away.
- **Settings → Recording log** is a diary of what the timetable did (service
  started, recording began, alarm fired but the service was not running, why the
  app last died). If a class doesn't record, the reason is normally there.
- The green mic dot and the "Timetable active" notification are visible by
  design. We lean into this: the decoy is a *real, working* planner, so a
  notification that says "Timetable active" looks completely normal.

> This is the riskiest part of the whole app, because it depends on OEM
> behaviour. **Test it on your actual phone early** — arm it, set a slot a
> couple of minutes ahead, lock the phone, and check the recording appears.

---

## 5. Project layout

```
app/src/main/java/com/studyplanner/app/
├── StudyPlannerApp.kt      # Application: channels, schedules background workers
├── MainActivity.kt         # Hosts the Compose UI; handles runtime permissions
├── crypto/
│   ├── Vault.kt            # Setup / unlock / lock, the 4 password slots, lockdown
│   ├── MasterKeys.kt       # Tink ECIES master key pair (encrypt vs decrypt)
│   ├── FileCrypto.kt       # Per-file streaming encryption, DEK in the header
│   ├── Kdf.kt              # PBKDF2 + hardware binding → key-encryption key
│   ├── HardwareKey.kt      # Non-exportable Keystore HMAC (anti-brute-force)
│   ├── AppSecretCipher.kt  # Keystore AES for app secrets usable while locked
│   ├── AeadBox.kt          # AES-256-GCM for the small slot blobs
│   └── RecoveryCode.kt     # Generates the one-time recovery code
├── cloud/
│   ├── CloudConfig.kt      # Encrypted WebDAV settings (type/url/user/pass)
│   ├── CloudBackend.kt     # Backend interface + factory
│   ├── WebDavBackend.kt    # PUT/GET/DELETE over HTTP(S) basic auth
│   └── UploadWorker.kt     # Uploads encrypted recordings in the background
├── vault/
│   ├── VaultFileStore.kt   # Import / view / export vault files, notes, videos
│   ├── VaultKinds.kt       # Image / video / note / file, filters and sorting
│   ├── VaultCamera.kt      # Saves the camera's photos and videos (works locked)
│   ├── VideoBuffer.kt      # In-memory (memfd) recording buffer for videos
│   └── CameraFrames.kt     # Camera frame → upright JPEG, in memory
├── security/
│   ├── IntruderCamera.kt   # Front-camera photo on a wrong password
│   └── IntruderStore.kt    # The setting and the wrong-password tally
├── phone/                  # Phone controls: shake for flashlight, twist for
│                           # camera (gesture service), shake to lock
├── data/
│   ├── Profile.kt          # REAL vs DECOY data separation
│   ├── Entities.kt         # Recording, ScheduleSlot, SkipDate, VaultItem
│   ├── Daos.kt             # Database queries
│   ├── AppDatabase.kt      # Per-profile Room databases
│   └── SettingsStore.kt    # Per-profile DataStore: armed flag, bitrate
├── recording/
│   ├── TimetableService.kt # The always-on foreground service; reconciles
│   ├── RecordingPlan.kt    # Pure logic: what should record now / next wake
│   ├── RecordingFiles.kt   # <date>/<HHmmss> folder + file layout
│   ├── ClipFinalizer.kt    # Encrypt + index a finished clip; crash recovery
│   ├── EventLog.kt         # On-device diary shown in Settings
│   ├── Recorder.kt         # MediaRecorder wrapper (mono AAC, ADTS)
│   ├── AlarmScheduler.kt   # Keeps one exact alarm armed for the next change
│   ├── AlarmReceiver.kt    # Fires → asks the service to reconcile
│   ├── BootReceiver.kt     # Reminds you to reopen the app after reboot
│   ├── CleanupWorker.kt    # Daily job: delete recordings older than 30 days
│   └── TimeUtil.kt         # "Next occurrence" math, honouring skip dates
└── ui/
    ├── MainViewModel.kt    # State + actions, data flows follow the active profile
    ├── Glass.kt            # Glassmorphism theme + GlassCard/GlassBar/GlassField
    ├── LockGate.kt         # Setup / recovery-code / unlock gate
    ├── Screens.kt          # Navigation, Home, Settings
    ├── ScheduleScreen.kt   # Classes, skip dates, class editor
    ├── RecordingsScreen.kt # Date folders of hourly clips
    ├── VaultScreen.kt      # Encrypted files and images
    ├── Format.kt           # Time / size / date text helpers
    └── UiExt.kt            # Small Compose helper
```

---

## 6. Encryption — how it works (built in Milestone 2)

The design lets the app **encrypt while locked** but only **decrypt when
unlocked**. That's essential, because recording happens in the background with
the app locked, yet playback must stay behind your password.

**The master key pair.** At setup the app generates an ECIES key pair (via
Google's Tink library).
- The **public key** is stored in the clear. The recorder uses it to encrypt
  new recordings — encryption needs nothing secret, so it works while locked.
- The **private key** decrypts. It's the one secret everything hangs off, and
  it's only loaded into memory after you unlock.

**Per-file encryption.** Each recording gets its own random data key and is
stream-encrypted (so a 90-minute lecture never has to fit in memory). That data
key is then wrapped with the master public key and tucked into the file's
header. To read the file you need the master private key to unwrap it.

**How the private key is protected ("slots").** The private key is stored
encrypted, once per way-in:
- The **password slot**: your password → PBKDF2 → mixed through a non-exportable
  **Keystore HMAC key** → the key that encrypts the private key. The Keystore
  key never leaves the phone's secure hardware, so even someone who copies the
  app's files off the phone can't guess your password offline — they'd need the
  phone. That's what makes even a short PIN safe *on the device itself*.
- The **recovery slot**: your one-time **recovery code** → PBKDF2 → the key that
  encrypts the private key. No hardware binding here, because it must work off the
  phone — but the code is ~150 bits of randomness, so
  guessing it is hopeless anyway.

A wrong password simply fails the slot's authentication check and shows
"Incorrect". The crypto core has unit tests (`EnvelopeTest`) covering the
file round-trip and wrong-key rejection.

**Brief plaintext windows (by design, low risk).** While a lecture is being
recorded, the raw clip sits in the app's private storage until it finishes,
then it's encrypted and the raw copy is deleted. During playback the file is
decrypted to a temp file in the app's cache and deleted when playback stops.
Both live only in app-private storage, which other apps and the file manager
can't reach on an unrooted phone. Streaming straight to/from the encrypted file
is a later refinement.

---

## 7. The three-password lock

At setup you choose three different passwords, each unlocking a different slot
that wraps the same master private key (or, for the decoy/lockdown, just a
marker that proves the password):

- **Real password** → the real app, with your recordings and vault.
- **Decoy password** → a completely separate "study planner" (its own database,
  settings and recordings space — seeded with a few believable classes). It has
  no recordings tab and no recorder, so nothing hints at the real app. Someone
  who makes you open the app sees an ordinary planner.
- **Lockdown password** → the self-destruct. The moment it is typed the key
  slots and the hardware key are destroyed, so every encrypted file is
  unreadable, and then everything the app keeps on the phone is deleted:
  recordings, vault files, databases, settings, cloud credentials, logs. A
  full-screen animation plays ("You couldn't fool me.") and the app closes. The
  next launch is a clean first run. It cannot be undone — not even by the
  recovery code — so pick a password you will never type by accident. Files
  already in your cloud folder are left alone, but they are encrypted with a key
  that no longer exists, so they can't be read afterwards.
  If the app is killed partway through, a marker file makes the next start
  finish the wipe.

The decoy's data lives in a separate database and file area (`Profile.DECOY`),
so the decoy can never surface anything real. A wrong password just says
"Incorrect".

**Intruder photo.** Each wrong password (or recovery code) is counted, and with
**Settings → Security → Intruder photo** on (the default, once the camera is
allowed) the front camera takes a photo of whoever typed it. There is no preview
and no shutter sound; Android's green camera dot does show for a moment, which
can't be hidden. The photo is encrypted into the vault with the public key, so
this works while locked, and is named `Intruder <date time>.jpg`. After your next
**real** unlock, Home shows how many wrong passwords were typed and when, with a
button to the photos; the decoy never shows it. The tally (counts and times only)
is kept in plain app preferences because the lock screen needs it before anything
can be decrypted. The camera opens only after a wrong password and closes 30
seconds after the last one or when the lock screen goes.

> The lock is enforced by the app. On an unrooted phone a roommate can't modify
> the app or read its private storage, so this holds against them. It is not
> meant to defeat a forensics lab — that's not the threat here.

---

## 8. Cloud backup

**Backup (WebDAV).** In **Settings → Cloud backup** you can point the app at a
WebDAV folder (Nextcloud, a NAS, or your own server) with a URL, username and
password. Those credentials are stored encrypted with a Keystore key. Recordings
are uploaded **already encrypted** — the server only ever sees ciphertext — so
even if the server or account is compromised, the audio stays unreadable.
Uploads run in the background (`UploadWorker`) and mirror the on-disk layout
(`2026-10-27/090000.enc`, day folders created as needed); the 30-day cleanup
also deletes the cloud copy and removes day folders left empty. If a local file was cleaned up but still exists in the cloud,
playback fetches it back automatically.

Google Drive isn't wired yet: it needs a Google OAuth client tied to your app's
signing key, which only you can create. WebDAV covers the "my own server" case
you asked for.

---

## 9. The vault

The **Vault** tab (real profile only) stores images and files encrypted with the
same envelope as recordings. Tap **+** to import from the system file picker;
imported files are encrypted immediately and the original is left where it was.
Images can be viewed in-app (decrypted into memory only). Any file can be
exported back out to a location you choose. Apart from notes, nothing in the
vault is ever modified in place: it's store, view and export only, as you asked.

It's laid out like a gallery: thumbnails for images and videos (themselves
encrypted, next to each file as `.thumb`), filters for All / Images / Videos /
Notes / Files, and a sort order. **Long-press** an item to start selecting; then
tap others, or select all that are shown, and **export** them into a folder you
pick or **delete** them together.

**Notes.** The pen button writes a note. It's encrypted like any vault file; its
first line is its title, which, like the rest of the text, is only inside the
encrypted file (the database only knows it as `Note <date time>.txt`). Closing
the note saves it; an edit writes a new encrypted file and deletes the old one.
A note exports as a plain `.txt` file.

**Vault camera.** Open it from **More → Camera** or the camera button in the
Vault. Each photo is held in memory, turned upright, and encrypted straight into
the vault (`VaultFileStore.addPhoto`). It never goes to the gallery or shared
storage, and no unencrypted copy is ever written to disk. Imports are also
encrypted as they stream in, with no temporary copy. Photos are capped at about
12 MP so that turning one upright fits in memory.

**Videos.** Switch the camera to **Video**. A video can't be encrypted while it is
being recorded (the MP4 writer goes back to fill in the file's index at the
end), so it is recorded into a *memfd*: an anonymous file that lives only in
memory, with no name or place on disk, and vanishes if the app is killed. When
recording stops (or the camera closes, or the app is left mid-video) it is
encrypted into the vault and the memory freed (`VideoBuffer`). Recording is Full
HD at most, with sound when the microphone is allowed, and stops by itself when
it reaches a third of the phone's free memory (between 64 MB and 1 GB, roughly
a few minutes to ten), keeping what was recorded. Android 10 has no memfd: there
the video goes to a private app file that is encrypted and deleted the moment
recording stops (or on the next start, after a crash). Videos can be exported;
there's no in-app player yet.

**Twist for camera.** With **Phone controls → Twist for vault camera** on, two
quick twists of the wrist open the vault camera from anywhere. With the phone
locked or its screen off it opens straight over the lock screen
(`QuickCameraActivity`). That screen holds no key: it can add photos and videos
to the vault, never show what's in it, and it closes the moment it leaves the
screen. While you're in another app, Android only allows a banner, which opens
the camera when tapped.

---

## 10. Roadmap

1. ✅ Scheduled recording.
2. ✅ Encrypted storage + the key/recovery-code design.
3. ✅ 30-day auto-delete job + skip-date picker UI.
4. ✅ Three-password lock screen (real + decoy + lockdown).
5. ✅ Duress self-destruct (lockdown password wipes the phone).
6. ✅ Encrypted cloud sync (WebDAV).
7. ✅ Secure vault for images and files.
8. Remaining hardening & extras:
   - Fingerprint unlock + explicit PIN/password toggle.
   - Database encryption (SQLCipher) for metadata at rest.
   - Google Drive backend (needs your OAuth client).
   - Wire the AI assistant to your backend.
