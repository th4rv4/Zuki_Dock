import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.th4rv4.zukidock"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.th4rv4.zukidock"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        @Suppress("DEPRECATION")
        resourceConfigurations += listOf("en")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
