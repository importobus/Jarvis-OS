plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val sourceVersionCode = System.getenv("JARVIS_VERSION_CODE")?.toIntOrNull() ?: (ciRunNumber + 900)
val sourceCommit = System.getenv("GITHUB_SHA")?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: "local"
val keystoreFilePath = System.getenv("JARVIS_KEYSTORE_PATH")
val keystorePass = System.getenv("KEYSTORE_PASS")
val keyAliasEnv = System.getenv("KEY_ALIAS")
val keyPassEnv = System.getenv("KEY_PASS")
val hasReleaseSigning = !keystoreFilePath.isNullOrBlank() &&
    !keystorePass.isNullOrBlank() &&
    !keyAliasEnv.isNullOrBlank() &&
    !keyPassEnv.isNullOrBlank()

android {
    namespace = "com.jarvis.os"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.jarvis.os"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 26
        targetSdk = 34
        versionCode = sourceVersionCode
        versionName = "2.9.0.$ciRunNumber"
        buildConfigField("String", "SOURCE_COMMIT", "\"$sourceCommit\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(requireNotNull(keystoreFilePath))
                storePassword = keystorePass
                keyAlias = keyAliasEnv
                keyPassword = keyPassEnv
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Jetpack Compose (ready for OpenUI Compose 1.3.1 integration)
    implementation(platform("androidx.compose:compose-bom:2026.03.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.activity:activity-compose:1.11.0")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
