# AdsCoin Client

Android client built with Kotlin and Jetpack Compose.

**Android application ID / package name:** `ru.definitly.adsclient`.

## Implemented

- Google Play Games Services v2 sign-in check and interactive sign-in.
- Reads the real Play Games Player ID or uses the Player ID captured from the user's own original-app session.
- Stores a manually supplied original-app Player ID locally and reuses it automatically on subsequent launches.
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

## Google Play Games sign-in

The original `base.apk` contains the following Play Games integration data:

- Google Play Games App ID: `793425038307` (recovered from the APK's Google Play Games metadata/configuration).
- Unity Google Play Games Plugin: `2.1.0`.
- The original Unity client authenticates through Play Games and obtains the player identifier (`gpgsId`); it does not ask the user to type an email address into AdsCoin.

AdsClient now uses the recovered numeric App ID and starts the Play Games sign-in flow automatically on launch. If the device already has a valid Play Games session, it reuses that session; otherwise it asks Play Games to sign in, then obtains the real Player ID and sends it to the recovered AdsCoin `login.php` endpoint. A manual retry button remains available.

If Google Play Games rejects this package because it is not registered in the original project, the app provides a field for the real `gpgsId` observed in the original app's `login.php` request. Enter it once: the app stores it in its private SharedPreferences and automatically reuses it on subsequent launches. The identifier is deliberately not hardcoded in this public repository. This authenticates to the AdsCoin API; it does not make the APK a genuine Google Play Games client or reproduce the original APK's signature.

**Important registration limitation:** the APK does not contain a reusable OAuth Android client credential that can simply be copied into another package. AdsClient has application ID `ru.definitly.adsclient`, while the original game is registered under a different Android application identity. Google Play Games validates the registered package name and signing certificate. Therefore the extracted App ID is useful configuration, but it does not by itself authorize this new app. The Play Games Services project owner must link `ru.definitly.adsclient` and register the SHA-1 fingerprint of the signing certificate used for the installed build. Without that registration, Google may return an unregistered-client / developer configuration error; this cannot be fixed by changing the user's email or by copying an OAuth token from the APK.

Google Play Games supplies the authenticated player identity, not necessarily the user's Google email address. AdsClient uses the Player ID as required by the captured AdsCoin API.
## Rewarded ads

The video tab uses the official AppLovin MAX SDK (no CAS SDK).

Configure the app with an AppLovin MAX account that you control:
- `APPLOVIN_SDK_KEY`: SDK key from AppLovin Dashboard → Account → General → Keys.
- `APPLOVIN_REWARDED_AD_UNIT_ID`: a Rewarded ad unit created in MAX for the Android package `ru.definitly.adsclient`.

The values are read from Gradle properties or environment variables and are not committed to this repository. Example:

```bash
APPLOVIN_SDK_KEY="your-sdk-key" \
APPLOVIN_REWARDED_AD_UNIT_ID="your-max-rewarded-ad-unit-id" \
gradle :app:assembleDebug
```

You can also pass them as Gradle properties with `-PAPPLOVIN_SDK_KEY=...` and `-PAPPLOVIN_REWARDED_AD_UNIT_ID=...`.

The legacy `reward_zoneID` values recovered from the CDMApps APK are not MAX Ad Unit IDs and are not copied into AdsClient. MAX does not use a CAS `MANAGER_ID` or CAS `APP_ID`; it uses the MAX SDK key and a MAX ad unit ID.

The SDK reward callback only reports that MAX issued a reward event. It does not directly credit AdsCoin. The app refreshes the balance from the API; the backend must validate and credit the reward through an AppLovin server-to-server rewarded postback.

## Build

Open in Android Studio with JDK 17 and Android SDK 35, or use the GitHub Actions workflow.

- Workflow: .github/workflows/android.yml
- Build: gradle :app:assembleDebug
- Artifact: AdsCoinClient-debug
