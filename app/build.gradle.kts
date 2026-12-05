plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.omar.microscopeviewer"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.omar.microscopeviewer"
        // minSdk 26 is an assumption per design doc Section 5/11 item 3 —
        // tighten/loosen once the target bench device is confirmed.
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0-phase1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }
    // No composeOptions.kotlinCompilerExtensionVersion block: Kotlin 2.0+
    // (see root build.gradle.kts) uses the org.jetbrains.kotlin.plugin.compose
    // plugin applied above instead — that old property is a no-op under it.

    // The license and third-party notices travel inside the APK.
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("licenseAssets"))
}

val copyLicenseAssets = tasks.register<Copy>("copyLicenseAssets") {
    from(rootProject.file("LICENSE"), rootProject.file("THIRD_PARTY_NOTICES.txt"))
    into(layout.buildDirectory.dir("licenseAssets"))
}
tasks.named("preBuild") { dependsOn(copyLicenseAssets) }

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // UVC/USB layer — see camera/MicroscopeSource.kt. Version string
    // confirmed directly on jitpack.io/#ernestp/AndroidUSBCamera (Subproject:
    // libausbc): note NO "v" prefix here even though the GitHub release tag
    // is "v3.6.0" — JitPack's published Maven coordinate drops it.
    implementation("com.github.ernestp.AndroidUSBCamera:libausbc:3.6.0") {
        exclude(group = "com.github.ernestp.AndroidUSBCamera", module = "libuvc")
    }
    // libuvc comes from a local clone of tag 3.6.0 so its native code can be
    // patched. It lives outside this folder because ndk-build can't handle the
    // spaces in this path. Rebuild it there with `:libuvc:assembleRelease`.
    implementation(files("../../AndroidUSBCamera/libuvc/build/outputs/aar/libuvc-release.aar"))
    implementation("com.elvishew:xlog:1.11.1")
    implementation("androidx.appcompat:appcompat:1.7.1")

    // Official Fragment-in-Compose interop (AndroidFragment composable) —
    // used in ui/MainActivity.kt to embed UvcPreviewFragment. Deliberately
    // 1.8.9, not the newer 1.9.0: 1.9.0's transitive deps require AGP 9.1.0+
    // and compileSdk 37, neither available for this Android Studio install
    // at time of writing. 1.8.9 still has AndroidFragment (present since
    // 1.7.0) and only needed compileSdk 36, which AGP 8.13.2 does support.
    implementation("androidx.fragment:fragment-compose:1.8.9")
}

// Confirmed via a direct command-line `gradlew assembleDebug` (not just an
// IDE sync) on 2026-09-04: AGP 8.13.2 + Kotlin/compose-compiler 2.2.10 +
// compileSdk 36 + fragment-compose 1.8.9 resolve and compile cleanly
// together. If you bump any of these later (e.g. to fragment-compose 1.9.0
// once a newer Android Studio/AGP 9.x is installed), re-verify the whole
// graph — this combination was reached by trial and error against real AAR
// metadata errors, not by design.
