import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.cleveradssolutions.gradle-plugin")
}

cas {
    casId = "com.CDMApps.Faucet"
    useAdvertisingId = true
    adapters {
        applovin = true
        chartboost = true
        startIO = true
        ironSource = true
        casExchange = true
        liftoffMonetize = true
        kidoz = true
        prado = true
    }
}

android {
    namespace = "ru.definitly.adsclient"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.definitly.adsclient"
        minSdk = 24
        targetSdk = 35
        versionCode = providers.gradleProperty("VERSION_CODE").orElse("1").get().toInt()
        versionName = providers.gradleProperty("VERSION_NAME").orElse("0.1.0").get()
        val gitSha = providers.environmentVariable("GITHUB_SHA").orElse("local").get()
        buildConfigField("String", "GIT_SHA", "\"${gitSha.take(12)}\"")
    }

    signingConfigs {
        create("release") {
            val keystorePath = providers.environmentVariable("RELEASE_STORE_FILE").orNull
            storeFile = keystorePath?.let { file(it) } ?: file("$buildDir/empty-release.jks")
            storePassword = providers.environmentVariable("RELEASE_STORE_PASSWORD").orNull ?: ""
            keyAlias = providers.environmentVariable("RELEASE_KEY_ALIAS").orNull?.trim() ?: ""
            keyPassword = providers.environmentVariable("RELEASE_KEY_PASSWORD").orNull ?: ""
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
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
    // CAS 4.9.0-beta3 fixes repeated buildManager() calls that could omit the success callback.
    implementation("com.cleveradssolutions:cas-sdk:4.9.0-beta3")
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-games-v2:22.1.0")
    // Shizuku 12.2.0 exposes the public newProcess API used for Freeform task control.
    implementation("dev.rikka.shizuku:api:12.2.0")
    implementation("dev.rikka.shizuku:provider:12.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

val baseApkPath = providers.gradleProperty("BASE_APK_PATH")
    .orElse(providers.environmentVariable("BASE_APK_PATH"))
val generatedCasResources = layout.buildDirectory.dir("generated/casBase/res")

val extractCasSettingsFromBaseApk = tasks.register("extractCasSettingsFromBaseApk") {
    inputs.property("baseApkPath", baseApkPath.orElse(""))
    outputs.dir(generatedCasResources)
    doLast {
        val outputDir = generatedCasResources.get().asFile
        outputDir.deleteRecursively()
        outputDir.mkdirs()

        val path = baseApkPath.orNull
        if (path.isNullOrBlank()) {
            throw GradleException(
                "Original base.apk is required. Set BASE_APK_PATH or place base.apk in the repository root."
            )
        }

        val sourceApk = rootProject.file(path)
        if (!sourceApk.isFile) {
            throw GradleException("BASE_APK_PATH does not point to a file: $sourceApk")
        }

        ZipFile(sourceApk).use { zip ->
            val entry = zip.getEntry("res/raw/cas_settings18t.json")
                ?: throw GradleException("base.apk does not contain res/raw/cas_settings18t.json")
            val settingsJson = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }

            // Fail early if the wrong APK was supplied or its CAS mediation config is incomplete.
            val requiredIds = listOf("applovin_app_id", "admob_app_id")
            val missingIds = requiredIds.filter { key ->
                !Regex("\"$key\"\\s*:\\s*\"[^\"]+\"").containsMatchIn(settingsJson)
            }
            if (missingIds.isNotEmpty()) {
                throw GradleException(
                    "CAS config in base.apk is missing required non-empty IDs: ${missingIds.joinToString()}"
                )
            }

            val rewardZoneCount = Regex("reward_zoneID").findAll(settingsJson).count()
            if (rewardZoneCount != 24) {
                throw GradleException(
                    "Expected 24 legacy AppLovin CAS Reward Zone IDs in base.apk, found $rewardZoneCount"
                )
            }

            val target = generatedCasResources.get().file("raw/cas_settings18t.json").asFile
            target.parentFile.mkdirs()
            target.writeText(settingsJson, Charsets.UTF_8)
        }
        logger.lifecycle(
            "Embedded original CAS config from ${sourceApk.name}: AppLovin + AdMob IDs and 24 Reward Zone IDs validated (values not logged)."
        )
    }
}

android.sourceSets.getByName("main").res.srcDir(generatedCasResources)
tasks.named("preBuild").configure {
    dependsOn(extractCasSettingsFromBaseApk)
}
