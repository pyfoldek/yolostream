plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}
kotlin { jvmToolchain(21) }
android {
    namespace = "org.pyfold.yolostream"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "org.pyfold.yolostream"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "1.6.0"
        ndk { abiFilters += (System.getenv("YOLO_ABIS") ?: "arm64-v8a").split(" ") }
    }
    val keystore = System.getenv("YOLOSTREAM_KEYSTORE")
    if (!keystore.isNullOrEmpty()) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("YOLOSTREAM_KEYSTORE_PASSWORD")
                keyAlias = "yolostream"
                keyPassword = System.getenv("YOLOSTREAM_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging.resources.excludes += setOf("META-INF/**.version", "google/protobuf/**", "META-INF/versions/**")
    testOptions.unitTests {
        isIncludeAndroidResources = true
        // the screens are drawn by several classes at once
        all { it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3) }
    }
}
dependencies {
    implementation(project(":design"))
    implementation(project(":engine"))
    implementation(libs.activity)
    implementation(libs.core)
    implementation(libs.lifecycle)
    implementation(libs.coroutines)
    implementation(libs.serialization)
    implementation(libs.biometric)
    // the one biometric brings breaks asking for permissions
    implementation("androidx.fragment:fragment:1.8.9")
    implementation(libs.okhttp)
    implementation(libs.okhttp.doh)
    implementation(libs.coil)
    implementation(libs.coil.okhttp)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.session)
    implementation(libs.media3.ffmpeg)
    implementation(libs.torrent)
    implementation(libs.torrent.arm64)
    implementation(libs.torrent.x64)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.test)
    debugImplementation(libs.compose.test.manifest)
}
