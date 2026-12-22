plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ключ и пароль лежат вне проекта, в %USERPROFILE%\.gradle\gradle.properties
val keystorePath = providers.gradleProperty("TWINK_KEYSTORE").orNull
if (keystorePath == null) logger.warn("TWINK_KEYSTORE не задан: release соберётся без подписи")
val keystorePassword = providers.gradleProperty("TWINK_PASSWORD").orNull
if (keystorePath != null && keystorePassword == null) throw GradleException("TWINK_KEYSTORE задан, а TWINK_PASSWORD нет: добавьте пароль в %USERPROFILE%\\.gradle\\gradle.properties")

android {
    namespace = "app.twinkmapper"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.twinkmapper"
        minSdk = 28 // ImageDecoder (сам учитывает EXIF-поворот фото)
        targetSdk = 34
        versionCode = 2
        versionName = "1.0.1"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("own") {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                keyAlias = "twinkmapper"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        // debug и release с одной подписью ставятся поверх друг друга без потери данных
        val own = signingConfigs.findByName("own")
        debug {
            if (own != null) signingConfig = own
        }
        release {
            // R8 убирает неиспользуемый код и ресурсы
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (own != null) signingConfig = own
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.core:core-ktx:1.13.1")

    // камера для быстрого скана
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // в unit-тестах org.json из android.jar - заглушка
}
