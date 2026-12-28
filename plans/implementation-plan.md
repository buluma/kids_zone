# Kids Zone implementation plan

Build an offline-first Android child launcher with parent controls, including the capabilities identified in the [Kids Place audit](../kids-place-audit.md). Use original code, design and licensed or original content. All features are available without subscription, advertising or third-party analytics. The audit is a feature inventory. Paid screens were largely inaccessible, so validate behavior against the acceptance criteria below.

## Delivery strategy

Managed mode is the primary target for dedicated children’s devices. Build managed Home and lock task into Milestone 1a. Complete Milestone 6 immediately after Milestone 2 before independent handover. Standard mode is for supervised use only and can ship separately after Milestone 2. Milestones 3–5 remain optional. The app is for the family's own devices and will not be published on Google Play. Keep the existing Samsung launcher available during development. Test managed-device restrictions separately on a dedicated test device.

| Milestone | Depends on | Usable outcome |
|---|---|---|
| 0. Enforcement spike | None | A recorded decision on how each mode contains a child, with known escapes |
| 1. Local launcher | 0 | A parent configures profiles, managed Home and an offline timer on a disposable device |
| 2. Rules and time | 1 | Each child has independent limits, schedules and reports. Supervised standard-mode release |
| 3. Tasks and stories | 2 | Children earn time or other rewards with parent approval |
| 4. Internet and media | 1, 2 | Parents curate browsing, videos and network access |
| 5. Family dashboard (deferred) | 2, 3 | Parents optionally manage multiple devices and restore backups |
| 6. Managed release | 0, 2 | Required dedicated-device verification before independent handover |

## Proposed architecture

- Android uses Kotlin, Jetpack Compose, Room for structured local records and DataStore for small preferences. Start with a single app and separate policy logic from Android services and UI.
- A local policy evaluator takes a child profile, target app, current time, schedules, usage and rewards. It returns an access decision, reason and remaining time. Both launcher and parent preview use it.
- Keep child profiles, timer profiles and Android users distinct. Child profiles separate launcher rules and records. They share the underlying Android user's app data and signed-in accounts.
- Use WorkManager only for deferrable work. It cannot end an app session on time. Plan for a foreground service while a timer or budget is active, evaluate AlarmManager for time-sensitive reminders, and test background and boot start restrictions on the target Android version. Recalculate limits on resume and recovery. A delayed notification must never grant extra usage.
- Deferred with Milestone 5: optional Heimdal services use Bun, PostgreSQL, a React and TypeScript dashboard and Docker. Evaluate Firebase Cloud Messaging for wake-ups with authenticated sync on reconnect. Keep policy enforcement local during outages.
- Distribute signed APKs directly to family devices. Google Play policy declarations do not apply. Milestone 0 settles the minimum Android version, install method and permissions. The first physical compatibility target is the Galaxy A55 on Android 17.

## 0. Enforcement spike

Use a throwaway app. Its code does not carry into Milestone 1. See the [Milestone 0 findings and release decision](milestone-0-results.md).

- [ ] On the Galaxy A55, test usage access with an overlay, then an accessibility service. For each, try Home, Recents, notification shade, split screen, Assistant, links and handoffs from an approved app, and reboot. Measure how long a blocked app stays usable before it is covered.
- [ ] Treat accessibility as optional. Android 17's opt-in Advanced Protection [reportedly removes access for apps that are not accessibility tools](https://thehackernews.com/2026/10/android-17-advanced-protection-locks.html). Confirm this on the device and record what still works without it.
- [x] On a disposable emulator or dedicated test device, test device-owner lock task with an allowlist, including blocking activities that are not allowlisted from starting inside a locked task. Never reset a personal phone for this test.
- [x] Choose the install method. [Android developer verification](https://android-developers.googleblog.com/2026/03/android-developer-verification-rolling-out-to-all-developers.html) is expanding globally in 2027. Compare ADB installs, which are reportedly exempt, with a limited distribution account. Check current Google documentation for device caps and dates.
- [ ] Create a release signing key, keep it out of the repository and back it up. Without it, installed copies cannot be updated in place.
- [x] Record the minimum Android version, required permissions, chosen mechanism per mode and known escapes.

**Acceptance** — A written decision backed by observed results states what standard mode blocks, what it only discourages and what needs managed mode. The parent selected managed mode as the primary target after the standard-mode tests. Open safety checks still gate independent handover.

### Threat model

The adversary is a curious child holding an unlocked phone, without the parent PIN or a computer. Milestone 0 fills in observed results. These are the starting expectations.

| Attempt | Standard mode | Managed mode |
|---|---|---|
| Open Settings, force-stop, clear data or uninstall | Settings is unapproved. Block access where the mechanism allows and list any remaining route | Blocked by lock task and device-owner restrictions |
| Reboot | Restore child mode when possible. Tell the parent about any gap | Child mode resumes after boot |
| Safe mode | Not preventable. Detect afterwards and tell the parent | Restrict through device-owner policy |
| Change the clock | Never grants extra time | Blocked through device-owner policy |
| ADB | Out of scope without a computer. Keep USB debugging off after installation | Disabled through device-owner policy after setup |

## 1. Local launcher

[Implementation and emulator results](milestone-1-results.md). Checkmarks track implementation. Galaxy checks and the dedicated-device release gate remain open.

### 1a. Handover

- [x] Create the Android project, reproducible debug build, lint and unit-test CI. Add a test fixture with two children and different approved apps.
- [x] Implement parent setup, PIN change, retry throttling and optional biometric access. Store only a salted, slow hash of the PIN. Explain that device biometrics may include other enrolled users. Require fresh parent authentication for sensitive actions.
- [x] Provide offline recovery through a random one-time code shown once at setup for the parent to store off the phone. Store only its hash, throttle attempts, and issue a new code after use. Never offer recovery that a child can complete from the phone alone.
- [x] Add child profiles, optional profile PINs, controlled switching, app search and explicit approval of newly installed apps. Handle removal and reinstall.
- [x] Build child Home with an icon grid, labels and parent exit. For managed devices, configure persistent Home, device-owner lock task, approved packages and in-task activity blocking. Verify parent-authenticated exit, emergency access, restart and reversal. Keep default Home optional in supervised mode.
- [x] Add one basic session timer with presets, an expiry warning and a lock at expiry, using the mechanism chosen in Milestone 0.
- [x] Show which permissions are required, granted, revoked or unavailable. Keep parent recovery and emergency access available.

**Acceptance** — In airplane mode, create two profiles, launch different approved apps, switch profiles, restart the app and recover parent access. Verify child actions cannot edit parent settings. On the Galaxy A55, test Home, Recents, the notification shade, app handoffs, timer expiry, reboot, reaching the emergency dialer and repeated wrong PINs. Every escape is either blocked or listed as a known limit in the app.

### 1b. Personalization and export

This does not block Milestone 2.

- [x] Add per-profile categories, startup category, sorting, selection filters, fullscreen controls, optional camera shortcut, colors, fonts, wallpaper cropping and rotation.
- [x] Add privacy settings, local diagnostics and support.
- [x] Add encrypted local configuration export and restore. Derive the key from a parent passphrase, because a Keystore key cannot move to another device. Exclude the PIN, recovery code and device-specific grants.

**Acceptance** — Restore an export on a clean test installation on another device or emulator. Confirm that a wrong passphrase fails without changing anything and that missing packages remain unapproved.

## 2. Rules, screen time and reporting

- [ ] Extend the basic timer with custom minutes, end time, optional remaining-time overlay and clear-on-exit. Add calendar editing, weekday rules, school mode, bedtime, blocked windows and unrestricted days.
- [ ] Track foreground use by device, category and app. Apply the rule precedence below. Define rollover caps and manual reset history.
- [ ] Measure elapsed use with monotonic time and save checkpoints. If wall-clock time and monotonic time disagree, hold the daily reset until automatic time is restored or a parent confirms. After a reboot, resume from the last checkpoint. If the clock reads earlier than that checkpoint, keep the used time. A timezone change never grants a second daily budget.
- [ ] Add daily automatic start, skip today, optional toddler relaunch, blocked-app explanations, approved helper packages, usage summaries, trends and a parent-visible event history.
- [ ] Evaluate cross-app handoffs, Play Store, Assistant, Home, Recents, split screen, notification shade, screen timeout, calls, brightness, volume and connectivity controls. Show unsupported controls as unavailable. Distinguish launcher-only rules from Android-enforced restrictions.
- [ ] Recover after process death, reboot and permission loss. Record gaps in usage evidence and tell parents when a control stops working. If usage access is lost, block apps that have a time limit until it returns. Keep emergency access and parent exit working.

### Rule precedence

Rule 1 always wins. The policy evaluator then checks the rest in order and stops at the first denial. Write a test for each row and each adjacent pair before implementing schedules.

| Order | Rule | Effect |
|---|---|---|
| 1 | Emergency access and parent exit | Always available |
| 2 | Unapproved or explicitly blocked app | Deny |
| 3 | Bedtime, blocked windows and school mode | Deny, except apps the parent allows for that window |
| 4 | Expired session timer | Deny |
| 5 | Unrestricted day | Skip budgets only. Rules 2–4 still apply |
| 6 | App, category and device budgets | Deny when the shortest remaining budget reaches zero |

Bonus and rollover minutes raise only the budget they name. An app bonus does not extend an exhausted device budget. A general bonus raises the device budget.

**Acceptance** — Use a fake clock to test overlapping budgets, overnight schedules, midnight, timezone changes, clock changes in both directions, lost usage access, screen-off time, app switches and reboot. On hardware, compare actual foreground time with reports and record which exits standard mode permits.

### Supervised standard-mode release

- [ ] Run accessibility, battery, upgrade and privacy checks on the family's devices. Confirm that an update signed with the release key keeps existing data. Write setup, recovery and rollback instructions.
- [ ] Resolve lockout, data-loss and profile-isolation failures before handing a phone to a child.

## 3. Tasks, rewards and stories

- [ ] Add per-child recurring tasks, reminders, a pending-task banner, completion requests, parental approval, daily progress and streaks.
- [ ] Record reward grants and redemption once per approval. Support app, category and general bonus minutes, reading goals, pocket money and TV-time records. Add requests for extra time.
- [ ] Build a story library with offline reading, narration, mute, automatic page advance, language selection and parent content reporting. Track content licenses and supported languages.

**Acceptance** — Repeated taps, restart and duplicate approvals never double a reward. Verify profile isolation, expiry and bedtime precedence. Read and resume a downloaded story offline.

## 4. Internet and media

- [ ] Create a parent-managed browser allowlist, category rules, optional local site reports and safe handling of redirects, external links and downloads.
- [ ] Implement opt-in per-app network blocking and DNS filtering with Android VpnService. Explain coverage limits for encrypted DNS and external browsers. Warn before replacing another VPN, including Tailscale. Keep Wi-Fi and cellular test results separate.
- [ ] Add approved local media, playlists and provider-supported online playback. Avoid unrestricted navigation from embedded video. Document provider and offline limitations.

**Acceptance** — Test allowed and blocked apps and sites over Wi-Fi and cellular, VPN refusal, an existing VPN, disconnects, reboot and external navigation. Verify the UI reports loss of filtering immediately when detected.

## 5. Optional family dashboard and backups (deferred)

Do not start this without a specific need, such as managing several devices remotely. Local export in Milestone 1b covers backup until then. Revisit the scope first, because a single family may not need every item below.

- [ ] Add parent accounts, recovery, revocable device pairing, family roles, device list, unlinking and account deletion. Require explicit enrollment and show what information leaves the phone.
- [ ] Sync versioned policies, app approvals, schedules and opt-in reports. Provide remote task approval, installation requests, extra-time requests, blocked-app alerts, optional email reminders, messages, alarm and child-mode lock. Require renewed authentication for critical commands.
- [ ] Record command expiry, unique IDs, delivery, acknowledgement and failure. Reject stale or repeated commands and show pending status while offline. Preserve local parent recovery.
- [ ] Add encrypted backup creation, listing, deletion, restore preview, migration and rollback. Exclude credentials and device-specific grants. Define retention and deletion controls.
- [ ] Prepare a Heimdal deployment plan with separate secrets, authenticated transport, database migrations, restore tests and rollback. Confirm deployment scope before making infrastructure changes.

**Acceptance** — Test two families and multiple devices. Deny cross-family reads and actions. Disconnect the server, continue local enforcement, reconnect and verify each pending action applies at most once. Restore to a second device without copying credentials.

## 6. Managed release

- [ ] Validate the Milestone 1 implementation on a dedicated physical test device. Repeat the blocked-dialog navigation and reboot tests. Document prerequisite resets, allowlisted apps, uninstall restrictions, parent exit, emergency access and deprovisioning. Never reset a personal phone for this test.
- [ ] Maintain a capability matrix by Android version, manufacturer and mode. Mark each control verified, limited, unavailable or untested. Include notification access, navigation, app switching, boot recovery, battery restrictions and offline operation.
- [ ] Repeat the standard-mode release checks in managed mode, and add localization, export recovery and bundled content rights for any milestone that shipped since. Extend the setup, recovery and rollback instructions to cover managed mode.

**Acceptance** — Demonstrate safe handover and recovery in each supported mode. Record device, OS, build, expected result and observed behavior. Resolve lockout, data-loss and profile-isolation failures before release.

## First implementation increment

Use the managed-mode decision from Milestone 0. Write failing policy tests for approved, unapproved and newly installed apps in two profiles. Build the smallest parent app picker and child grid that satisfy them. Verify the offline picker without elevated permissions, then test persistent Home and lock task on a disposable managed emulator. Never change the personal Galaxy’s launcher for these tests.
