---
trigger: glob
globs: "**/*Test.kt, **/res/values*/strings.xml"
---
# Testing & Localization Rules

- **Test Stack & Strategy:** Use JUnit 4 (`junit:junit:4.13.2`), `kotlin.test`, `kotlinx-coroutines-test`, and `okhttp3:mockwebserver`. Consult `testing-setup` when adding new test harnesses and `android-profiler` for Perfetto/startup/memory traces. Back critical structural rules with fast JVM architecture tests (`PlaybackArchitectureTest`, `DexRegisterBudgetTest`, `LocaleStringsTest`).
- **Targeted Runs:** Run single-class or single-test Gradle filters via `flash_lite` (`gradle-ci-scout`) with `--console=plain --quiet` during iteration.
- **Locale String Sync (All 20 Catalogs):** Whenever adding or renaming user-facing keys in `app/src/main/res/values/strings.xml`, update all 20 `values*/strings.xml` catalogs (default + 19 locales) and verify with `LocaleStringsTest`.
- **Emulator & 3-Way Full-APK Verification:** After whole user-facing features or edits to giant UI files (`MainActivity`, `NowPlayingScreen`, `AlternateNowPlaying`, `SettingsSheet`), verify `app\build\outputs\apk\dev\debug\app-dev-x86_64-debug.apk` `LastWriteTime` is newer than the latest source edit, install `devDebug` (`x86_64`) on `rechord_api36` (`com.rechord.preview`, always in a **visible window**, never `-no-window` unless explicitly asked), and pass all 3 checks before claiming done:
  1. **Visual:** Capture real binary PNG screenshots (`adb shell "screencap -p /sdcard/qa_tmp.png"; adb pull /sdcard/qa_tmp.png <local>; adb shell "rm -f /sdcard/qa_tmp.png"` — never PowerShell `>` redirection) of every affected mode, orientation, and toggle **only after all page transitions, sheet expansions, cover-art fades, spinners, and menus have fully settled** (never mid-animation; recapture any mid-transition frame); inspect critically for optical center alignment, padding waste, element overlap, and contrast, fixing defects before reporting done; and **always embed the verified screenshots directly in `walkthrough.md`** when presenting the walkthrough to the user.
  2. **Logical:** Verify pure geometry/policy invariants with unit tests (`DexRegisterBudgetTest`, `LocaleStringsTest`, feature unit tests) plus live ON/OFF toggles, rotation, and online/offline flows.
  3. **Logs:** Run `adb shell cmd package compile -m verify -f com.rechord.preview` (confirm zero `Verification error` lines in `dex2oat`) and check `adb logcat` (`AndroidRuntime:E`, app error/warning logs) for zero crashes or silent failures.

> Part of the ReChord docs: see the [Documentation Map](../../AGENTS.md#documentation-map).
