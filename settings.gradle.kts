pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://cboost.jfrog.io/artifactory/chartboost-ads/") }
    }
}
rootProject.name = "AdsCoinClient"
include(":app")
