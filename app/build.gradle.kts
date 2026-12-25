import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val keys = Properties().apply { rootProject.file("keys/key.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "app.payloadhub"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.payloadhub"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "1.0.2"
        buildConfigField("String", "UPDATES", "\"" + (findProperty("updates") ?: "https://api.github.com/repos/HeitorSpectre/Payload-Hub/releases/latest") + "\"")
    }
    androidResources { localeFilters += listOf("en", "pt", "fr", "es") }
    signingConfigs {
        if (keys.isNotEmpty()) create("release") {
            storeFile = rootProject.file("keys/payloadhub.jks")
            storePassword = keys.getProperty("password")
            keyAlias = "payloadhub"
            keyPassword = keys.getProperty("password")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.media3:media3-exoplayer:1.9.5")
    implementation("androidx.media3:media3-ui:1.9.5")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
}
