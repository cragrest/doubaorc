import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 签名信息从 local.properties 读取，避免把密钥与口令写进版本库。
// local.properties 已在 .gitignore 中。
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.windrest.doubaorc"
    compileSdk = 35

    signingConfigs {
        create("release") {
            val storePath = localProps.getProperty("RELEASE_STORE_FILE") ?: ""
            if (storePath.isNotEmpty()) {
                storeFile = rootProject.file(storePath)
                storePassword = localProps.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = localProps.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = localProps.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
    }

    defaultConfig {
        applicationId = "com.windrest.doubaorc"
        minSdk = 26
        targetSdk = 35
        versionCode = 19
        versionName = "0.2.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    // 扫码页要当 LifecycleOwner 用：CameraX 绑定生命周期靠它，裸 Activity 会崩
    implementation("androidx.activity:activity:1.8.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 免 root 提权：Shizuku 把 App 临时借到 shell 权限，足够执行 settings/am/input 这一级别
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("dev.rikka.shizuku:aidl:13.1.5")
    // 扫一扫：CameraX 出帧，ZXing 解码。只用相机预览与一次二值化，不需要额外的扫码 UI 库
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.zxing:core:3.5.3")
}
