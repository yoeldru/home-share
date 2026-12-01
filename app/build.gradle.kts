// נכתב: 2026-12-01 22:25 (שעון ישראל)
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ciVersion = (System.getenv("VERSION_CODE") ?: "1").toInt()

android {
    namespace = "il.yoeldru.homeshare"
    compileSdk = 34

    defaultConfig {
        applicationId = "il.yoeldru.homeshare"
        minSdk = 29
        targetSdk = 34
        versionCode = ciVersion
        versionName = "1.0.$ciVersion"
    }

    signingConfigs {
        create("release") {
            storeFile = file("release.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/versions/**", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA",
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    // SMB — חיבור לדיסק שבראוטר
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")
    implementation("org.slf4j:slf4j-nop:1.7.36")
}
