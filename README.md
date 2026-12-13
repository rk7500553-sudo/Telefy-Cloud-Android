# Telefy Cloud for Android

An Android cloud-file-manager project inspired by the supplied Telefy Cloud UI references.

## Current milestone

- [x] Android/Kotlin/Jetpack Compose project scaffold
- [x] Screenshot-inspired onboarding and Telegram connect UI
- [x] Five-item floating bottom navigation
- [x] GitHub Actions debug APK build workflow
- [x] Android Storage Access Framework folder picker with persisted folder permission
- [x] Local folder listing, nested folder navigation, refresh and open-file action
- [x] App-wide Telegram API ID/API Hash configuration through GitHub Actions secrets (no per-user credential entry)
- [x] Official TDLib Java/JNI Android integration in GitHub Actions
- [x] Phone-number login request, OTP verification and 2-Step Verification password flow
- [x] Saved Messages browser with paginated history loading
- [x] Saved Messages upload/download/delete actions (requires real-device Telegram testing)
- [x] Local file search, storage analysis, large-file/duplicate/hidden-file scans, downloads folder, recycle bin, ZIP tools and installed-app listing (requires real-device permission testing)
- [ ] Backup and gallery-specific workflows

**Current status:** Local device folder browsing is implemented using Android's Storage Access Framework. The app only receives access to the folder the user explicitly selects; it does not request broad all-files permission. The Connect Telegram screen asks only for a country calling code and phone number; login code and optional Two-Step Verification password follow. The app-wide Telegram API ID and API Hash are supplied to GitHub Actions from repository secrets and are not requested from each user. The official Telegram TDLib Java/JNI engine is built from the pinned upstream TDLib source in GitHub Actions and packaged into the APK. The Connect Telegram screen is wired for phone-number login, OTP verification and 2-Step Verification. Saved Messages browsing now supports loading older pages in batches of 100 messages, and file upload/download/delete controls are wired to TDLib. Supported file previews currently include documents, videos, audio, animations, photos and voice notes. Email verification and new-account registration are still follow-up work. The APK build must complete successfully before the new authentication flow can be tested on a device.

## Build

The GitHub Actions workflow builds a debug APK on pushes to `main` and on pull requests. Open the repository's **Actions** tab, select the latest **Android CI** run, and download the `telefy-cloud-debug-apk` artifact after a successful build.

Local build requirements:
- JDK 17
- Gradle 8.13
- Android SDK platform 36 and build tools installed

Run:

```bash
gradle assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Telegram API credentials

The app-wide API ID and API Hash are supplied to GitHub Actions as repository secrets (`TELEGRAM_API_ID` and `TELEGRAM_API_HASH`) and embedded into the APK at build time. End users do not need to enter API credentials; each person signs in with their own Telegram phone number, login code and optional Two-Step Verification password. Do not commit API credentials to source control. The local Android Keystore store is used for the TDLib database encryption key. A real user-account client must use Telegram's supported MTProto client stack (for example TDLib), not the Bot API. Follow Telegram's API terms and current technical limits.

## Package

`app.telefy.cloud`


## Telegram TDLib integration

Telefy Cloud builds the official [Telegram TDLib](https://github.com/tdlib/td) Android Java/JNI client from a pinned upstream revision during GitHub Actions. Native libraries are packaged for Android ABIs and are not checked into the repository. The TDLib database encryption key is encrypted locally using Android Keystore. The shared API ID and API Hash are injected at build time from GitHub Actions secrets. Each user signs in with their own phone number and Telegram verification code. TDLib is distributed under the Boost Software License 1.0; see [licenses/TDLIB_BOOST_LICENSE_1_0.txt](licenses/TDLIB_BOOST_LICENSE_1_0.txt).
