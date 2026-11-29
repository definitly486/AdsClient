# AdsCoin Client

Android client built with Kotlin and Jetpack Compose.

**Android application ID / package name:** `ru.definitly.adsclient`.

## Implemented

- Google Play Games Services v2 sign-in check and interactive sign-in.
- Reads the real Play Games Player ID; no manual Player ID field.
- Sends gpgsId to login.php.
- Parses the confirmed AdsCoin profile fields: internal ID, name, country, balance, referral code/count/income, impression cost and payout destinations.
- Calls getCoins.php, getConfig.php, and getPaymentsHistory.php.
- Persists the last AdsCoin profile and IDs locally; PGS authentication is rechecked with the SDK on each launch.
- Uses the primary API and mirror as fallback.
- GitHub Actions builds a debug APK and uploads it as an artifact.

The endpoint parameters and response formats were checked against the supplied all-traffic.mitm capture. The private key field present in the login response is intentionally not stored or displayed.

## Required Google Play Games setup

The project ID is currently a placeholder (0) in app/src/main/res/values/strings.xml.

1. Create or select a Play Games Services project in Google Play Console.
2. Link the Android app with package name `ru.definitly.adsclient`.
3. Configure the OAuth Android client using the new package name and SHA-1 certificate fingerprints used for the build.
4. Replace game_services_project_id with the numeric Play Games Services project ID.
5. Add the app as a tester / publish the Play Games Services configuration as appropriate.

Changing the application ID creates a different Android app identity. Update the linked Android app and OAuth credentials in Google Play Console; existing installations of the old package will not be upgraded in place.

Until this is configured, the application can compile, but Google Play Games authentication will not complete.

## Rewarded ads

The rewarded-ad screen remains deliberately disabled. No CAS Manager ID, App ID or Rewarded Ad Unit ID was supplied, and the official CAS SDK is not configured. The app does not fabricate ad completion or credit coins locally. Add credentials for an account you control and the matching official SDK integration before enabling rewarded ads.

## Build

Open in Android Studio with JDK 17 and Android SDK 35, or use the GitHub Actions workflow.

- Workflow: .github/workflows/android.yml
- Build: gradle :app:assembleDebug
- Artifact: AdsCoinClient-debug
