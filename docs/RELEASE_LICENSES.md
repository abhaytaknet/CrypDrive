# Licensing release builds

For each release, record the source commit, Gradle runtime dependency versions for Android and each desktop platform, and the Java vendor and build used to package the desktop runtime. Match this inventory against the actual APK, MSI and DEB. Include native libraries, plugins, the Java runtime and notices from upstream artifacts. If VLC is supplied separately, document it as a separately installed dependency. If it is included, check the license and source for every shipped VLC component.

Publish the complete corresponding source required by the terms of the software being distributed. This includes the exact CrypDrive source plus applicable build scripts and the source corresponding to bundled GPL or LGPL components. Keep any component-specific notices, source or installation-information requirements with the release. Preserve notices for permissive components as well. The same process applies when distributing copies outside GitHub Releases.

The [v1.0.2 tag](https://github.com/abhaytaknet/CrypDrive/tree/v1.0.2) provides the first-party source for that release. Full component-source and notice coverage for the published installers remains to be verified. See the [third-party inventory](../THIRD_PARTY_LICENSES.txt).
