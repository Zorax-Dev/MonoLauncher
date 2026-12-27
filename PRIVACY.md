# MonoLauncher — Privacy Policy

**MonoLauncher** is a free, open-source, fully offline Android launcher licensed under the GNU General Public License v3.0 (GPL-3.0).

## Zero Data Collection

- **No internet permission:** MonoLauncher does not declare `android.permission.INTERNET` and cannot send data over any network.
- **No analytics, ads, or trackers:** MonoLauncher contains no Google Play Services, Firebase, crash-reporting SDKs, advertising SDKs, or third-party telemetry.
- **No cloud backup:** `android:allowBackup` is disabled, so app settings and local usage records stay strictly on your device.
- **No remote accounts or servers:** All search, themes, rules, counters, and usage charts are computed locally on your phone.

## Optional Permissions & Local Usage

MonoLauncher only uses the permissions you choose to grant for specific features. All data stays on your device:

- **Accessibility Service (`BIND_ACCESSIBILITY_SERVICE`)** — Optional. Used for double-tap-to-lock and distraction reducers (app/website blocking, short-form video counter & blocker, Focus Mode, grayscale overlay, UI Hider, and break reminders). Nothing is recorded or transmitted.
- **Usage Access (`PACKAGE_USAGE_STATS`)** — Optional. Reads local foreground app usage to show your on-device 7-day Usage chart, daily limits, and home-screen timer.
- **Display Over Other Apps (`SYSTEM_ALERT_WINDOW`)** — Optional. Shows mindful reminders and the draggable reel/short counter overlay above selected apps.
- **Notifications (`POST_NOTIFICATIONS`)** — Optional. Posts local Focus Mode timers, mindful nudges, and scheduled digest notifications.
- **Do Not Disturb Access (`ACCESS_NOTIFICATION_POLICY`)** — Optional. Lets Auto DND and Focus Mode toggle DND during your configured schedules.
- **Notification Access (`BIND_NOTIFICATION_LISTENER_SERVICE`)** — Optional. Lets Scheduled Notifications hold non-urgent alerts until your chosen digest time. Notification contents are never uploaded or permanently stored.
- **Device Admin (`BIND_DEVICE_ADMIN`)** — Optional legacy fallback for locking the screen on older Android versions.
- **Uninstall Apps (`REQUEST_DELETE_PACKAGES`)** — Used only when you explicitly choose to uninstall an app from the drawer.
- **Wallpaper (`SET_WALLPAPER`)**, **Status Bar (`EXPAND_STATUS_BAR`)**, **Alarm (`SET_ALARM`)**, **Vibrate (`VIBRATE`)**, and **Hidden/Private Profiles (`ACCESS_HIDDEN_PROFILES`)** — Used solely for core launcher actions on your device.

## Revoking Access & Deleting Data

You can revoke any optional permission at any time in Android Settings, or clear MonoLauncher's app storage / uninstall it to permanently delete all local settings and usage logs.

## Third-Party Credits & Licenses

- Base launcher architecture adapted from [Olauncher](https://github.com/tanujnotes/Olauncher) (GPL-3.0).
- Distraction reducers and Usage dashboard adapted from [curbox-android](https://github.com/curbox-app/curbox-android) (GPL-3.0-or-later).
- Theme palette data from [colorcombinations.org](https://colorcombinations.org) (CC BY 4.0) via [mattdesl/dictionary-of-colour-combinations](https://github.com/mattdesl/dictionary-of-colour-combinations) (MIT).

## Contact

For privacy questions or security reports, open an issue at [github.com/Zorax-Dev/MonoLauncher/issues](https://github.com/Zorax-Dev/MonoLauncher/issues).

*Effective date: 2026-12-27*
