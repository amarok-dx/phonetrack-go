plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "app.phonetrackgo"
    compileSdk = 35
    defaultConfig { applicationId = "app.phonetrackgo"; minSdk = 26; targetSdk = 34; versionCode = 14; versionName = "0.14-test" }
    // faster "release" build signed with the debug key so it installs over test builds; -Pabi=... selects the ABI
    buildTypes { getByName("release") { signingConfig = signingConfigs.getByName("debug")
        ndk { abiFilters += (project.findProperty("abi") as String? ?: "arm64-v8a") } } }
    lint { checkReleaseBuilds = false }
    compileOptions { isCoreLibraryDesugaringEnabled = true; sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.maplibre.gl:android-sdk:11.5.2")
    implementation("com.github.nextcloud:Android-SingleSignOn:1.3.4")
    implementation("com.google.android.material:material:1.11.0")
    implementation("org.unifiedpush.android:connector:2.5.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
