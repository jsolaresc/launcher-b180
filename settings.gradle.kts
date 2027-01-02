pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "launcher-b180"
include(":app")
include(":osmand-api")
include(":ohu")
include(":celular")
include(":prueba-cartel")
include(":prueba-maps")
