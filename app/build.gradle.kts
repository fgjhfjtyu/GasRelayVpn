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
        versionCode = 2
        versionName = "1.2"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources { excludes += setOf("META-INF/versions/**", "META-INF/*.MF", "META-INF/AL2.0", "META-INF/LGPL2.1") }
        jniLibs { useLegacyPackaging = true }
    }
}
dependencies {
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    // sing-box core (libbox), built from third_party/sing-box by the GitHub Actions workflow.
    implementation(files("libs/libbox.aar"))
}
