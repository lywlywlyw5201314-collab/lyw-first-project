plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.notifyledger"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.notifyledger"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "0.5.4"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        // 0.4.0 自动更新: Updater.kt 需要 BuildConfig.VERSION_NAME 与远端 release tag 比较
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // 评审§F: 单测从 JUnit 4 迁到 JUnit 5, 走 JUnit Platform 跑
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // 批1 依赖: 逐条升级, 每条独立提交(目标: appcompat 1.8.0 / material 1.14.0 / recyclerview 1.4.0 / core-ktx 1.19.1)
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")

    // 评审 §2.6: 4 页签拆 Fragment/ViewModel, 引入 fragment-ktx (Fragment + viewModels 扩展)
    implementation("androidx.fragment:fragment-ktx:1.8.0")

    // ML Kit 本地 OCR(离线): 用 bundled 版(模型随 APK 内置, 无需 Google Play 服务)
    // —— vivo/国产 ROM 无 GMS 时 GMS 版 play-services-mlkit-* 会 NoClassDefFoundError, 截图识别不可用;
    //  bundled 版包名/API 完全相同(com.google.mlkit.vision.*), OcrHelper 代码零改动, 中文模型内置(~15MB)
    implementation("com.google.mlkit:text-recognition-chinese:16.0.0")
    implementation("androidx.exifinterface:exifinterface:1.3.6")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // 评审§F: JUnit 5 (jupiter) 聚合件(含 api/params/engine), 配合上面 useJUnitPlatform
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    // 评审§F: Gradle 9 不再自动注入 JUnit Platform 启动器, 需显式放到测试运行期类路径
    // (launcher 1.14.4 与上面 jupiter 5.14.4 同属 platform 1.14.4 家族)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.4")
}
