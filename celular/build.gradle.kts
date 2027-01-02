plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// App para el celular: indicaciones de Google Maps, recorrido y "dónde dejé el auto".
// Misma clave de CARTO que el launcher (secreto CARTO_KEY), para el mapa chico.
val cartoKey = (System.getenv("CARTO_KEY") ?: rootProject.file("carto.key").takeIf { it.exists() }?.readText() ?: "").trim()

apply(from = "../version.gradle.kts")
val buildNumber: Int by extra
val buildName: String by extra

android {
    namespace = "com.jsolaresc.celular"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jsolaresc.celular"
        // 28: desde ahí Android acepta cambiar la clave de firma sin desinstalar (ver firma/).
        minSdk = 28
        targetSdk = 34
        versionCode = buildNumber
        versionName = buildName
        buildConfigField("String", "CARTO_KEY", "\"$cartoKey\"")
    }

    signingConfigs {
        create("shared") {
            storeFile = file("../keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
