plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.nfctester"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.nfctester"
        minSdk = 26
        targetSdk = 35
        // CI sets VERSION_CODE to the run number so each build installs as an update.
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1.0.${System.getenv("VERSION_CODE") ?: "0"}"
    }

    signingConfigs {
        // Fixed test key committed to the repo so every build (CI or local) has the
        // same signature and installs over the previous one. Not for Play Store use.
        create("test") {
            storeFile = file("test-signing.jks")
            storePassword = "nfctester"
            keyAlias = "nfctester"
            keyPassword = "nfctester"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("test")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("test")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
