plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.scanner.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.scanner.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        viewBinding = true
    }

    // فایل‌های traineddata نباید فشرده شوند
    androidResources {
        noCompress += "traineddata"
    }
}

// فایل زبان فارسی را از ریشهٔ پروژه داخل assets کپی می‌کند
val copyTrainedData by tasks.registering(Copy::class) {
    from(rootProject.file("fas.traineddata"))
    into(layout.projectDirectory.dir("src/main/assets/tessdata"))
}

tasks.named("preBuild") { dependsOn(copyTrainedData) }

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    // بارکد
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    // OCR فارسی (Tesseract 5)
    implementation("com.github.adaptech-cz.tesseract4android:tesseract4android:4.7.0")
}
