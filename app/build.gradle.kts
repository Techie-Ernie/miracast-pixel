plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "org.miracastbridge"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "org.miracastbridge"
        // Android 13, the first version where Wi-Fi Direct does not need the location permission.
        minSdk = 33
        // 37 would require the ACCESS_LOCAL_NETWORK runtime permission for the LAN route.
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        aidl = true
        viewBinding = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = true
        // Newer versions of dependencies appear all the time and should not break a build.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
}
