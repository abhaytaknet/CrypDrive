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

rootProject.name = "CrypDrive"

fun hasAndroidSdk(): Boolean {
    val envHome = System.getenv("ANDROID_HOME")
    if (!envHome.isNullOrBlank() && file(envHome).isDirectory) return true
    val envRoot = System.getenv("ANDROID_SDK_ROOT")
    if (!envRoot.isNullOrBlank() && file(envRoot).isDirectory) return true
    val localPropsFile = file("local.properties")
    if (localPropsFile.exists()) {
        val props = Properties()
        localPropsFile.inputStream().use { props.load(it) }
        val sdkDir = props.getProperty("sdk.dir")
        if (!sdkDir.isNullOrBlank() && file(sdkDir).isDirectory) return true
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
    println("[CrypDrive] Android SDK not detected (set ANDROID_HOME or sdk.dir in local.properties). Building JVM/Windows targets only; androidApp sources are ready.")
}
