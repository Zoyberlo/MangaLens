# Process: Build and install on a device

## 1. Environment

The build needs JDK 21 and the Android SDK — JDK 17 fails at configuration
since Mihon 0.21. On the developer's Windows machine:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\jdk-21.0.12.1+1"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
```

`local.properties` must hold `sdk.dir` **without a BOM**. If Gradle says "SDK
location not found" while the file clearly exists, that is the BOM — rewrite it:

```powershell
[System.IO.File]::WriteAllText("A:\Projects\MangaLens\local.properties", "sdk.dir=C\:\\Users\\zoybe\\AppData\\Local\\Android\\Sdk`n")
```

## 2. Which variant

**Iterate on `debug`. Do not install `release` over the owner's app.**

| Variant | applicationId | Name on device |
|---------|---------------|----------------|
| `debug` | `app.mangalens.dev` | MangaLens Dev |
| `release` | `app.mangalens` | MangaLens |

They install side by side, so day-to-day work never touches the app the owner
actually reads with — that one is meant to update through the in-app updater
from a tagged GitHub release, nothing else.

Two consequences to keep in mind:

- **The dev app has its own, empty data.** Separate library, separate settings,
  separate API keys. Testing a cloud engine there means pasting the key again.
- **`debug` is not minified.** R8 has broken this app before (it stripped ML
  Kit's reflectively-loaded components — see `app/proguard-rules.pro`). A green
  dev build proves nothing about that. **Build `release` before tagging a
  version**, and smoke-test it through the published release
  ("Before tagging a release" below).

## 3. Build

```bash
./gradlew spotlessApply :app:assembleDebug --build-cache
```

Always run `spotlessApply` in the same invocation — ktlint failures are the most
common reason a build breaks after an edit. For a quick syntax check without
packaging, `:app:compileDebugKotlin` is much faster.

Incremental debug builds land around **15 s**; a cold one is a couple of
minutes. Release is not dramatically slower — most of the time is Kotlin
compilation, not R8 — so pick the variant for *what it installs over*, not for
speed.

Output: `app/build/outputs/apk/debug/app-debug.apk` — one APK holding both ARM
ABIs. Pass `-Psplit-abis` for one APK per ABI plus a universal one (what the
release workflow does), or `-Pall-abis` to also build the emulator-only x86
ABIs, which implies `-Psplit-abis`.

## 4. Install

```bash
adb devices                                                   # confirm the device is listed
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`adb` lives in `$ANDROID_HOME/platform-tools/`.

If `adb devices` prints nothing:

- USB mode must be **File transfer**, not "Charging only";
- **USB debugging** must be enabled in Developer options;
- the "Allow USB debugging?" prompt must be accepted on the phone;
- after enabling it, `adb kill-server` then `adb devices` again.

`device offline` usually means the cable was replugged — same fix.

**Xiaomi (MIUI)** needs two more switches in Developer options: "Install via
USB" for `adb install`, and "USB debugging (Security settings)" for
`adb shell input`, which otherwise fails with `INJECT_EVENTS`. Both can ask the
owner to sign in to a Xiaomi account; that is theirs to do.

### Keep the phone awake and dim while testing

**The test phone (since 2026-12-22)** is a Xiaomi MI 9: Android 10, MIUI 12,
1080×2340 at 440 dpi. The owner lets its screen stay on all the time, so
stay-awake and minimum brightness don't have to be undone there. Use
`svc power stayon true`: on a Type-C port it reports AC power, and `stayon usb`
then lets it sleep. It still holds
other data: touch only our app and the screen settings. Timings and screenshots
from the earlier phone don't compare with it, so take both "before" and "after"
on the same phone. The rest of this section is for the owner's own phone.

The phone sleeps and locks a few minutes into a test, and an agent must not
unlock a PIN screen. The owner wants it awake only for device work, at minimum
brightness (AMOLED burn-in). When a batch of device work starts, note the two
brightness values, then:

```bash
adb shell settings get system screen_brightness_mode   # note it
adb shell settings get system screen_brightness        # note it
adb shell svc power stayon usb
adb shell settings put system screen_brightness_mode 0
adb shell settings put system screen_brightness 1
adb shell input keyevent KEYCODE_WAKEUP
```

Keep it across every test of the batch. When all of it is done, or stops
early or fails, put back the noted values and end stay-awake:

```bash
adb shell settings put system screen_brightness_mode <noted>
adb shell settings put system screen_brightness <noted>
adb shell svc power stayon false
```

`usb` holds only while the cable powers the phone, so unplugging ends it too.
`adb exec-out screencap` is not affected by brightness. If the phone is on its
lock screen, ask the owner to unlock it. If another session started the batch,
it owns these settings: don't change them.

The fork installs alongside official Mihon (different `applicationId`); a debug
build additionally carries the `.dev` suffix.

## 5. Verify

The pure text rules have unit tests (section 7); everything else is verified by
hand on the device. Report exactly what was and was not verified. For the
translation feature:

1. Settings → Translation: language pair and provider are set.
2. Open a chapter, wait a moment for warm-up.
3. Translate button → drag over a bubble → overlay appears with sensible text.
4. Zoom and pan — the box stays on the bubble.
5. Tap the box → X appears → tap the X → the box disappears.
6. Repeat in the other reading mode (paged vs webtoon).

## 6. Logs

### The persistent log

**Settings → Advanced → Keep a debug log** decides whether an install writes
it: on by default in the dev build, **off by default in release**, where the
owner turns it on for their own phone. Flipping it takes effect at once, no
restart; turning it off stops writing and keeps the files. The switch is an
app-state preference, so it never travels in a backup.

While it is on, the app writes everything it logs at its threshold (DEBUG and
up in the dev build, INFO in release, VERBOSE in either with **Verbose
logging** on) to `files/devlog/mangalens-<date>.log`, one file per day.
**Nothing deletes it automatically**; it grows until someone presses
**Settings → Advanced → Clear debug logs**. The point is to use the app for a
week and then read every error that happened, not just the last few minutes
logcat still holds.

On each start it also writes one `I/PreviousExit:` line per way the previous
process ended (crash, native crash, ANR, killed by the system, closed by the
user), with the system's own crash record for native crashes and ANRs — the
only trace a native crash leaves, since it kills the process before Kotlin can
write anything.

Getting it off the phone:

- **Settings → Advanced → Share debug logs** zips every day plus what logcat
  still holds and opens a share sheet addressed to the developer address. Share
  and Clear show while the log is on or any file is left. **This is the only
  way to get a release build's log**: a release build is not debuggable, so
  `run-as app.mangalens` is refused;
- from the dev build, also over adb, without touching the phone:

```bash
adb shell run-as app.mangalens.dev ls -la files/devlog
adb shell run-as app.mangalens.dev cat files/devlog/mangalens-2026-10-11.log
```

(Git Bash: prefix with `MSYS_NO_PATHCONV=1`.) Keys for the cloud engines are
masked before a line is written (`Redactor`, with tests), since the file is
meant to be emailed. A day's file stops growing at 64 MB, which only a runaway
loop would reach.

Next to it, `system-<date>.log` holds Android's own log for the app's process
at WARN and up — a `logcat --pid` child process started with the app. That is
where ML Kit, ONNX Runtime, OkHttp and native abort messages end up, since
they never pass through `logcat { }`. Expect vendor noise in it (ColorOS
`SchedAssist`, `Oplus*`, extension class-loader warnings); the app's own WARN
lines appear in both files.

### Live logcat

```bash
adb logcat --pid=$(adb shell pidof app.mangalens.dev)
```

Filtering by pid matters — the device buffer rotates fast enough that grepping
the whole log loses entries within a minute.

**Release builds do log**, contrary to the obvious guess: `App.kt` installs
`AndroidLogcatLogger` at `INFO` in release and `DEBUG` in debug, so anything
logged at `WARN` (which is what the translate feature uses for failures) appears
in both. Turning on **Settings → Advanced → Verbose logging** drops either build
to `VERBOSE`. The reason to prefer the dev build is that it does not overwrite
the owner's app, not that release is silent.

## 7. Tests

```bash
./gradlew :app:testDebugUnitTest --tests "mihon.feature.translate.*"
```

The recognizer is a black box: bitmap in, boxes and strings out. Nothing here
tests the model. Everything the app decides *afterwards* takes those boxes and
strings as input, so a test writes them down directly — no image, no device.
That is also where every bug so far has actually been.

- **`OcrText`** — digit repair, the two-pass quality comparison, normalization,
  and the script-mismatch fallback.
- **`OcrLayout`** — `TextBox`/`TextItem` and the rules that rebuild a speech
  bubble out of the per-line boxes ML Kit returns: `shouldMerge`,
  `orderForReading`, `merge`.

Both are free of Android and of the classes that own ML Kit, network clients and
preferences. `PageTranslator` and `PageTextRecognizer` only convert to and from
`Rect` and call them.

Every case in `OcrTextTest` is one that once went the wrong way in the app, so
treat a failure as a real regression rather than a strict assertion. When
changing a rule there, confirm the suite still has teeth: break the rule on
purpose, watch the matching test fail, then restore it. A test that passes
either way is not protecting anything.

## Before tagging a release

Debug builds are not minified, so they cannot catch the failure that has now
hit both native recognizers: R8 removing constructors that only JNI calls. It
kills the process outright, with no Java stack trace and nothing on screen.

```bash
./gradlew :app:assembleRelease -Penable-updater -Psplit-abis
```

That proves R8 finishes and lets `apksigner verify --print-certs` confirm the
MangaLens certificate. **Never `adb install` a release APK on the owner's
phone** (the owner's rule, 2026-12-20): the release app reaches the phone only
as a published GitHub release, through the in-app updater, so every release
also tests the update path itself.

After publishing, the owner updates through the app and runs **Settings →
Translation → Text recognition → Test on-device recognition**. It must read its
line back and the app must still be running afterwards; a failure means a fix
release, not a reinstall. Reading the result over adb is fine:

```bash
adb shell dumpsys activity exit-info app.mangalens | head -12
```

`reason=5 (APP CRASH(NATIVE))` there is the signature — check
`adb logcat -b crash -d` for the abort message before changing anything.

### When the release workflow fails after the tag is pushed

Nothing is published until the last step, so a failed run leaves no
release behind. Fix the workflow on the branch and run it again for the
same tag; the tag does not need to move:

```bash
gh workflow run release-fork.yml --ref feature/auto-translate -f tag=v1.0.5
```

The workflow file comes from the branch, the code from the tag. Before
publishing it checks every APK is signed with the MangaLens certificate
(SHA-256 `2774faf6…ebbbbd`): an APK signed with anything else publishes
fine and then fails to install over every existing copy.

## The changelog

`app/src/main/assets/CHANGELOG.md` is shown in the app under About → What's new,
and `release-fork.yml` lifts the section matching the tag into the GitHub
release body — which is also what the in-app update prompt quotes. One text,
three places.

**Update it before tagging.** A tag with no matching `## <version>` section
falls back to generated notes, which are commit subjects: a description of the
work, aimed at the wrong reader.

**Keep it short** (the owner's rule, 2026-12-20): only what a reader notices or
must do. Anything they must do first (a backup) goes in one bold line on top,
then at most ~6 one-line bullets. No explanations of how something works, no
per-fix lists, and Mihon's changes take one bullet. The 1.0.6 section is the model.

Keep each list item on a single line. The renderer joins wrapped lines but
leaves the continuation indent behind, so a hard-wrapped bullet renders with
stray double spaces mid-sentence. Plain paragraphs wrap fine. HTML comments are
rendered as text, so notes for maintainers go here, not in the file.

## Stress-testing recognition

Recognition failures are probabilistic: the detector's box lands a few pixels
differently per selection, so a bug can skip ten attempts and hit the
eleventh. **One good read proves nothing** — measure a series.

Dev builds log every region read at DEBUG. Automate a dozen jittered
selections of the same bubble and count distinct readings:

```bash
adb logcat -c
# per iteration: open the menu (tap dead center, verify the Translate button
# appeared via uiautomator dump), tap it, then swipe the same bubble with
# ±25..60px of random jitter on each corner; sleep ~3s between
adb logcat -d | grep -oE "region read: .*" | sort | uniq -c | sort -rn
```

Read the variants, not just the count: a *dropped line* usually means the
jittered drag genuinely did not cover it (selection filtering, by design),
while *garbled letters* mean the recognizer got a clipped crop — those are the
real failures. Measured 2026-08-17 on the "THE LADY SAID SHE" bubble after the
letter-sized crop margin: 24 runs, zero garbled readings; 5 of the 12
harsh-jitter runs dropped the first line because the drag started below it.
