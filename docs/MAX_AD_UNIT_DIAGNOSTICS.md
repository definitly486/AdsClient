# AppLovin MAX Rewarded diagnostics

The Video tab now displays the most recent MAX SDK events:

- SDK initialization and the configured Ad Unit ID
- successful ad load, network and format
- load failure with `MaxError.code`, `MaxError.message`, and retry number
- display failure, display and close events

## Where to put Ad Unit IDs

Use `config/rewarded_ad_units.example.txt` as a local template. Copy it to
`config/rewarded_ad_units.txt` locally (do not commit private configuration),
then record **only Rewarded Ad Unit IDs created in your own AppLovin MAX
dashboard for the AdsClient app/package `ru.definitly.adsclient`**.

The current app build accepts one ID through:

- Gradle property: `APPLOVIN_REWARDED_AD_UNIT_ID`
- Environment variable / GitHub Actions secret: `APPLOVIN_REWARDED_AD_UNIT_ID`

Test authorized IDs one at a time by changing that value, rebuilding, and
checking the Video tab diagnostics. The example text file is a tracking list;
the app does not automatically cycle through IDs.

## Important distinction

The `reward_zoneID` values extracted from the original `base.apk` are legacy
publisher/CAS configuration identifiers. They are not verified MAX Ad Unit
IDs for AdsClient. Do not bulk-probe identifiers copied from another
publisher's APK. MAX Ad Unit IDs must be created and enabled in the MAX
dashboard for the publisher's own app. A failure such as
`invalid_or_disabled_ad_unit_id` means the configured ID is not usable for
this app/account; inspect the exact code and message in the diagnostics.
