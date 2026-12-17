plugins {
    id("com.android.application")
}

android {
    namespace = "sk.adskipper"
    compileSdk = 35

    defaultConfig {
        applicationId = "sk.adskipper"
        minSdk = 24
        targetSdk = 35
        versionCode = 14
        versionName = "1.4"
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
