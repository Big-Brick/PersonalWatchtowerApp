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

1. Open [Devices](https://personal-watchtower.bigbrick.chatgpt.site/devices) in your signed-in browser. Enter a device name and issue credentials for this device.
2. Paste the complete JSON into the app and tap **Підключити**. After a successful request the credentials are encrypted using Android Keystore.
3. Add **Personal Watchtower** (4×1 cells) from the launcher widget picker. Existing widgets may need to be removed and re-added to adopt the new dimensions. Tap the widget to open the app. Use **Оновити** to reload the feed and both counters. The widget displays the last successful sync time. Periodic polling is disabled. Push delivery is a separate future step.

## Check schedule

Open **Розклад** in the bottom bar. **Тиждень** groups planned runs from Monday through Sunday by Kyiv time, with daily checks on every day and today's group highlighted. **Інші** lists monthly and one-time checks separately. Counts refer to scheduled runs in each view. Tap a row for worker details. The view uses cached rules for enabled workers on non-archived lines and works offline. It does not start checks. Tap a worker and choose **Редагувати графік** to change its daily, weekly, monthly or one-time schedule in Kyiv time. Review the server-calculated next run and cancelled pending jobs before saving. Editing requires an internet connection; stale or actively running worker changes are rejected.

## Notes

Use **Нотатки** for the notebook, tags, tasks, reminders and archive. Select article text and choose **У нотатку**, or link an existing note. News links are many-to-many. The app retains active notes and their source stories. Editing, linking, archiving, skipping and delaying require a connection. Completing a task or an occurrence works offline. The server advances repeating reminders on synchronization, using Kyiv calendar rules. The first sync after upgrading replays the existing queue and rebuilds the snapshot in a transaction.

The widget displays unread news and unique active notes with deadlines, as **due soon including overdue / total**. Change the default 24-hour window under **Ще**. Tap the deadline count for the list. Android schedules local notifications for synced reminders, subject to notification permission and system alarm delays. A snooze delays the alert without changing the deadline.

## Offline reader

The app and widget share a per-device SQLite database in Android private no-backup storage. Cached content is plaintext inside the app sandbox. Disconnect removes credentials and queues cache deletion. Revoke the device on the site to prevent future downloads. Revocation cannot erase data already downloaded onto an offline device.

The first sync starts at zero. Opening or returning to the app, reconnecting while open, manual refresh and widget setup trigger GET /api/client/v1/sync?compact=1&notes=1 with the last committed cursor. A failed offline refresh schedules a one-shot network job. The C++ core applies ordered changes, deletes and status patches in a single transaction with the cursor. On failure the previous snapshot remains readable. All paired devices can send status changes, including devices previously registered for reading only. Opening a news item with its full text marks it as read, including when opened from a related record. Browsing the list alone leaves it unread. Cards distinguish **Повний текст** from **Уривок** using the actual line layout and the preview length limit.

Use **Позначити прочитаною** on an unread card to mark it without opening it. Use **Виконано** on a reminder. The SQLite outbox persists each mark before updating the UI and widget. Sync posts it to /api/client/v1/operations using the same operation ID and UTC timestamp on retries. The queued overlay is removed when the server state and cursor commit together. Disconnect discards unsent changes.

**Відкласти…** requires connectivity and offers presets and a custom date and time in Kyiv. Snoozing never changes the deadline.

**Ще → Кеш новин** controls how long to keep read news bodies (default 90 days). Unread news, news linked to active notes and news with pending actions remain available.

**Перевірки** opens all recent check results, newest start first. **Ще → Кеш перевірок** sets an independent window (default 30 rolling days) for both read and unread reports. Local reads and sync prune old checks to an ID, start time, line and sync version for paging and news associations. Increasing the window restores missing reports on sync. At the end of the list, **Завантажити попередні 30 днів** fetches another fixed 30-day interval via GET /api/client/v1/bodies in batches of up to 40. These reports stay in memory until you leave the tab. No history request changes the sync cursor.

## News Markdown

News previews and articles render Markdown offline with Markwon. The cache retains the source. HTML and remote images are disabled. Only HTTP(S) destinations are active.

Android smoke check with a news body starting with `[Source](https://example.org)` followed by a blank line and `- **[Game](https://example.org/game) · 257 грн**`:

- Check the preview shows the link labels. Tapping the excerpt opens the article.
- Tap **Game** in the article to open the game URL. Long-press a phrase and choose **У нотатку** to copy the visible selection.
- Verify a short label with a URL longer than 350 characters still counts as full text if it fits three lines. A four-line article should show the excerpt hint.
- Check that `[local](file:///tmp/test)` is inert and a plain HTTPS URL remains clickable.

## Build

Open the repository root in Android Studio with JDK 17 or 21, Android SDK 35, NDK 27.2.12479018 and CMake 3.22.1. Run `./gradlew :app:assembleDebug` (Windows: `gradlew.bat :app:assembleDebug`). Output: `app/build/outputs/apk/debug/app-debug.apk`. Use the signed release channel for updates.

For the shared core alone run `cmake -S . -B build/core`, `cmake --build build/core`, then `ctest --test-dir build/core --output-on-failure`. CMake retrieves the checksum-pinned [nlohmann/json 3.11.3](https://github.com/nlohmann/json/tree/v3.11.3) header and SQLite 3.50.4 amalgamation during the first configuration.
