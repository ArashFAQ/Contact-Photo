plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (project.findProperty("vc") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "app.contactphotos"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.contactphotos"
        minSdk = 24
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // One fixed key for every build, so a new APK installs over the old one.
    signingConfigs {
        create("shared") {
            storeFile = file("shared.keystore")
            storeType = "pkcs12"
            storePassword = "contactphotos"
            keyAlias = "key"
            keyPassword = "contactphotos"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("shared") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.github.fazilus:tdlib-android:1.8.61")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.core:core:1.13.1")
    implementation(files("libs/wabridge.aar"))
}
