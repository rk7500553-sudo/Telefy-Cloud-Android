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
- [ ] Saved Messages browser and cloud file transfer
- [ ] Saved Messages cloud upload/download and folder index
- [ ] Backup, gallery, archive, search and cleaner features

**Current status:** Local device folder browsing is implemented using Android's Storage Access Framework. The app only receives access to the folder the user explicitly selects; it does not request broad all-files permission. The Connect Telegram screen asks only for a country calling code and phone number; login code and optional Two-Step Verification password follow. The app-wide Telegram API ID and API Hash are supplied to GitHub Actions from repository secrets and are not requested from each user. The official Telegram TDLib Java/JNI engine is built from the pinned upstream TDLib source in GitHub Actions and packaged into the APK. The Connect Telegram screen is wired for phone-number login, OTP verification and 2-Step Verification. Saved Messages browsing, upload/download, email verification and new-account registration are still follow-up work. The APK build must complete successfully before the new authentication flow can be tested on a device.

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


## Telegram TDLib integration

Telefy Cloud builds the official [Telegram TDLib](https://github.com/tdlib/td) Android Java/JNI client from a pinned upstream revision during GitHub Actions. Native libraries are packaged for Android ABIs and are not checked into the repository. The TDLib database encryption key is encrypted locally using Android Keystore. The shared API ID and API Hash are injected at build time from GitHub Actions secrets. Each user signs in with their own phone number and Telegram verification code. TDLib is distributed under the Boost Software License 1.0; see [licenses/TDLIB_BOOST_LICENSE_1_0.txt](licenses/TDLIB_BOOST_LICENSE_1_0.txt).
