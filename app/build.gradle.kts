import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ke.co.maainvest.airtimesmsagent"
    compileSdk = 36

    defaultConfig {
        applicationId = "ke.co.maainvest.airtimesmsagent"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "1.1.5"
    }

    // Signing material is supplied only to the protected main-branch release job.
    // Never put keystore bytes, passwords, aliases, or tokens in this repository.
    signingConfigs {

        // CI can supply one long-lived, QA-only signing key so app updates keep
        // the same certificate and Android does not treat every build as a new sideload.
        create("debugPersistent") {
            val debugKeystorePath = System.getenv("MAA_AIRTIME_DEBUG_KEYSTORE_FILE")
            val debugKeystorePassword = System.getenv("MAA_AIRTIME_DEBUG_KEYSTORE_PASSWORD")
            val debugKeyAlias = System.getenv("MAA_AIRTIME_DEBUG_KEY_ALIAS")
            val debugKeyPassword = System.getenv("MAA_AIRTIME_DEBUG_KEY_PASSWORD")

            if (!debugKeystorePath.isNullOrBlank() &&
                File(debugKeystorePath).isFile &&
                !debugKeystorePassword.isNullOrBlank() &&
                !debugKeyAlias.isNullOrBlank() &&
                !debugKeyPassword.isNullOrBlank()
            ) {
                storeFile = File(debugKeystorePath)
                storePassword = debugKeystorePassword
                keyAlias = debugKeyAlias
                keyPassword = debugKeyPassword
            }
        }

        create("release") {
            val keystorePath = System.getenv("KEYSTORE_FILE")
            val keystorePasswordValue = System.getenv("KEYSTORE_PASSWORD")
            val keyAliasValue = System.getenv("KEY_ALIAS")
            val keyPasswordValue = System.getenv("KEY_PASSWORD")

            if (!keystorePath.isNullOrBlank() &&
                File(keystorePath).isFile &&
                !keystorePasswordValue.isNullOrBlank() &&
                !keyAliasValue.isNullOrBlank() &&
                !keyPasswordValue.isNullOrBlank()
            ) {
                storeFile = File(keystorePath)
                storePassword = keystorePasswordValue
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")

            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"

            val persistentDebugSigning = signingConfigs.getByName("debugPersistent")
            if (persistentDebugSigning.storeFile != null) {
                signingConfig = persistentDebugSigning
            }
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
