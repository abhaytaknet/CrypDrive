# Windows MSI Installer Build Guide

Personal Cloud Drive uses Compose Multiplatform's `jpackage` integration (`desktopApp/build.gradle.kts`) to build a self-contained Windows `.msi` installer with bundled JVM runtime, Start Menu entry, and Desktop shortcut.

## Prerequisites
1. **JDK 21** (e.g., Microsoft OpenJDK 21) with `jpackage` on `JAVA_HOME`.
2. **WiX Toolset v3.11+** — normally not required manually: the Compose Gradle plugin downloads WiX 3.11 (`downloadWix` task) on first run. If your network blocks the download, install WiX Toolset 3.x yourself and put `candle.exe` / `light.exe` on `PATH`.
3. **Gradle wrapper 8.13** (already pinned in `gradle/wrapper/gradle-wrapper.properties`).

## Build the MSI
```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-21.0.13.102-hotspot"
.\gradlew.bat :desktopApp:packageMsi --no-daemon
```

The generated installer will be located at:
`desktopApp/build/compose/binaries/main/msi/PersonalCloudDrive-1.0.0.msi`

## Run Directly During Development
```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-21.0.13.102-hotspot"
.\gradlew.bat :desktopApp:run --no-daemon
```
