plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.akimidy.dnsvpn"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.akimidy.dnsvpn"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "1.5.0"
        ndk { abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a")) }
    }
    // The tunnel engines are executables shipped as lib*.so in jniLibs for each supported ABI.
    // Android only leaves them on disk (and executable) when libraries are not kept compressed.
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
