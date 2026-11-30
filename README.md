# AdsCoin Client

Android client built with Kotlin and Jetpack Compose.

**Android application ID / package name:** `ru.definitly.adsclient`.

## Implemented

- Google Play Games Services v2 sign-in check and interactive sign-in.
- Reads the real Play Games Player ID or uses the Player ID captured from the user's own original-app session.
- Stores a manually supplied original-app Player ID locally and reuses it automatically on subsequent launches.
- Sends gpgsId to login.php.
- Parses the AdsCoin profile including the server-issued `key`; the key is encrypted with an Android Keystore AES-GCM key and is not included in the cached profile JSON.
- Implements the recovered `plusCoinsForVideo.php` form request (`id`, `adPriceType`, `adPrice`, `adNumber`, `key`) and parses the `coins|impressionCost` response.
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

The certificate presented by the observed mirror names `faucetwebservice.mobilecloudmining.ru`; that primary hostname did not appear as the HTTP Host in this capture. It is retained only as an unverified fallback. The reward-credit request is implemented from the reverse-engineered original APK protocol. It must only be invoked after the SDK's rewarded-earned callback; an ad close/dismiss callback is not a reward.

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

- Uses **AppLovin MAX Rewarded only** through the core `com.applovin:applovin-sdk` dependency.
- No mediation adapters for AdMob, Meta, Unity Ads, or any other third-party network are included.
- The app initializes MAX with the configured SDK Key and Rewarded Ad Unit ID, preloads the next rewarded ad, and retries failed loads with exponential backoff.
- AdsCoin credit is requested only from MAX's `onUserRewarded` callback. Closing or dismissing the ad does not trigger a credit.
- MAX revenue precision mapping: `exact` -> `Bid`; `estimated` and `publisher_defined` -> `Floor`. For `undefined` or empty precision, the implementation uses `Floor` with revenue `0` because MAX does not provide a valid price.
- Fill `SDK_KEY` and `REWARDED_AD_UNIT_ID` in `AppLovinConfig.kt` using an AppLovin MAX account you control. These values are not committed to this public repository.
- Until both values are configured, rewarded ads remain disabled.


## Build

Open in Android Studio with JDK 17 and Android SDK 35, or use the GitHub Actions workflow.

- Workflow: .github/workflows/android.yml
- Build: gradle :app:assembleDebug
- Artifact: AdsCoinClient-debug
