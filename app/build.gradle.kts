plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appLovinSdkKey = providers.gradleProperty("APPLOVIN_SDK_KEY")
    .orElse(providers.environmentVariable("APPLOVIN_SDK_KEY"))
    .getOrElse("")
val appLovinRewardedAdUnitId = providers.gradleProperty("APPLOVIN_REWARDED_AD_UNIT_ID")
    .orElse(providers.environmentVariable("APPLOVIN_REWARDED_AD_UNIT_ID"))
    .getOrElse("")

android {
    namespace = "ru.definitly.adsclient"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.definitly.adsclient"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "APPLOVIN_SDK_KEY", "\"$appLovinSdkKey\"")
        buildConfigField("String", "APPLOVIN_REWARDED_AD_UNIT_ID", "\"$appLovinRewardedAdUnitId\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.applovin:applovin-sdk:13.6.4")
    implementation("com.google.android.gms:play-services-games-v2:22.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
