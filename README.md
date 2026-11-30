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

### Recovered AdsCoin HTTP protocol

Recovered from the supplied `all-traffic(2).mitm` capture:

- Observed host: `faucetwebservicemirror.mobilecloudmining.ru`.
- API path: `/R%7DR4i+jYzc89z-Q/api/v0.1.6/`.
- All captured calls use HTTPS POST and `application/x-www-form-urlencoded`.
- Captured Unity client headers: `User-Agent: UnityPlayer/6000.4.9f1 (UnityWebRequest/1.0, libcurl/8.10.1-DEV)`, `X-Unity-Version: 6000.4.9f1`, `Accept: */*`.
- `minVersion.php`: empty form body; plain-text response (`2.1.3` in this capture).
- `login.php`: `gpgsId=<Google Play Games Player ID>`; JSON profile response.
- `getConfig.php`, `getPaymentsHistory.php`, `getCoins.php`: `id=<internal AdsCoin user ID>`.
- `getConfig.php` returns JSON configuration; `getPaymentsHistory.php` returned the literal `empty`; `getCoins.php` returned a plain-text decimal balance.

The certificate presented by the observed mirror names `faucetwebservice.mobilecloudmining.ru`; that primary hostname did not appear as the HTTP Host in this capture. It is retained only as an unverified fallback. No reward-crediting endpoint or request parameters were present in this capture, so that part of the protocol remains unknown. The `key` property in the login response is not persisted or displayed.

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
