# Disposable enforcement test

Use only for [Milestone 0](../plans/milestone-0-results.md). Do not ship either APK. Both packages are test-only. Neither declares internet access or a boot receiver. The cover is intentionally temporary and dismissible. These apps provide no child protection.

## Build

Run `bash spike/build.sh` from the repository root with JDK 17, OpenSSL, zip, Android SDK platform android-37.0 and Build Tools 37.0.0. Set ANDROID_HOME if the SDK is outside the default macOS location. The build creates and verifies two APKs under ignored `spike/out/` with a disposable signing identity. Delete that directory only after uninstalling the test packages.

## Standard test

1. Verify the selected device with `adb devices -l`. Set SERIAL to its exact identifier. Confirm neither test package is installed. Install with `adb -s "$SERIAL" install -t --user 0 spike/out/target.apk` and `adb -s "$SERIAL" install -t --user 0 spike/out/probe.apk`.
2. Open KZ enforcement test. Grant usage access and Appear on top to the probe in Android Settings. Test the usage path first. If permitted, enable the probe's accessibility service for the second path. Never disable Android security controls for the test.
3. Monitor `adb -s "$SERIAL" logcat -v raw -s KZSpike:I '*:S'`. Direct handoff, Link handoff and Separate task are uncovered controls. Tap the target to check tap logging. Return with Back.
4. Use Usage test and Accessibility test for direct launches, then each link and adjacent variant. Subtract resume from the matching usage or accessibility timestamp in milliseconds. Record missing draws separately. Repeat with Home, Recents, shade and Assistant during the cover. Verify the foreground window and actual split-screen task state. A focus event alone does not prove a tap occurred.
5. Only reboot with explicit device approval and a way to reconnect. Check the foreground app, persisted grants and service binding after unlock before opening the probe. No boot-time relaunch is implemented.
6. Uninstall with `adb -s "$SERIAL" shell pm uninstall --user 0 space.opsio.kzprobe` and `adb -s "$SERIAL" shell pm uninstall --user 0 space.opsio.kzfixture`. Verify both packages and the test service are absent. Restore the initial operating state.

## Managed test

Use a freshly created, disposable emulator with no accounts. Verify its AVD name and emulator serial before provisioning. Never run device-owner provisioning on a personal phone.

1. Install both APKs on that emulator. Establish that all three uncovered controls reach the target and return with Back.
2. On the disposable emulator only, provision the probe with `adb -s "$EMULATOR_SERIAL" shell dpm set-device-owner space.opsio.kzprobe/.Admin`. Relaunch the probe to show the lock controls.
3. Select Start lock task. Verify LOCKED in `dumpsys activity activities`. Repeat the controls and verify each launch logs lock=1 with no following target resume. Record dialog and launcher focus after dismissal as well as the lock state. Test Home, Recents and shade separately from the probe and the blocked-app dialog.
4. Select Stop lock task. Verify NONE and discard the dedicated AVD.

### Persistent Home regression

Use a disposable AVD named `KZManaged35` or `KZManaged37` with a 540 × 960 display at 220 dpi, SDK platform-tools on PATH and Python 3. After the control launches and device-owner setup above, select **Start managed Home** from an unlocked probe. The managed component is disabled until this action. It registers a persistent Home preference and requests automatic lock task when allowlisted.

Run `python3 spike/check-managed.py "$EMULATOR_SERIAL"`. The test expects Android's blocked-app window for the direct, link, separate-task and adjacent launches. It exercises navigation, checks focus and lock state, and looks for fixture resumes in the test log. Run the same test with **Start lock task** on a fresh emulator to reproduce the control failure without persistent Home. A focus sample cannot prove the absence of momentary exposure. AOSP may have no Assistant configured.

Reboot only the disposable emulator. Before relaunching anything, inspect Home resolution and lock state, then rerun the regression. Select **Stop managed Home**. Verify lock task is NONE and the original launcher resolves as Home. The stop button is deliberately unauthenticated for lab recovery. The production implementation must authenticate the parent. Discard the AVD after testing.
