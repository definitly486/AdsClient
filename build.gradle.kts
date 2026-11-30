buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.cleveradssolutions:gradle-plugin:4.8.3")
    }
}

plugins {
    id("com.android.application") version "8.9.3" apply false
    id("org.jetbrains.kotlin.android") version "2.2.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.0" apply false
}
