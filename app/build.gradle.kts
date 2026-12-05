plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.andygev35.neo2kosync"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.andygev35.neo2kosync"
        minSdk = 26
        // Sideloaded app: target 30 keeps background/foreground-service rules simple.
        targetSdk = 30
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
