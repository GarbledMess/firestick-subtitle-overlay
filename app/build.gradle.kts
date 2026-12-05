plugins {
    id("com.android.application")
}

// Release signing comes from environment variables so the key never lives in the repo.
// GitHub Actions fills these from repository secrets (see .github/workflows/build.yml).
val releaseKeystore: String? = System.getenv("SIGNING_KEYSTORE_PATH")

android {
    namespace = "uk.garbledmess.subtitleoverlay"
    compileSdk = 36

    defaultConfig {
        applicationId = "uk.garbledmess.subtitleoverlay"
        // Fire OS 6 = API 25, Fire OS 7 = API 28, Fire OS 8 = API 30.
        // 25 keeps older Sticks working; raise it once the test Stick's API level is confirmed.
        minSdk = 25
        targetSdk = 36

        // Bump BOTH on every change that gets merged. The release workflow publishes
        // a GitHub Release named v<versionName> whenever that tag doesn't exist yet.
        versionCode = 2
        versionName = "0.2.0"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storeType = "pkcs12"
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: System.getenv("SIGNING_STORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        // Sideloaded TV app: Play Store targeting rules don't apply.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
    }
}

dependencies {
    // The app itself uses only platform APIs, keeping the APK tiny.
    testImplementation("junit:junit:4.13.2")
}
