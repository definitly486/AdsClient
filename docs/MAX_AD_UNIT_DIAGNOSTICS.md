# AppLovin MAX Rewarded diagnostics

The Video tab displays recent MAX SDK events, including SDK initialization,
successful ad loads, mediation network, format, and load errors with
`MaxError.code` and `MaxError.message`.

## Import and test Ad Unit IDs from a file

1. Create a plain UTF-8 text file (`.txt`) with one Rewarded Ad Unit ID per line.
2. Lines starting with `#`, blank lines, duplicate IDs, and text after an inline
   `#` comment are ignored.
3. In the app, open the **Видео** tab and tap **Выбрать TXT и проверить ID**.
4. Select the file. AdsClient initializes MAX once, then requests one ad load
   for each listed ID in sequence.
5. The result area reports **УСПЕХ** with the returned unit/network/format or
   **ОШИБКА** with MAX error code and message. The general diagnostics log also
   records each attempt.

This test only loads ads: it does not display the video, click the ad, or
simulate a reward. After the list finishes, the app restores the build-time
`APPLOVIN_REWARDED_AD_UNIT_ID` (if configured).

Use only Rewarded Ad Unit IDs created and enabled in your own AppLovin MAX
dashboard for this app/package `ru.definitly.adsclient`. Do not test IDs
copied from another publisher's APK or legacy CAS `reward_zoneID` values.

## Build-time configuration

The app's default ID can still be supplied through the Gradle property or
environment variable `APPLOVIN_REWARDED_AD_UNIT_ID`. The imported file is
selected locally at runtime and does not need to be committed to GitHub.
