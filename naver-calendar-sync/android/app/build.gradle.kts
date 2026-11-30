plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.engguinness.naversync"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.engguinness.naversync"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // 업데이트 설치가 되도록 항상 같은 서명 키 사용 (개인용 앱)
    signingConfigs {
        create("fixed") {
            storeFile = file("signing.keystore")
            storePassword = "naversync"
            keyAlias = "naversync"
            keyPassword = "naversync"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.work:work-runtime:2.9.1")
}
