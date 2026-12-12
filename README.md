# Telefy Cloud for Android

An Android cloud-file-manager project inspired by the supplied Telefy Cloud UI references.

## Current milestone

- [x] Android/Kotlin/Jetpack Compose project scaffold
- [x] Screenshot-inspired onboarding and Telegram connect UI
- [x] Five-item floating bottom navigation
- [x] GitHub Actions debug APK build workflow
- [ ] Real Android file access and SAF browsing
- [ ] Telegram MTProto/TDLib account authentication
- [ ] Saved Messages cloud upload/download and folder index
- [ ] Backup, gallery, archive, search and cleaner features

**Important:** The current commit is a UI/build scaffold. Telegram login, cloud storage, and backup are not yet implemented. The Send code button is intentionally not connected to a fake authentication flow.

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

## Telegram API setup (future milestone)

A real user-account client must use Telegram's supported MTProto client stack (for example TDLib), not the Bot API. Telegram API credentials must be configured securely and must never be committed to this repository. Follow Telegram's API terms and current technical limits.

## Package

`app.telefy.cloud`
