# Baseline Profile

Hearth ships a Baseline Profile: a list of the classes and methods it runs at startup and on Home, Apps
and Files. Android compiles those ahead of time when the app is installed, so Hearth starts faster and
scrolls more smoothly from the first launch. ProfileInstaller writes it on phones that install the APK
directly, F-Droid and GitHub included. The profile is checked in at
`app/src/release/generated/baselineProfiles/`, and builds only read it, so building Hearth needs no device.

Make a new one now and then, e.g. after big changes to startup or to those screens.

## Making a new profile

1. Start the stand-in CasaOS server. It needs Python 3 and nothing else:

   ```
   python baselineprofile/casaos_stand_in.py
   ```

2. Start an emulator (API 33 or newer). A phone on USB works too: run `adb reverse tcp:8765 tcp:8765` and
   add `-Pandroid.testInstrumentationRunnerArguments.server=127.0.0.1:8765` to the command below.

3. Generate:

   ```
   ./gradlew :app:generateBaselineProfile -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR
   ```

   The `suppressErrors` part is only needed on an emulator. This signs out of Hearth on that device and
   uninstalls it at the end.

4. Commit the changed files under `app/src/release/generated/baselineProfiles/`.

On Windows, adb can't save files once the path passes 260 characters, and the test outputs go deep. If the
run says "Failed to pull", map the checkout to a drive letter (`subst W: C:\path\to\Hearth`) and run Gradle
from `W:\`.

Close anything else driving the device's UI (UI Automator sessions, screen readers) first: the tests need
UiAutomation to themselves.

## Measuring startup

```
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR
```

`StartupBenchmark` cold-starts Hearth to Home ten times without the profile and ten times with it, signed in
to the stand-in server. Results are under `baselineprofile/build/outputs/connected_android_test_additional_output/`.
Emulator numbers are only good for a rough comparison; use a real phone for figures worth quoting.
