plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "id.autopreneur.usagemonitor"
    compileSdk = 34
    defaultConfig {
        applicationId = "id.autopreneur.usagemonitor"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.3.1"
    }
    signingConfigs {
        // Fixed key from CI secrets, so each new APK installs over the last one.
        create("fixed") {
            storeFile = file(System.getenv("ANDROID_KEYSTORE_FILE") ?: "missing.p12")
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = "upload"
            keyPassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            storeType = "pkcs12"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
