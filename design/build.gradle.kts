plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}
kotlin { jvmToolchain(21) }
android {
    namespace = "org.pyfold.yolostream.design"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
    buildFeatures { compose = true }
}
dependencies {
    api("androidx.graphics:graphics-shapes:1.1.0")
    api(platform(libs.compose.bom))
    api(libs.compose.foundation)
    api(libs.compose.material3)
    implementation(libs.core)
    testImplementation(libs.junit)
}
