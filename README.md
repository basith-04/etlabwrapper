# Campus Day

Campus Day is a native Android app for Vimal Jyothi Engineering College students. It uses the official ETLab sign-in and keeps timetable, attendance, and results on the device.

## Install on Android

Campus Day requires Android 12 or later. Use the [signed debug APK](app/build/outputs/apk/debug/app-debug.apk) from a local build. Copy it to your phone, open the file, and tap **Install**. If Android prompts you, allow installs from the app that opened the file.

Run this command to install from a computer with an authorized phone connected over USB.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Updates to an existing installation use the same signing key. Open Campus Day and tap **Sign in to ETLab**. To add the widget, long-press the Android home screen, open **Widgets**, and select **Campus Day**.

## Build the APK

Use Android SDK 37, Build Tools 36.0.0, and Android Studio's bundled JDK. Set `JAVA_HOME` and `ANDROID_HOME` for your machine or open the project in Android Studio.

```sh
./gradlew assembleDebug
```

The build produces the APK linked above. Run the unit tests and Android lint with the Gradle wrapper.

```sh
./gradlew testDebugUnitTest lintDebug
```

## Project documentation

- [Requirements](docs/requirements.md)
- [Layouts](docs/layouts.md)
- [ETLab and privacy](docs/data-and-privacy.md)
- [Visual design](design.md)
