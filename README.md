# Telefy Cloud for Android

An Android cloud-file-manager project inspired by the supplied Telefy Cloud UI references.

## Current milestone

- [x] Android/Kotlin/Jetpack Compose project scaffold
- [x] Screenshot-inspired onboarding and Telegram connect UI
- [x] Five-item floating bottom navigation
- [x] GitHub Actions debug APK build workflow
- [x] Android Storage Access Framework folder picker with persisted folder permission
- [x] Local folder listing, nested folder navigation, refresh and open-file action
- [x] Telegram API ID/API Hash configuration UI with local Android Keystore encryption
- [ ] Telegram MTProto/TDLib account authentication
- [ ] Saved Messages cloud upload/download and folder index
- [ ] Backup, gallery, archive, search and cleaner features

**Current status:** Local device folder browsing is implemented using Android's Storage Access Framework. The app only receives access to the folder the user explicitly selects; it does not request broad all-files permission. The Connect Telegram screen accepts API ID, API Hash, country calling code and phone number. The API Hash is encrypted locally using Android Keystore. The actual TDLib/MTProto login engine, OTP/2-step verification, Saved Messages sync, cloud upload/download and backup are not yet implemented; the Send code button remains disabled until a real Telegram client engine is integrated.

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

Users can enter their own API ID and API Hash on the Connect Telegram screen. Each user can obtain app credentials from https://my.telegram.org. The API Hash is encrypted on-device with Android Keystore and is not written to this repository. API credentials identify the Telegram client application; each person still signs in with their own Telegram phone number and verification code. A real user-account client must use Telegram's supported MTProto client stack (for example TDLib), not the Bot API. Follow Telegram's API terms and current technical limits.

## Package

`app.telefy.cloud`
