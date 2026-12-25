# MonoLauncher

MonoLauncher is an offline fork of [Olauncher](https://github.com/tanujnotes/Olauncher) for Android 7.0 and later. App search runs on the device. Settings, home assignments, and hidden apps stay in local preferences. The launcher requests no internet permission and schedules no wallpaper downloads.

Swipe up for apps, swipe down for notifications, or long press Home for settings. Assign apps to left and right swipes in Settings. To use a plain wallpaper, open Settings and tap Wallpaper. Double tap to lock and screen time are optional and use Android permissions explained in the app.

Build the debug APK with JDK 17, Android SDK 36, and `./gradlew :app:assembleDebug`. Run unit tests with `./gradlew :app:testDebugUnitTest`.

Based on Olauncher by Tanuj and contributors. [GNU GPLv3](LICENSE).
