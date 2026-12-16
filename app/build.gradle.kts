plugins {
    id("com.android.application")
}

android {
    namespace = "sk.adskipper"
    compileSdk = 35

    defaultConfig {
        applicationId = "sk.adskipper.v13" // na tablete vedľa 1.0 a 1.1
        minSdk = 24
        targetSdk = 35
        versionCode = 11
        versionName = "1.3.7"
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
