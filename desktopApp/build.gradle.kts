import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)
    jvm {
        testRuns["test"].executionTask.configure {
            useJUnitPlatform()
        }
    }

    sourceSets {
        val jvmMain by getting {
            dependencies {
                implementation(project(":shared"))
                implementation(compose.desktop.currentOs)
                implementation(compose.material3)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.zxing.core)
                implementation(libs.vlcj)
            }
        }
        val jvmTest by getting {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.junit.jupiter)
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.pdrive.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb)
            packageName = "CrypDrive"
            packageVersion = "1.0.1"
            vendor = "CrypDrive"
            description = "CrypDrive — Encrypted Personal Cloud Drive (Unofficial Telegram API client)"
            modules("java.sql", "java.naming", "java.desktop", "jdk.unsupported", "jdk.httpserver")
            windows {
                iconFile.set(project.file("icons/crypdrive.ico"))
                menu = true
                menuGroup = "CrypDrive"
                shortcut = true
                perUserInstall = true
                dirChooser = true
                upgradeUuid = "8f4b0c9c-6b3e-4e92-a319-7d2a5c1b8e04"
            }
            linux {
                iconFile.set(project.file("src/jvmMain/resources/crypdrive_icon.png"))
                packageName = "crypdrive"
                debMaintainer = "abhaytaknet@users.noreply.github.com"
                menuGroup = "Utility"
                appCategory = "Utility"
                shortcut = true
            }
        }
    }
}
