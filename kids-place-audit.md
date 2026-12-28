# Kids Place feature audit

28 December 2026 · Samsung Galaxy A55 (SM-A556E) · Android 17 · Kiddoware Kids Place 3.10.20 (970) · `com.kiddoware.kidsplace` · Free Version

## What matters on this phone

1. **App access has two separate controls.** Auto Approve is off, so new installs are not automatically added. Blocking unapproved apps opened from approved apps is also off. A restricted setup should test links and handoffs between apps. Kids Place warns that stricter blocking can break approved apps.
2. **Notification-bar protection needs verification.** Lock Notification Bar is checked. Android lists the Kids Place accessibility service as installed but disabled. The app describes that service as supporting the lock. Hiding the status bar alone does not confirm enforcement.
3. **Home is still Samsung One UI Home.** Lock home button is off. Start on device reboot applies only if Kids Place was active before reboot. Neither setting establishes an always-on child environment.
4. **Web filtering is off.** Internet is allowed, the Kids Place VPN is not authorized, and the Wi-Fi setting explicitly excludes cellular data. Treat browser content and individual app connectivity as unrestricted by these controls until tested.
5. **Reporting is on.** Usage access, crash reporting and analytics are enabled. Remote enrollment and actual data transmission were not verified.

## Evidence boundaries

**Observed** means a visible setting, menu or Android state read via ADB in the main phone profile. **Build** means the installed APK contains corresponding preference definitions, screens, components or user-facing text. These can include legacy, conditional and paid paths. An enabled switch records configuration only. No child-mode enforcement, purchase, enrollment, reboot, account change or network capture was performed.

## Observed settings

| Area | On or selected | Off or unselected |
|---|---|---|
| Manage Apps | Default User, Home, alphabetical order, all apps filter | Auto Approve |
| App boundaries | Block Play Store, allow closing the blocking overlay after a delay | Block Google App, block unapproved apps started from approved apps, allow recent-app switching |
| Launcher | Start on reboot if previously running, allow children to switch users | Lock home button, restart exited apps, keep home screen awake |
| System UI | Lock Notification Bar, incoming call alerts | Display Status bar, volume lock, brightness lock |
| Connectivity | Allow Internet Connection (Wi-Fi) | Airplane mode, child Wi-Fi toggle, always start Wi-Fi, web filtering |
| Reliability and reporting | Enable Reporting | Higher Reliability (battery optimization exemption) |
| Security | PIN, Kiddoware account selected for recovery | PIN plus fingerprint, account password for authentication |
| Privacy | Crash Reporting, Analytics | Error Logging |
| Android | Usage access, display over other apps, notification permission | Kids Place accessibility service, VPN authorization, active device administrator |

The Security screen offers PIN changes and describes offline PIN fallback for account-password authentication. Recovery selection does not confirm that recovery works. Auto Start Kids Place, Whitelist and Change volume were visible without a current value on the parent screen. Individual app selections, profile PINs, task contents and personal account details were excluded.

## Feature inventory

The live parent menu groups the first six entries below under Customize Content and Controls. The next eight appear under Premium Features. Menu placement does not prove every subfeature requires payment. Upgrade text specifically advertises per-app internet, screen time, web filtering, live alerts and remote control.

| Parent menu | Observed or supported by the installed build |
|---|---|
| Manage Apps | **Observed** user and category context, app search, per-app approval and internet controls, automatic approval of new installs, sorting alphabetically or by recent installation or use, filtering all, selected or unselected apps. **Build** group apps into categories for common rules. |
| Manage Browser | **Observed** menu and web filtering switch. **Build** Safe Browser integration, browser-wide filtering, custom content categories including games and social media, cloud website reports. |
| Manage Videos | **Observed** menu. **Build** Safe Video Player integration for selected YouTube, online and device videos. |
| Parental Controls | **Observed** controls in the table above, daily automatic start setup, whitelist for packages or processes absent from the launcher, volume adjustment. **Build** optional skip for today, Google Assistant and search restrictions, temporary Home assignment, toddler app relaunch. |
| Tasks | **Observed** menu. **Build** per-child tasks, daily progress, completion, adult PIN approval, premium remote approval, streaks and reward redemption. Rewards include minutes for one app, a category or all approved apps, pocket money and extra TV time. Pending-task reminders at 4 and 7 PM, email at 4 PM, home banner after 4 PM. |
| Kids Place Remote Control | **Observed** menu. **Build** parent-device setup, account linking, multiple devices, configuration sync, remote approval or removal of app access, settings, usage reports, blocked-app alerts, remote lock, messages, alarm sound and separate PIN for critical actions. |
| Wallpaper | **Build** wallpaper selection, crop, disable, allow children to choose, timed rotation within a category. |
| Timer | **Build** lock after 5, 15, 30 or 60 minutes, custom minutes or a clock time, no lock, clear temporary timer on exit, expiry warning and remaining-time overlay. |
| Screen Time Controls | **Build** device, app and category budgets, daily limits by weekday, allowed hours, blocked periods, unrestricted days, multiple timer profiles, calendar, usage details, usage reset and home-screen usage display. |
| Manage Users | **Build** child-specific app selections, optional individual PINs, switching users. Child profiles and timer profiles serve different purposes. |
| Advanced Security Settings | **Build** advanced timer, background blocking, block-message controls, always start at boot, device-admin uninstall protection, custom title, restart service after Android stops it, blocking interval and two-minute PIN lockout after three failed attempts. |
| User Interface Settings | **Build** default category, startup screen, title color, icon layout, size and stretching, font size, margins, fullscreen, hide Settings, grown-up mode at entry and exit, camera shortcut. |
| Backup and Restore | **Build** create, list, delete and restore cloud configuration backups, including from another device. Local backup and restore services are declared. Availability of a local user-facing workflow was not verified. |
| Manage Account | **Build** account creation or linking, sign-in, email verification, password recovery, remote setup and account deletion instructions. |
| Personal Settings | **Observed** Privacy, Security, Contact Us, License Status, Kids Place Plugins, Refer friends and Exit. **Build** support and feedback, trial and purchase flows, plugin shortcuts and recovery options. |

## Other capabilities and dependencies

- **Kids Mode and grown-up mode.** The build describes a child launcher showing approved apps, categories, user selection, usage overview, tasks, blocked-app feedback and parent exit. It also references split-screen restrictions. Child mode was not entered during this audit.
- **Stories.** The build includes a story reader with narration, mute, automatic page advancement, device language or English, French, German and Spanish, premium stories and parent reporting for text, audio, images, accuracy and suitability. Catalog availability was not verified.
- **Internet controls.** The build describes an Android VPN-based local firewall for per-app internet and a DNS filtering service. A visible icon in Manage Apps does not establish filtering. The phone's main profile contained only the Kids Place package from Kiddoware. Separate Safe Browser, Video Player and Picture Viewer packages were absent.
- **Remote data.** The remote setup disclosure lists installed app names and package identifiers, usage times and Kids Place settings for synchronization with Kiddoware. The disclosure describes intended collection. It does not establish what this phone has sent. Local reporting and remote enrollment are separate.
- **Compatibility.** Airplane mode, Wi-Fi, status-bar and task-switcher behavior depend on Android and Samsung restrictions. Incoming call alerts were visible. Full call or SMS blocking was not demonstrated.

## Verification still needed for an enforcement audit

With a parent present and a known exit method, test Home, Recents and the notification shade in Kids Mode, handoffs from a permitted app, timer expiry and reset, profile isolation, and behavior after reboot. Verify filtering separately on Wi-Fi and cellular. Paid controls, remote commands, backup restoration and companion apps require their respective setup. No settings were changed. The phone was returned to the top of the parent Settings screen.
