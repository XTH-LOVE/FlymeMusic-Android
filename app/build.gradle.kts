import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.xthlove.flymemusic"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.xthlove.flymemusic"
        minSdk = 26
        targetSdk = 35
        versionCode = 19
        versionName = "0.4.2"
        // 内嵌 Go 服务 AAR 只打 arm64（用户 Redmi），控制体积
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        getByName("debug") {
            // 沿用 0.1.2 的 debug.keystore，保证可覆盖安装
            storeFile = file("../debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            // 正式签名：密码读工程根 keystore.properties（本地文件，不进 git）
            val props = Properties()
            val propsFile = rootProject.file("keystore.properties")
            if (propsFile.exists()) propsFile.inputStream().use { props.load(it) }
            storeFile = rootProject.file(props.getProperty("storeFile", "release.keystore"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    dexOptions { javaMaxHeapSize = "2g" }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"; resources.excludes += "nonJvmMain/**"
        // .so 压缩存放不解压，APK 增量约 AAR 大小（~8.4MB）
        jniLibs { useLegacyPackaging = true }
    }
}
dependencies {
    // 内嵌 go-music-api（gomobile bind，mobile/ 封装包）
    implementation(files("libs/gomusic.aar"))
    // 离线语音引擎 sherpa-onnx 1.12.34 官方 AAR
    // （github.com/k2-fsa/sherpa-onnx Releases，Apache-2.0；
    // SHA-256 9042637b…8535b，含四 ABI，abiFilters 只打 arm64-v8a）。
    // 模型仍按需下载不进包；桥接见 voice/SherpaBridge.kt。
    implementation(files("libs/sherpa-onnx.aar"))
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // 封面取色：jordond/kmpalette 是 androidx.palette 的多平台移植，但其
    // 4.0 需 Kotlin 2.4（本工程 2.0.21 读不了元数据）、3.1 又拖 korim 与
    // 旧版 Compose；Android 单平台直接用原版 androidx.palette 1.0.0
    // （23KB 纯 Java，中位切分量化 + vibrant/muted/dark/light 目标评分）。
    // 1.1.0 需 Kotlin 2.2 同样接不了，故锁定 1.0.0。
    implementation("androidx.palette:palette:1.0.0")
    // 二维码本地生成（一起听邀请码，Apache-2.0，纯 Java 无传递依赖）
    implementation("com.google.zxing:core:3.5.3")
    // Baseline Profile 本地安装（规则见 src/main/baselineProfiles/，
    // 生成说明见 docs/BASELINE_PROFILE.md；此前由 Compose 传递引入）
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
