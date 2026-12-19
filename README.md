# BeatportDL

Minimalist dark-themed Android application (Kotlin + Jetpack Compose + Material 3) for downloading single tracks from Beatport and Beatsource directly to your device's `Downloads` folder.

> **Important Requirement:** An **active Beatport Streaming plan** is required to authenticate and download full audio files from `api.beatport.com/v4`.

## Features (v1)

- **Encrypted Credential & Token Storage:** Username, password, session cookie (`sessionid`), access token, refresh token, and expiry timestamp are stored in `EncryptedSharedPreferences` backed by Android Keystore (`AES256_GCM` / `AES256_SIV`) and excluded from Android Auto Backup.
- **Beatport v4 OAuth2 Chain:**
  1. `POST /auth/login/` with JSON `{username, password}` capturing the `sessionid` cookie.
  2. `GET /auth/o/authorize/?client_id=ryZ8LuyQVPqbK2mBX2Hwt4qSMtnWuTYSqBPO92yQ&response_type=code` inspecting the `Location` redirect header.
  3. `POST /auth/o/token/` form-encoded to obtain `access_token` and `refresh_token`.
  4. Proactive token refresh shortly before expiry, automatic full re-login fallback on refresh failure, and a single-retry `401` OkHttp interceptor.
- **Track Downloads:**
  - Supports single track URLs from `beatport.com` and `beatsource.com` (including localized paths such as `/es/track/...`).
  - Quality options: **Lossless (FLAC)** (default), **High (256 AAC)**, and **Medium (128 AAC)**.
  - Files are named `{artists} - {name} ({mix}).{flac|m4a}` with strict filesystem sanitization.
  - Writes to public `Downloads/<folder>/` via `MediaStore` on Android 10+ (API 29+) and legacy public Downloads storage with `MediaScannerConnection` on Android 7–9 (API 24–28).
  - Determinate and indeterminate progress display with cancel support and persisted recent download history.
- **Settings:** Default audio quality, sanitized download subfolder, optional completion notifications (`POST_NOTIFICATIONS`), force token cache refresh, clear history, and logout.

## Supported URL Examples

- `https://www.beatport.com/track/track-title/12345678`
- `https://beatport.com/es/track/track-title/12345678?ref=share`
- `https://www.beatsource.com/track/track-title/98765432`
- Numeric track ID: `12345678`

## Build & Run

1. Open the project in Android Studio (or use the included Gradle wrapper from a terminal with JDK 17+ and Android SDK installed).
2. Build the debug APK:
   ```bash
   ./gradlew assembleDebug --stacktrace --no-daemon
   ```
3. Run unit tests:
   ```bash
   ./gradlew :app:testDebugUnitTest --no-daemon
   ```
4. Install on a connected device or emulator:
   ```bash
   adb install -r BeatportDL.apk
   ```

## Security & Networking Notes

- Uses HTTPS-only traffic (`android:usesCleartextTraffic="false"`).
- Redacts `Authorization`, `Cookie`, and `Set-Cookie` headers in debug HTTP logs; release logging is disabled.
- Validates all redirect/download URLs to ensure HTTPS and block loopback/private hosts before streaming audio with a separate credential-free OkHttp client.

## Scope & Future Work

Version 1 focuses strictly on **single track URLs**. Support for full **releases**, **playlists**, **charts**, and queued batch downloads is planned for a future version.
