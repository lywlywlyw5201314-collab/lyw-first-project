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
        versionCode = 39
        versionName = "0.7.11"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        // 0.4.0 鑷姩鏇存柊: Updater.kt 闇€�?BuildConfig.VERSION_NAME 涓庤繙绔?release tag 姣旇�?
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // 璇勫搂F: 鍗曟祴浠?JUnit 4 杩佸�?JUnit 5, �?JUnit Platform �?
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // �? 渚濊�? 閫愭潯鍗囩骇, 姣忔潯鐙珛鎻愪�?鐩�? appcompat 1.8.0 / material 1.14.0 / recyclerview 1.4.0 / core-ktx 1.19.1)
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")

    // 璇勫�?�?.6: 4 椤电鎷?Fragment/ViewModel, 寮曞�?fragment-ktx (Fragment + viewModels 鎵╁�?
    implementation("androidx.fragment:fragment-ktx:1.8.0")

    // 0.6.1(鐢ㄦ埛瑕佹眰): 鍒犻櫎鎴浘璇嗗埆鍔熻兘 鈥斺�?ML Kit 涓�?OCR �?exifinterface 渚濊禆涓€骞剁Щ闄?
    // (鍘熸湰涓?bundled �?~15MB 妯″�? 鍒犻櫎鍚?APK 浣撶Н鏄捐憲鍑忓皬, 涓嶅啀闇€瑕佸浘鍍忚�?

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // 璇勫搂F: JUnit 5 (jupiter) 鑱氬悎浠?�?api/params/engine), 閰嶅悎涓婇潰 useJUnitPlatform
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    // 璇勫搂F: Gradle 9 涓嶅啀鑷姩娉ㄥ叆 JUnit Platform 鍚姩鍣? 闇€鏄惧紡鏀惧埌娴嬭瘯杩愯鏈熺被璺緞
    // (launcher 1.14.4 涓庝笂闈?jupiter 5.14.4 鍚屽�?platform 1.14.4 瀹舵�?
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.4")
}

