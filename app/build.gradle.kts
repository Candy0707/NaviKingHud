plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 支援由 GitHub Actions 透過 -PversionName / -PversionCode 動態注入版本號
val appVersionName = (project.findProperty("versionName") as String?) ?: "1.2.0"
val appVersionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 4
// 自動讀取 GitHub Actions 的 GITHUB_REPOSITORY，讓 OTA 自動綁定對應的 Repository
val githubRepo = System.getenv("GITHUB_REPOSITORY")
    ?: (project.findProperty("githubRepo") as String?)
    ?: ""

android {
    namespace = "com.candypilot.navikinghudverifier"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.candypilot.navikinghudverifier"
        minSdk = 23
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName

        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
        buildConfigField("String", "OTA_ASSET_PREFIX", "\"NaviKingHudBridge\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("fixedRelease") {
            storeFile = rootProject.file("signing/dev-release.jks")
            storePassword = "candypilot2026"
            keyAlias = "candypilot_hud"
            keyPassword = "candypilot2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixedRelease")
        }
        debug {
            signingConfig = signingConfigs.getByName("fixedRelease")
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
    implementation("androidx.core:core-ktx:1.13.1")
}
