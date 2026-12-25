import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The BLE (provisioning) PoP is a product constant from the Vendict app. It is
// injected at build time from the git-ignored capture file and never committed.
val blePop: String = (project.findProperty("pulsaBlePop") as String?)
    ?: File(rootDir, "../captures/ble-pop.txt").takeIf { it.isFile }?.readText()?.trim()
    ?: ""

// Sync server (Cloudflare Worker): URL and bearer token from git-ignored files, like the PoP.
fun capture(name: String): String = File(rootDir, "../captures/$name").takeIf { it.isFile }?.readText()?.trim() ?: ""
val syncUrl: String = (project.findProperty("pulsaSyncUrl") as String?) ?: capture("sync-url.txt")
val syncToken: String = (project.findProperty("pulsaSyncToken") as String?) ?: capture("sync-token.txt")

android {
    namespace = "io.github.onemorething3d.pulsa"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.onemorething3d.pulsa"
        minSdk = 33 // Android 13+: new GATT read/write APIs
        targetSdk = 36
        versionCode = 70
        versionName = "2.67"
        buildConfigField("String", "BLE_POP", "\"$blePop\"")
        buildConfigField("String", "SYNC_URL", "\"$syncUrl\"")
        buildConfigField("String", "SYNC_TOKEN", "\"$syncToken\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug") // personal sideload build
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
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("roborazzi.test.record", "true") }
    }
}


dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.03.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    // Screen checks without a device (Robolectric + Compose, native graphics → PNG in build/shots)
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(bom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
