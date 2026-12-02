import java.util.Properties

plugins {
    id("com.android.application")
}

layout.buildDirectory = layout.projectDirectory.dir("build.nosync") // iCloud Drive skips .nosync names.

android {
    namespace = "nl.stouthart.audiolyse"
    compileSdk = 37

    defaultConfig {
        applicationId = "nl.stouthart.audiolyse"
        minSdk = 34 // Android 14; tested on 16 (RedMagic Astra) and 17 (S25 Edge).
        targetSdk = 37
        versionCode = 4
        versionName = "1.3"
    }

    // The release key: its keystore and passwords in keystore.properties beside the project, kept out of git. Without
    // that file, as on another machine, the debug key signs, as before.
    val keystore = rootProject.file("keystore.properties")
    signingConfigs {
        if (keystore.exists()) {
            val k = Properties().apply { keystore.inputStream().use { load(it) } }
            create("release") {
                storeFile = file(k.getProperty("storeFile"))
                storePassword = k.getProperty("storePassword")
                keyAlias = k.getProperty("keyAlias")
                keyPassword = k.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (keystore.exists()) "release" else "debug")
        }
    }

    buildFeatures {
        buildConfig = true // VERSION_NAME for the copyright line, as a compile-time constant.
    }

    // Kotlin's metadata for reflection, which the app doesn't use: about 11 KB of the APK.
    packaging {
        resources {
            excludes += "**/*.kotlin_builtins"
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2") // The parser tests only: nothing of it reaches the APK.
}
