pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "USSDPay"
include(":app")
include(":ussd-library-kotlin")
project(":ussd-library-kotlin").projectDir = file("VoIpUSSD/ussd-library-kotlin")
