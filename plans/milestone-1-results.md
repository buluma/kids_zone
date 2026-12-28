# Milestone 1 — local launcher

28 December 2026. [Plan](implementation-plan.md) · [Build and operation](../README.md)

## Scope

The Android app is separate from the disposable spike. It targets API 36 with a minimum of API 30. Only disposable Android 15 API 35 AOSP emulators were used for this milestone. The Galaxy was excluded by request. Keep the debug app supervised until the dedicated-device release checks pass.

## Managed handover

- Created the parent PIN and recorded the one-time code off the emulator. Added Ada with Clock and Zuri with Calendar through parent controls in airplane mode.
- Provisioned device ownership on the disposable emulator only. Confirmed Ada’s grid contained Clock, launched it and observed Android lock task in the LOCKED state. Recents and a shade swipe left Clock focused. Home returned to Kids Zone.
- Observed the countdown and one-minute notification. At expiry with Clock open, Kids Zone returned to the foreground, showed the expired session and removed Clock from the allowlist.
- Emergency opened the system emergency dialer while locked. No phone call was made. Returning removed the dialer package from the allowlist. OEMs can restrict the emergency intent. Verify each physical device before use.
- Rebooted after expiry. Android initially reported no focused window and NONE during boot. Once startup settled, Kids Zone was Home, the expired screen returned and the lock state was LOCKED. This does not establish uninterrupted containment during startup.
- The initial implementation left Home assigned after parent exit. A separate Home alias now enables managed assignment and reversal independently of the app icon. With the revised build, used the original recovery code to replace the PIN, observed a different recovery code, unlocked with the replacement PIN and started another managed session. Parent exit restored QuickstepLauncher as the focused window and Home role holder, cleared the allowlist and returned lock task to NONE. Repeat the reboot test with this alias on dedicated hardware.

## Security and limitations

- Parent PIN and recovery verification use separately salted PBKDF2 hashes. Retry state persists locally. Android biometric support depends on enrollment and cannot distinguish an enrolled child. Biometric authentication was unavailable on the test device.
- A session uses elapsed time and the Android boot count. A profile change retains the deadline. Standard mode only blocks access inside Kids Zone. A foreground service cannot guarantee uninterrupted enforcement under all Android power and process conditions.
- Approvals use package and installation time. An Android reinstall or missing package fails the eligibility check. Content and accounts inside third-party apps are shared. Review each approved app and its handoffs individually.
- The visual preferences, photo picker, rotation, document picker, optional standard Home selection and hardware-specific camera shortcut still need manual coverage. Backup tests exercise the same encryption and storage functions without driving a provider's UI.
- Family signing, physical-device testing and production deprovisioning are outside this debug verification. No remote, analytics, accessibility or overlay service was added.

## Offline verification

- The two-child UI test started with Ada, confirmed Clock was visible and Calendar was hidden, opened Clock, returned to the child launcher and used Zuri's child PIN to switch profiles. Zuri's grid showed Calendar and excluded Clock. Calendar launched and the stored session deadline was unchanged.
- Created an encrypted synthetic archive, copied it and the test-only passphrase outside the emulator's app directory, uninstalled both APKs, installed both again and restored on the empty installation. The profile's visual setting survived and the unavailable package stayed unapproved.
- Separately verified wrong-passphrase rejection without inserting profiles, exclusion of profile PINs, retention of local parent settings, and mandatory reapproval for a present app. The local unit suite also checks tampered ciphertext, PIN verification, retry limits, missing and reinstalled applications, deadline expiry and changed boot count.

## Build and final checks

- Local Gradle build, debug app and test APK signature verification, five unit tests and four Android instrumentation tests passed. Three failed PIN attempts prevented a subsequent correct PIN from being checked during the timeout. The unit test also checks expiry of the timeout.
- Lint reported zero errors and 14 toolchain, dependency and target SDK version notices. The workflow is configured for pushes and pull requests. No remote workflow was run.
- The combined instrumentation run used an empty installation after earlier test data survived a cold boot. Android System UI temporarily stopped responding and obscured the first handover attempt. After dismissing the system dialog, all four tests passed together without changing assertions. A Gradle worker had also failed to connect over localhost on an earlier run. The build passed with one worker.
- The emergency dialer was exercised after expiry. An additional guard preserves the dialer if time expires while it is open. That timing case still needs a direct device test.
