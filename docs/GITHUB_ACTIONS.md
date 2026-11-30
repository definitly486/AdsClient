# GitHub Actions

The workflow at `.github/workflows/android.yml` builds the debug APK on every
branch push, on pull requests targeting `main`, `master`, or `develop`,
and when started manually from the Actions tab.

## Optional AppLovin configuration

Add these repository Actions secrets if you want the CI-built APK to contain
your AppLovin MAX configuration:

- `APPLOVIN_SDK_KEY`
- `APPLOVIN_REWARDED_AD_UNIT_ID`

Configure them in **Settings → Secrets and variables → Actions → New repository secret**.

The workflow intentionally does not contain real credentials. If the secrets
are absent (for example, on pull requests from forks), the build still runs
with empty AppLovin values so compilation can be checked safely.

## Downloading the APK

Open **Actions → Android CI**, select a successful run, and download the
`AdsClient-debug-<commit-sha>` artifact.
