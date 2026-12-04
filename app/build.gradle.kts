plugins {
    id("com.android.application")
}

android {
    namespace = "sk.adskipper"
    compileSdk = 35

    defaultConfig {
        // Iný balíček než verzia 1.0 (sk.adskipper) – obe môžu byť nainštalované naraz a dá sa k nej vrátiť.
        applicationId = "sk.adskipper.next"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Osobná appka na sideload – podpisujeme debug kľúčom, aby sa dala hneď nainštalovať.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
