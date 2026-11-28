plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Fixed signing key: when the CI secrets are present, the workflow decodes
// the permanent Pranto TV keystore and passes its location/passwords via
// these environment variables. Without them (plain local build), the build
// falls back to the default debug signing so it never hard-fails.
val ksPath = System.getenv("KEYSTORE_PATH")
val ksStorePw = System.getenv("KEYSTORE_PASSWORD")
val ksAlias = System.getenv("KEY_ALIAS")
val ksKeyPw = System.getenv("KEY_PASSWORD")
val hasFixedKey = !ksPath.isNullOrBlank() && !ksStorePw.isNullOrBlank() &&
    !ksAlias.isNullOrBlank() && !ksKeyPw.isNullOrBlank()

android {
    namespace = "com.ahad.prantotvanime"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ahad.prantotvanime"
        minSdk = 21
        targetSdk = 34
        versionCode = 6
        versionName = "1.3.1"
    }

    signingConfigs {
        if (hasFixedKey) {
            create("fixed") {
                storeFile = file(ksPath!!)
                storePassword = ksStorePw
                keyAlias = ksAlias
                keyPassword = ksKeyPw
            }
        }
    }

    buildTypes {
        debug {
            if (hasFixedKey) signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            if (hasFixedKey) signingConfig = signingConfigs.getByName("fixed")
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

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
}
