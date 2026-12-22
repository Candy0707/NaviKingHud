plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.candypilot.navikinghudverifier"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.candypilot.navikinghudverifier"
        // 相容 7862 車機常見 Android 10~13 (API 29~33) 及更早版本
        minSdk = 23
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    // 僅使用純 Android SDK 與 Kotlin 標準函式庫，零額外依賴，確保 GitHub Actions 打包快速穩定
}
