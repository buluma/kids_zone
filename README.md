# Kids Zone

Offline family Android launcher. This is a Milestone 1 development build. Keep a parent present until the managed release checks pass on dedicated hardware.

## Build and checks

Use JDK 17, Android SDK 36, Build Tools 35.0.0 and NDK 28.2.13676358. Set ANDROID_HOME to the SDK. Run `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest`. CI runs the same tasks. The debug APK is under `app/build/outputs/apk/debug/`. Keep the Gradle debug signing identity separate from the planned family release key.

For device tests use a disposable Android 15 AOSP emulator with Clock and Calendar and a clean Kids Zone installation. Select the exact emulator serial, install both debug APKs and use `adb -s "$EMULATOR_SERIAL" shell am instrument -w space.opsio.kidszone.test/androidx.test.runner.AndroidJUnitRunner`. `ManagedSessionTest` runs only on a managed emulator and is skipped elsewhere. The tests create temporary local profiles. Never run fixture tests against a family's data.

## Family server

`server/` holds an optional server that collects what the app records. It has a page with reports for parents. See [its README](server/README.md) to run it.

Open Settings → Family server in parent controls, then enter the server's address, a code from `bun run admin pair` and the parent PIN. The address must use HTTPS with a certificate Android trusts. An unpaired device sends nothing.

On an unmetered connection, a paired device batches changes for one second and sends new events, profile edits and updated daily totals while the app is running. During sessions, usage is saved about every 15 seconds with a five-second buffer for late Android events. Android also schedules a sync after a session and every 15 minutes as a fallback. Connectivity and background restrictions can delay uploads. Refresh the reports page to see new data. Send now works on any network. It sends profiles without PINs and wallpapers, the names of installed apps, daily app time, extra time, the device's model and settings, and the history. Events wait up to 90 days of use while the server cannot be reached. Nothing the server answers can change a rule, a session or the lock, and those work the same without it.

Unpairing or a revoked device stops sending. What the server has stays there. `contract/` holds example messages that the tests of both sides read.

## Handover

1. Choose a parent PIN and tap Continue. Record the one-time recovery code off the device, then tap Confirm and save PIN. The PIN and code are saved only at confirmation, so leaving that screen keeps the earlier credentials. A PIN reset rotates that code. Three failures trigger a two-minute wait, counted separately for the parent PIN, the recovery code and each child PIN. The wait ignores clock changes and restarts after a reboot. Enabling strong biometrics lets anyone with a strong biometric enrolled on the device start and end sessions and open parent controls.
2. Unlock parent controls and add a child. Choose installed apps explicitly. Tap Review and save, then confirm with the parent PIN. Use Appearance to preview the child’s Home and select larger icons. Consider accounts and content inside each approved app. Profiles share the Android user's data. An optional child PIN controls switching into that profile. Switching retains the original deadline.
3. Allow notifications for the one-minute alert outside the launcher. Check the device mode, choose a child, then set a number of minutes or an end time, up to 12 hours, and confirm with the parent PIN. An end time becomes a fixed countdown when the session starts, so later clock changes do not move it. Parent exit ends the session. Emergency opens the system emergency dialer on supported devices without placing a call. In managed mode it also allows the phone app until the child returns to Kids Zone, because the phone app shows the call screen.
4. On shared devices, Android Home selection is optional. Restore the original launcher in Android Home settings. Supervised mode controls only this launcher. Home, Recents, notifications, Assistant, external links and split screen can leave it. The timer cannot forcibly close other apps in this mode. Exact alarms deliver the one-minute and expiry notices if Android stops Kids Zone during a session.

## Shared phones

With biometric access enabled under Settings, tap **Start session** on the welcome screen and authenticate. Parent exit opens the biometric prompt automatically when enabled. Choose Use PIN to fall back to the parent PIN. The default session length is 30 minutes. You can select 1 hour, 2 hours or 3 hours and choose a different child before starting. For custom times, open parent controls and choose Start on the child’s card. Use the parent PIN if biometrics are unavailable.

Enable **Usage access** and **Appear on top** for Kids Zone under Device checks. With both enabled, quick start uses **Shared device**. Wait for **SHARED DEVICE** before handing over. Approved apps can open in separate tasks. Kids Zone checks the foreground app against the current profile, installation and time limits. It tries to cover unapproved apps and bring the child screen back, including after expiry until Parent exit. Optional accessibility support checks window package names to detect switches sooner. It does not request access to screen contents.

Shared protection reacts after an app opens. Brief access, system panels, split screen, a stopped service or withdrawn permissions can allow escapes. Keep a parent nearby. Use managed mode for Android-enforced multi-app restrictions.

Without both permissions, quick start requests screen pinning. In parent controls, turn off **Shared device** if shown to choose pinning. For supervised mode also turn off **Pin Kids Zone** and confirm with the parent PIN. During a running supervised session, use Parent exit, enter the parent PIN and tap **Pin current session** to keep the existing deadline. Confirm Android’s prompt and wait for **SCREEN PINNED**. If you cancel or Android stops pinning, Kids Zone hides the grid until pinning is confirmed again. The timer keeps running. Use Parent exit and Unlock to end the session and release the pin.

Screen pinning blocks normal Home and Recents navigation for one Android task. Use Back to return from an approved app. Some apps require a separate task and may fail to open. Links and activities inside the task are outside Kids Zone’s control. Expiry does not close an app already on screen. Android provides its own unpin gesture, independent of the parent PIN. Require device credentials to unpin and test the gesture before handover. Keep a parent present. Verify emergency access on the device before relying on it.

Screen pinning works with the phone’s existing launcher. For supervised multi-app use, Settings → Home settings lets you select Kids Zone instead. Home then returns to Kids Zone even after the session ends. Restore the original launcher in Android’s Home settings. Selecting Home alone leaves Recents and other exits available.

## Rules

Open Schedules and choose Edit rules, or edit a profile and open Rules to add bedtime, school or other weekly times, choose the apps allowed during each one, or pause an app. A time that ends at or before its start runs into the next day and belongs to the day it starts. When times overlap, an app must be allowed by all of them. Closed apps stay on the child's Home with the reason. Preview as child checks a date and time with a fresh allowance and usage access, without starting a session. The session handover shows current availability using today's measured time instead.

A notice appears one minute before a time closes apps and again when it starts. In managed mode Android then blocks the closed apps, and Kids Zone comes to the front if one of them is on screen. Without usage access Kids Zone cannot tell which app is on screen, so it always comes to the front. In supervised mode the rules apply inside Kids Zone only, so an app that is already open stays open.

Daily limits set the minutes allowed for all screen time, a category or a single app on each weekday. The shortest limit applies. A day marked as having no limits still follows bedtime, other times and paused apps. Limits need usage access. Without it, apps with a limit stay closed. In managed mode an app closes when its time runs out. In supervised mode Kids Zone only stops it from being opened again.

Special dates change the usual week for a holiday or a single day. On those days a parent can switch off chosen weekly times, lift the daily limits or use another weekday's limits. A night belongs to the day it starts. If special dates overlap, only the one that starts later is used. Paused apps stay paused. Special dates do not repeat. After someone changes the clock by hand, they do not switch weekly times off until the date is trusted again.

A parent can add extra time for today to any limit, from the child's card in parent controls or by tapping an app that ran out of time during a session. Both need the parent PIN. Extra time raises only the limits chosen, ends at midnight and does not change bedtime, other times or paused apps.

Rules apply during a session.

## Automatic start

On a managed device, open Change automatic start in parent controls to choose a child, days and times of up to 12 hours. The session starts at the first time and ends at the second without a parent, even if another app is open. If the screen is locked, Kids Zone opens as soon as someone unlocks it. A phone call delays the start until the call ends. Rules and daily limits still apply. If two times overlap, the earlier one runs to its end first.

Afterwards the device stays locked until the next start. Parent exit unlocks the device and ends that time for the day. Use Continue to go on with it, or Lock until then to lock the device until the next start. Skip today stops everything that would still start today. It does not lock the device.

After a restart the session continues until its usual end. Nothing starts while the clock is not trusted, for example after someone changed it by hand, until automatic time is on or a parent confirms the date. Shared devices have no automatic start, because Android would not let Kids Zone open or lock anything there.

## App time

Turn on usage access for Kids Zone under Settings → Device checks. Android requires a parent to do this in Settings, including on managed devices. During a session Kids Zone then measures how long each approved app is on screen, and the time spent outside Kids Zone overall. Emergency calls do not count. Parent controls show today's totals for each child. Time without usage access is shown as not measured. In split screen only the app opened last counts.

The device keeps measurements for 31 days of use. They are not exported and leave it only for a paired family server. A day ends at local midnight. If someone changes the clock by hand, the day is held until automatic time is on or a parent confirms the date. Kids Zone cannot detect a change made before a restart.

## History

Open Activity in parent controls and select History under a child’s name. It shows sessions, each use of an app, apps a child tried to open while they were closed, apps closed by the rules, extra time, wrong PINs, emergency dialer use, permission and clock changes, restarts and errors. It never holds a PIN, a code, screen content or call details. App use needs usage access and is recorded during sessions only.

The history shows 31 days of use and is not exported. It leaves the device only for a paired family server. Deleting a profile deletes its history. A failure to write the history never delays a rule, the lock or a parent exit.

## Managed emulator

Use a fresh disposable AVD with no accounts. Verify the AVD name, emulator serial and absence of an existing owner. Install Kids Zone and provision **only that emulator** with `adb -s "$EMULATOR_SERIAL" shell dpm set-device-owner space.opsio.kidszone/.Owner`. Restart Kids Zone before starting a session. Never provision a personal phone for testing.

Starting a managed session sets persistent Home and lock task. It also locks the date, time and time zone in Android Settings until parent exit. Network time still corrects the clock if automatic time is on. Restarting into safe mode is blocked until parent exit too. If Kids Zone breaks during a session and parent exit stops working, safe mode cannot rescue the device. That leaves a computer with USB debugging already on, or a factory reset from recovery. The app checks the current installation time when applying the allowlist. The session expires on reboot, leaving the parent gate available, unless an automatic start is due. If Kids Zone crashes while it is on screen, Android unlocks the device and shows the normal launcher. Kids Zone comes back and locks it again, usually within ten seconds, until a parent ends the session. Parent exit clears the Home preference, lock-task list, clock lock and safe mode block. It does not remove device ownership. Discard the test AVD after testing. Production deprovisioning and recovery validation are still required.

## Local export

Use Settings → Export or restore profiles, choose a file, then authenticate and enter a separate passphrase of at least 12 characters. Exports use PBKDF2-HMAC-SHA256 with a random salt and AES-GCM. Keep the file and passphrase safe. Restore adds profiles with fresh identifiers. Reapprove each application and set child PINs again. Parent authentication, active sessions, automatic starts, device policy and grants stay local. An export cannot reset a forgotten PIN.
