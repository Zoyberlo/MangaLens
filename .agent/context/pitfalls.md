# Pitfalls: traps in the work itself

Traps that catch an agent working in this repo even when it does everything
"right": the tools on this Windows machine, git, Gradle, upstream's history.
Each says what happens and how to avoid it. Started 2026-12-20.

What goes where:

| Kind | File |
|---|---|
| Why something is built the way it is (a "don't" that comes with its reason) | [`decisions.md`](./decisions.md) |
| Deliberately not done | [`deferred-work.md`](./deferred-work.md) |
| Wrong right now (a bug, a false line in a doc) | [`defects.md`](./defects.md) |
| A trap of one feature's code (a coordinate space, a cache) | that feature's doc in [`features/`](./features/), or the folder's `CLAUDE.md` |
| A trap in doing the work, across the repo | here |

**Hit a trap that cost you time and isn't obvious?** Add it here, dated: what
happened, then how to avoid it.

## Shell and git on Windows

1. **Git Bash rewrites arguments that look like paths** (2026-12-20). MSYS turns
   `upstream/main:app/build.gradle.kts` into something git cannot read, and
   `adb shell run-as … ls files/devlog` or `/sdcard/...` into a Windows path.
   **Avoid:** prefix the command with `MSYS_NO_PATHCONV=1`, as in
   `MSYS_NO_PATHCONV=1 git show upstream/main:CLAUDE.md`. PowerShell does not do
   this.
2. **"Permission denied" writing a file git has just checked out** (2026-12-20).
   Right after a checkout or a merge writes many files, writing one of them can
   fail although nothing is wrong with its permissions: another process still
   holds it for a moment. **Avoid:** wait a few seconds and retry the same write.
   Don't change permissions, delete the file or re-checkout over it.
3. **`core.autocrlf` is `true`** (set in Git for Windows' system config). Files
   git checks out have CRLF; files an agent's tool writes often have LF; git
   stores LF either way. A patch script that matches a "\n"-joined block misses
   in a CRLF file with no visible difference. "LF will be replaced by CRLF"
   warnings are harmless. **Avoid:** in a script, detect the file's line ending
   and match with it. The Edit tool copes on its own.
15. **An amended commit may be on GitHub already** (2026-12-26). Another session pushes from this checkout, so a commit can go out
   between your look at `origin` and your `git commit --amend`: the branch then parts from GitHub, and only a merge joins it again
   (`46512b61d`). **Avoid:** correct a commit with a new one; don't amend.

## Gradle and the JDK

4. **The system `java` is 17; the build needs JDK 21** (2026-12-20). Since
   Mihon 0.21 the Metro plugin refuses 17, so a Gradle run that falls back to
   `java` on the `PATH` fails at configuration. **Avoid:** set `JAVA_HOME` (and
   `ANDROID_HOME`) first, exactly as [`stack.md`](./stack.md) → "Local
   toolchain (Windows)" shows, in the same shell as the Gradle command.
5. **Two Gradle runs in one folder collide** (2026-12-20). They share `build/`
   and the project's `.gradle/` locks: the second waits on a lock or times out,
   or one deletes outputs the other is packaging. **Avoid:** before a Gradle run,
   check «In progress» in [`defects.md`](./defects.md) for another agent in the
   same folder, and run one build at a time. A separate git worktree has its own
   `build/`, but still shares the build cache in `~/.gradle/caches`: two builds
   at once, one in a worktree, ended one of them with "Timeout waiting to lock
   Build cache" after six minutes (2026-12-22). Run them one after the other.

## Upstream

6. **Mihon's 0.21.x release tags are not on `main`** (2026-12-20). 0.20.x was
   tagged on `main`; 0.21.x lives on a release branch (`upstream/0.21.0`) with
   cherry-picks. Merging such a tag and then `main` conflicts in files the fork
   never touched. **Avoid:** the fork follows `upstream/main` since `e142e1e2d`;
   before merging any tag, `git merge-base --is-ancestor <tag> upstream/main`.
   The procedure is [`processes/sync-with-upstream.md`](../processes/sync-with-upstream.md).
7. **`Injekt.get<X>()` compiles for any type and crashes at runtime** (2026-12-20).
   Injekt survives only as a read-only bridge for extensions:
   `app/src/main/java/mihon/app/di/injekt/MetroInjektRegistrar.kt` binds
   Application, Context, Json, ProtoBuf, XML, NetworkHelper and JavaScriptEngine,
   nothing else. Older fork code and upstream examples still use
   `Injekt.get<…>()` / `injectLazy()`, so copying them looks right and builds.
   **Avoid:** reach fork classes through Metro: a `@ContributesTo(AppScope::class)`
   graph interface such as `TranslationGraph` (`context.translationGraph`), or
   `Injekt.get<Context>().appGraph` where no Context is at hand. See
   [`architecture.md`](./architecture.md) → "Dependency injection — Metro".
18. **A screen without `@Serializable` opens and works, and crashes the app when it is left** (2026-12-26, DEF-52). Navigation 3 saves the back stack by the
   screens' serializers. **Avoid:** a screen of the fork is a `@Serializable data object`, or data class, registered in `forkEntries()`, where `ForkNavigationTest` sees it. When
   you check one on a phone, press Home on it and come back.
8. **Kotlin 2.5 warns about unused return values in fork code** (2026-12-20).
   `gradle/build-logic/src/main/kotlin/mihon/gradle/configurations/Kotlin.kt`
   sets `ReturnValueCheckerMode.Full`, upstream's choice, so the build prints
   "unused return value" warnings for fork files. They are known and left alone
   on purpose. **Avoid:** don't read them as caused by your change, and don't
   fix them as part of an unrelated task; but don't add new ones either (compare
   the warnings for the files you touched before and after).
9. **`javap` shows a library's JVM signatures, not its Kotlin API** (2026-12-20).
   Reading the webgpuviewer and imagedecoder AARs with `javap` is how
   `specs/webgpu-translation.md` checked their public API, but it drops Kotlin's
   nullability (`ImagePage.ImageSingle.getImage()` is `Image?` in Kotlin) and
   shows a Kotlin property as a method (`isAnimated()` is the property
   `isAnimated`). Code written from the `javap` output failed to compile twice.
   **Avoid:** take names and visibility from `javap`, but nullability and
   property-vs-function from the library's Kotlin source at the pinned tag (the
   spec names the commits), or let one `:app:compileDebugKotlin` tell you before
   building more on it.

## The phone and adb

10. **`adb` is not on PATH** (2026-12-20). Git Bash and PowerShell here find no
    `adb`; it is in `platform-tools` under the SDK that `local.properties` →
    `sdk.dir` names (`%LOCALAPPDATA%\Android\Sdk`). A Microsoft Store `python`
    cannot start it by that path from `subprocess` (`WinError 2`), though Git
    Bash can. **Avoid:** call it by its full path from bash, and keep Python
    to parsing what bash saved.
11. **The phone sleeps and locks in the middle of a device test**
    (2026-12-20). Taps then land on the lock screen, and its PIN is the owner's:
    an agent must never try to unlock it. **Avoid:** turn stay-awake on and
    the brightness down before the first test and keep them for the whole
    batch; restore them at the end
    ([`build-and-install.md`](../processes/build-and-install.md) → "Keep the
    phone awake and dim while testing"). If the phone is locked anyway, ask
    the owner to unlock it.

## Tests on page images

12. **Java brightens grey pictures** (2026-12-22). `BufferedImage.getRGB` on a
   picture stored in grey (a grey JPEG or PNG) converts from a linear grey colour
   space: level 128 comes out as 188. 36 of the 179 test pages were read too light,
   and thresholds "failed" only on them. Android's decoders don't do this.
   **Avoid:** in JVM tests read pages with `RegressionSet.read(file)`, never
   `ImageIO.read` alone.

## Timing on the phone

13. **Two builds timed one after the other say nothing under 0.3 s** (2026-12-23).
    The same build took 4.25 s on a page and 4.54 s half an hour later: the phone gets
    slower as it warms up, and the first run after an install is a second slower.
    **Avoid:** time old and new by turns and in mirrored order (new, old, old, new), drop
    each round's first run, and compare the parts in the log's `Read … lines` line. Check by
    the hash that the build you time is the one installed.
16. **A debug build's times say little, however it is compiled** (2026-12-26). Android compiles nothing of a debuggable app: after
    `cmd package compile` it is still `status=quicken`. A page took over a quarter longer in one than in the same code without the flag, and steps new to the
    code looked dear that are not. **Avoid:** build without the flag ([`verify.md`](../processes/verify.md) → "Times"), and before the first
    number see that `adb shell dumpsys package dexopt` says `status=speed` for the app. Such a build for older code comes out of this folder too: a
    worktree has no `keystore.properties`, so its APK is signed otherwise and does not install over the app (**never** uninstall it for that).
    With the sources taken from another folder by an init script, add `-Pkotlin.incremental=false`, and afterwards run `:app:compileDebugKotlin --rerun` once: the
    compiler's cache keeps the other folder's classes, and the next build fails with "Overload resolution ambiguity" in code nobody touched.
17. **Two scripts on one phone tap into other apps** (2026-12-26). One installed a build while the other was still tapping: our app was gone, and the tap
    opened the owner's clock from the home screen. Nothing was changed there. The same day a script begun with `&` lived on unseen after its command had ended, and
    tapped beside the next one. **Avoid:** one script at a time, by a lock and not by a wait with a limit; look who holds a lock before taking it away;
    no `&`; and no tap or swipe before `dumpsys window` says our app is in front.

## Models

14. **onnx2tf overwrites the model it is given** (2026-12-24). It rewrote two of the app's `.onnx` files in the assets, and
    the pages read with them for four hours were read by other models, without an error. **Avoid:** `tools/chip-models/convert.py`
    works on copies; if a tool touched the assets, compare them with git before believing any reading:
    `git status app/src/main/assets`.
