# Ads Client (starter)

Android Studio starter project: Kotlin + Jetpack Compose.

## Included
- Profile / video / history screens
- AdsCoin API calls for `login.php` and `getCoins.php`
- Main and mirror API base URLs recovered from the supplied APK
- Blank CAS configuration fields in `CasConfig.kt`
- Rewarded-ad interface placeholder

## Important implementation status
- Google Play Games sign-in is **not wired yet**. The Player ID field is a temporary test input.
- CAS SDK is **not included**. Add the official SDK/dependency and configure `CasConfig.kt` when credentials are available.
- Reward callback is an interface only; no reward is fabricated or locally credited.
- The exact `login.php` JSON schema is not yet fully verified. The current parser looks for `id` defensively.
- Registration and payment history are not wired because their response schemas need further inspection.
- Test against an account and API access you are authorized to use.

## Build
Open this folder in Android Studio (JDK 17, Android SDK 35), sync Gradle, then run `app`.

## Files to configure later
`app/src/main/java/ru/adscoin/client/CasConfig.kt`


## GitHub Actions

Workflow: `.github/workflows/android.yml`

- Runs on pushes and pull requests to `main`, `master`, and `develop`, and via **Actions → Android CI → Run workflow**.
- Uses JDK 17, Gradle 8.11.1 and Android SDK 35.
- Builds `:app:assembleDebug`.
- Publishes `app-debug.apk` as the `AdsCoinClient-debug` workflow artifact.

No signing secrets are required for the debug build. A signed release workflow can be added later when a keystore and GitHub Actions secrets are ready.
