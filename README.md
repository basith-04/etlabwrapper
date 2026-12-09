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

## Mandatory update releases

Keep the existing `app/google-services.json` in the checkout. Gradle's `verifyFirebaseConfig` task checks that it matches Firebase project `campus-9af14` and Android application ID `edu.vjec.campusday`. Both build variants process it locally, and Git ignores the file.

1. Increment `versionCode` in `app/build.gradle.kts`. Keep the application ID and sign the APK with the same certificate as the installed version.
2. Upload the signed APK to a GitHub Release and test the direct APK download and installation over the previous version. Use a versioned link in the form `https://github.com/basith-04/etlabwrapper/releases/download/<tag>/<asset>.apk`.
3. Publish `apk_url` and `min_supported_version_code` together in the same Firebase Remote Config change. The minimum is the oldest version code that can open the app.
4. Verify an older install stays blocked after returning from the browser without installing, and verify the updated app opens. If you need to roll back the requirement, publish a lower minimum with a valid APK URL.

Remote Config carries only release policy. Campus Day keeps the last valid policy on the device so mandatory updates still apply offline. Students need an APK that includes this gate before later minimum-version changes can prompt them to update.

## Project documentation

- [Requirements](docs/requirements.md)
- [Layouts](docs/layouts.md)
- [ETLab and privacy](docs/data-and-privacy.md)
- [Visual design](design.md)
