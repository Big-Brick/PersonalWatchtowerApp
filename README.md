# Personal Watchtower

Android 8.0+ reader and home-screen widget with a portable C++17 feed reader. The APK contains no account credentials.

## Install and update

Download [PersonalWatchtower.apk](https://github.com/Big-Brick/PersonalWatchtowerApp/releases/latest/download/PersonalWatchtower.apk) after the first signed release. Open the APK and choose Update on subsequent installs. Keep the app installed and retain its storage to preserve the encrypted device credentials.

The stable app checks the latest GitHub release at startup. Use **Ще → Перевірити оновлення застосунку** to check manually (also available on the connection and retry screens). On confirmation, the app downloads the APK for the selected release, checks its size, package, version and signing certificate, and opens Android's package installer. Allow installation from this app when prompted. Nothing is installed silently; development builds do not self-update. The release API and download do not use the Watchtower device keys.

The original 0.1 debug APK was signed on a temporary runner. Install the stable app alongside it and connect once. Check the news feed and add the stable widget before retiring the old installation. The stable package is `ua.bigbrick.watchtower.stable`. Development builds use a separate `.dev` suffix.

### One-time setup for the repository owner

From a trusted checkout on Ubuntu with OpenSSL and GitHub CLI authenticated as the repository admin, run:

```sh
bash scripts/setup-signing.sh
```

This creates a private PKCS#12 file at `~/.config/personal-watchtower/android-release.p12` (or under XDG_CONFIG_HOME), saves it as the GitHub Actions secret `WATCHTOWER_ANDROID_SIGNING` and starts a build. Keep an encrypted backup of that file. The file itself has an empty password and contains the signing key. Anyone with it can sign updates. Restore the same file if the secret is ever lost.

Every master build uses an increasing version code and publishes a public APK to GitHub Releases when the secret is configured. The workflow checks the previous release certificate and version before publishing. Keep the workflow name and file path stable for run numbering. Missing secrets trigger a disposable signing test without publishing an APK.

## Connect

1. Open [Devices](https://personal-watchtower.bigbrick.chatgpt.site/devices) in your signed-in browser. Choose **Тільки читання** and issue credentials for this device.
2. Paste the complete JSON into the app and tap **Підключити**. After a successful request only the encrypted credentials are saved, using Android Keystore.
3. Add **Personal Watchtower** (4×1 cells) from the launcher widget picker. Existing widgets may need to be removed and re-added to adopt the new dimensions. Tap the widget to open the app. Use **Оновити** to reload the feed and both counters. Background updates are scheduled every 30 minutes, subject to network and Android power policies.

The client only calls GET /api/client/v1/sync. Each refresh starts at cursor 0 and traverses the full feed because v1 has no unread-only filter. The C++ core identifies unread news from active lines and standalone items, and counts pending actions including snoozed ones. The app indexes all returned records in memory for browsing, filtering, and navigation between related sections. The widget skips that index. Opening news leaves it unread. Data is held in memory only. The launcher displays the latest widget counters with the time of refresh. Disconnect clears local credentials. Revoke the device on the site to invalidate its key.

## Build

Open the repository root in Android Studio with JDK 17 or 21, Android SDK 35, NDK 27.2.12479018 and CMake 3.22.1. Run `./gradlew :app:assembleDebug` (Windows: `gradlew.bat :app:assembleDebug`). Output: `app/build/outputs/apk/debug/app-debug.apk`. Use the signed release channel for updates.

For the shared core alone run `cmake -S . -B build/core`, `cmake --build build/core`, then `ctest --test-dir build/core --output-on-failure`. CMake retrieves the checksum-pinned [nlohmann/json 3.11.3](https://github.com/nlohmann/json/tree/v3.11.3) header during the first configuration.
