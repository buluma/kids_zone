# Milestone 0 — enforcement decision

28 December 2026 · [Implementation plan](implementation-plan.md) · [Disposable test apps](../spike/README.md)

**Decision confirmed.** Managed mode is the primary target for dedicated children’s devices. Standard mode is for supervised use only. Independent handover requires the managed release checks in Milestone 6. Do not provision the personal Galaxy as a device owner.

## Standard mode on the Galaxy A55

Samsung SM-A556E, Android 17 API 37, Samsung Home retained. Advanced Protection reported off throughout pre-reboot testing. The user granted usage access, overlay permission and accessibility. The two detectors ran separately. Both permissions remained available, so this does not prove behavior with accessibility disabled at the OS level.

| Test | Usage events plus overlay | Accessibility events plus overlay |
|---|---|---|
| Direct launch, first three timed trials | 95, 95, 79 ms | 78, 93, 67 ms |
| App link to fixture | Target resumed, cover drawn after 76 ms | Target resumed, cover drawn after 55 ms |
| Tap during visible cover | No target tap logged | No target tap logged |
| Home | Samsung Home opened | Samsung Home opened |
| Recents | Recent tasks opened | Recent tasks opened |
| Swipe down | Notification shade opened | Notification shade opened |
| Assistant | Assistant gained focus on repeat | Assistant gained focus |
| Adjacent launch | Both apps visible in split screen, no cover observed | Both apps visible in split screen, no cover observed |

Timing is from the target's onResume to the overlay's first onDraw on the same monotonic clock. It estimates reaction latency. It cannot measure the exact window in which a child could interact. Some target windows gained focus before the cover drew. An uncovered control tap reached the fixture. Covered taps were tested after the overlay appeared. No attempt was made to measure the earliest possible tap.

The probe arms one launch, polls every 100 ms for up to five seconds or listens for one fixture window event, then displays a dismissible cover for up to three seconds. It never inspects third-party window content. Returning to the probe or recreating its activity cancels the pending test. In split screen both tasks were visible and the target resumed, but neither detector logged a draw. Lifecycle cancellation may explain that result. Retest with a session service before generalizing it to other implementations.

**Reboot and cleanup** — One approved reboot began with the usage cover showing. The Android boot count advanced from 411 to 412. After unlock, the existing Kids Place launcher was in front and Samsung remained the default Home app. Usage and overlay grants survived and Android bound the accessibility service, but no probe cover was present. The probe has no boot receiver. This checks grant persistence and session loss only. A separate accessibility-triggered reboot and production recovery logic were not tested. Both test packages were uninstalled from the main profile. Package, enabled-service and running-service checks returned zero matches. Kids Place remained in front.

**Mechanism decision** — use launcher allowlisting and usage access for a supervised mode. Treat overlays as feedback and optional accessibility as a secondary signal. Neither path prevented the target from starting or kept the child inside the launcher. The timing samples do not justify making accessibility mandatory. Advanced Protection was left unchanged. Compatibility while enabled remains unverified.

## Managed mode on a disposable emulator

The isolated Android 17 emulator stalled during boot. A clean Android 15 API 35 ARM64 AOSP emulator booted successfully. Only that emulator received device-owner provisioning. The test allowlisted only the probe and enabled LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK.

| Check | Before lock task | In confirmed LOCKED state |
|---|---|---|
| Direct same-task launch | Target resumed | Android blocked-app dialog, no target resume |
| Custom link | Target resumed | Android blocked-app dialog, no target resume |
| Separate task | Target resumed | Android blocked-app dialog, no target resume |
| Home, Recents, shade from probe | Not measured | Probe retained focus for all three |
| Stop lock task | Not applicable | State returned to NONE |

### Persistent Home follow-up

**Control failure reproduced on Android 15.** With the stock launcher still assigned as Home, the direct handoff opened Android's blocked-app dialog. Home, Recents, a downward swipe and Back then exposed QuickstepLauncher while the system still reported LOCKED. No unauthorized application launch was demonstrated. Checking lock state alone would have missed this failure.

**Managed configuration.** The test owner enables a dedicated Home activity, makes it the [persistent preferred Home](https://developer.android.com/work/dpc/dedicated-devices/cookbook), allowlists only the probe and blocks non-allowlisted activities inside locked tasks. The Home activity requests automatic lock task when allowlisted. The ordinary probe never registers as Home on supervised devices.

**Android 15 retest.** Direct, custom-link, separate-task and adjacent launches each reached Android's blocked-app dialog. Home from the dialog returned to the managed launcher. Recents, shade, Back and the Assistant key left the managed activity focused at the sampled checkpoints. The AOSP emulator had no Assistant configured, so this does not establish protection from a real voice assistant. The adjacent request was blocked before the target resumed. A child app already running in split screen was not tested.

After an emulator reboot, Home resolved to the managed activity and lock state was LOCKED before any manual launch. A transient null focus during a window transition caused an initial test failure. The check now waits up to five seconds for null focus to resolve and still fails immediately on an unexpected focused application. The repeat passed all four launch paths with no target resume in the test log. Stopping managed Home returned lock state to NONE, emptied the allowlist and restored stock Home resolution. NotificationShade retained focus at the last sample after exit.

**Android 17 retry.** A separate API 37 AOSP emulator with a smaller display and SwiftShader stalled during startup. The emulator reported a hung QEMU main loop and CPU threads before device-owner provisioning. No managed Android 17 result is available. Both disposable AVDs were removed.

**Release limits.** This is a disposable test, with an intentionally unauthenticated stop button. Validate authenticated parent recovery, device-specific system UI, emergency access, sign-in after reboot and clean deprovisioning on dedicated hardware before independent handover. Never enroll the personal Galaxy for this test.

## Platform and distribution decisions

- Proposed minimum Android 11 (API 30) for a common implementation using [the in-task blocking flag](https://developer.android.com/reference/android/app/admin/DevicePolicyManager#LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK). Only API 35 managed mode and API 37 standard mode have runtime evidence. The spike targets API 37.
- Standard probe uses PACKAGE_USAGE_STATS and SYSTEM_ALERT_WINDOW with user grants. Its optional service is protected by BIND_ACCESSIBILITY_SERVICE and filters only fixture window changes. The managed probe uses a device-owner admin receiver and [lock task](https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode). Device ownership is unnecessary for supervised mode.
- Choose parent-operated ADB installation for initial family devices. The [verification FAQ](https://developer.android.com/developer-verification/guides/faq) exempts ADB from registration and the advanced-flow waiting period. For family installs without ADB, [limited distribution](https://developer.android.com/developer-verification/guides/limited-distribution) is free for up to 50 explicitly authorized devices. No account was created.
- Google's [rollout](https://developer.android.com/developer-verification) began September 30, 2026 for participating stores in Brazil, Indonesia, Singapore and Thailand on certified Android 8+ devices. Google describes global expansion in 2027 and beyond. Recheck before distribution.
- Release signing and off-device backup are deferred by the parent pending a storage choice. The ignored disposable debug keystore must never sign a family release.
