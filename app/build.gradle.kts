plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.boss.photobooth"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.boss.photobooth"
        minSdk = 26
        targetSdk = 35
        // GitHub Actions ใส่เลขรอบการ build ให้ แอปใช้เลขนี้เช็กว่ามีเวอร์ชันใหม่หรือไม่
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.$build"
        // เฉพาะมือถือจริง (ARM) ไม่ใส่ไลบรารีของ x86 → ไฟล์ APK เล็กลงมาก
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // กุญแจเซ็นแอปแบบตายตัว: SHA-1 จะเหมือนเดิมทุกครั้งที่ build ทำให้ล็อกอิน Google ไม่พัง
    // SHA-1 = D8:19:4A:A3:2F:C3:5E:A6:47:0B:2C:31:4E:FD:C0:FF:40:C7:A3:3A
    signingConfigs {
        create("booth") {
            storeFile = file("booth-debug.keystore")
            storePassword = "android"
            keyAlias = "boothdebug"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("booth")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("booth")
        }
    }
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // ค้นหารูปด้วยใบหน้า: ML Kit หาใบหน้า + MobileFaceNet (LiteRT) แปลงใบหน้าเป็นตัวเลขไว้เทียบกัน
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.mlkit:pose-detection:18.0.0-beta5")
    implementation("com.google.ai.edge.litert:litert:1.4.2")
}
