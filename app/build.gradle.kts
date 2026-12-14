plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.hosein.gasvpn"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.hosein.gasvpn"
        minSdk = 29
        targetSdk = 33
        versionCode = 3
        versionName = "1.3"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources { excludes += setOf("META-INF/versions/**", "META-INF/*.MF", "META-INF/AL2.0", "META-INF/LGPL2.1") }
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libxray.so")
        }
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.google.zxing:core:3.5.3")
}
