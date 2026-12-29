// Solo para la prueba en el emulador: imita la notificación de navegación de Google Maps. No se publica.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.google.android.apps.maps"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.google.android.apps.maps"
        minSdk = 26
        targetSdk = 27
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}
