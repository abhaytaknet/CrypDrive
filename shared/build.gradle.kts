val androidSdkAvailable = gradle.extra["androidSdkAvailable"] as Boolean

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

if (androidSdkAvailable) {
    apply(plugin = "com.android.library")
}

kotlin {
    jvmToolchain(21)

    jvm {
        testRuns["test"].executionTask.configure {
            useJUnitPlatform()
        }
    }

    if (androidSdkAvailable) {
        androidTarget()
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.sqldelight.runtime)
                implementation(libs.sqldelight.coroutines)
            }
        }

        val commonTest by getting {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
            }
        }

        // Shared JVM + Android source set so cryptography & core logic are written once
        val jvmAndAndroidMain by creating {
            dependsOn(commonMain)
            dependencies {
                implementation(libs.bouncycastle.prov)
            }
        }

        val jvmMain by getting {
            dependsOn(jvmAndAndroidMain)
            dependencies {
                implementation(libs.sqldelight.sqlite.driver.get().toString()) {
                    exclude(group = "org.xerial", module = "sqlite-jdbc")
                }
                implementation(libs.sqlite.jdbc.crypt)
                implementation(project.dependencies.platform(libs.tdlight.bom))
                implementation(libs.tdlight.java)
                val osName = System.getProperty("os.name").orEmpty().lowercase()
                val osArch = System.getProperty("os.arch").orEmpty().lowercase()
                val tdlightNativeClassifier = when {
                    osName.contains("win") -> "windows_amd64"
                    osName.contains("linux") && (osArch.contains("aarch64") || osArch.contains("arm64")) -> "linux_arm64_gnu_ssl3"
                    osName.contains("linux") -> "linux_amd64_gnu_ssl3"
                    osName.contains("mac") && (osArch.contains("aarch64") || osArch.contains("arm64")) -> "macos_arm64"
                    osName.contains("mac") -> "macos_amd64"
                    else -> "windows_amd64"
                }
                implementation("it.tdlight:tdlight-natives") {
                    artifact {
                        classifier = tdlightNativeClassifier
                    }
                }
            }
        }

        val jvmTest by getting {
            dependencies {
                implementation(libs.junit.jupiter)
            }
        }

        if (androidSdkAvailable) {
            val androidMain by getting {
                dependsOn(jvmAndAndroidMain)
                dependencies {
                    implementation(libs.kotlinx.coroutines.android)
                    implementation(libs.sqldelight.android.driver)
                    implementation(libs.sqlcipher.android)
                    implementation(libs.androidx.sqlite)
                    implementation(libs.tdlib.android.core)
                }
            }
        }
    }
}

if (androidSdkAvailable) {
    extensions.configure<com.android.build.gradle.LibraryExtension>("android") {
        namespace = "com.pdrive.shared"
        compileSdk = 35
        defaultConfig {
            minSdk = 26
        }
        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_21
            targetCompatibility = JavaVersion.VERSION_21
        }
    }
}

sqldelight {
    databases {
        create("DriveDatabase") {
            packageName.set("com.pdrive.shared.index.db")
        }
    }
}
