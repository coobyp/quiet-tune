plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.coobyp.quiettune"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.coobyp.quiettune"
        minSdk = 29
        targetSdk = 35
        // 9101's builder passes -Pvc=<100 + commit count>, so every push is a higher version
        val vc = (project.findProperty("vc") as String?)?.toInt() ?: 1
        versionCode = vc
        versionName = if (vc >= 100) "1.${vc - 100}" else "1.0"
    }
    signingConfigs {
        create("rel") {
            // the key lives on 9101 only (~/.keys), never in this repo
            storeFile = file(System.getenv("QT_KEYSTORE") ?: rootProject.file("quiettune.jks").path)
            val pw = System.getenv("QT_KEY_PASS") ?: "quiettune"
            storePassword = pw; keyAlias = "quiettune"; keyPassword = pw
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("rel") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
