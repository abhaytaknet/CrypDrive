import java.util.Properties

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://mvn.mchv.eu/repository/mchv/")
    }
}

rootProject.name = "PersonalCloudDrive"

fun hasAndroidSdk(): Boolean {
    if (!System.getenv("ANDROID_HOME").isNullOrBlank()) return true
    if (!System.getenv("ANDROID_SDK_ROOT").isNullOrBlank()) return true
    val localPropsFile = file("local.properties")
    if (localPropsFile.exists()) {
        val props = Properties()
        localPropsFile.inputStream().use { props.load(it) }
        if (!props.getProperty("sdk.dir").isNullOrBlank()) return true
    }
    return false
}

val androidSdkAvailable = hasAndroidSdk()
gradle.extra["androidSdkAvailable"] = androidSdkAvailable

include(":shared")
include(":desktopApp")
if (androidSdkAvailable) {
    include(":androidApp")
} else {
    println("[PersonalCloudDrive] Android SDK not detected (set ANDROID_HOME or sdk.dir in local.properties). Building JVM/Windows targets only; androidApp sources are ready.")
}
