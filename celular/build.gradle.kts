plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// App para el celular: indicaciones de Google Maps, recorrido y "dónde dejé el auto".
// Misma clave de CARTO que el launcher (secreto CARTO_KEY), para el mapa chico.
val cartoKey = (System.getenv("CARTO_KEY") ?: rootProject.file("carto.key").takeIf { it.exists() }?.readText() ?: "").trim()

// Ícono propio: si subís celular/icono.png (cuadrado, por ejemplo 512×512) se usa ese.
val customIcon = file("icono.png")
val iconRes = layout.buildDirectory.dir("icono").get().asFile
if (customIcon.exists()) {
    File(iconRes, "drawable-nodpi").mkdirs()
    customIcon.copyTo(File(iconRes, "drawable-nodpi/icono_propio.png"), overwrite = true)
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.jsolaresc.celular"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jsolaresc.celular"
        // 28: desde ahí Android acepta cambiar la clave de firma sin desinstalar (ver firma/).
        minSdk = 28
        targetSdk = 34
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
        buildConfigField("String", "CARTO_KEY", "\"$cartoKey\"")
        manifestPlaceholders["appIcon"] = if (customIcon.exists()) "@drawable/icono_propio" else "@drawable/ic_launcher"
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

    sourceSets["main"].res.srcDir(iconRes)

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
