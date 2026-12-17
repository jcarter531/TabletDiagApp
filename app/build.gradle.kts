plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
 namespace = "com.tabletdiag"
 compileSdk = 34
 defaultConfig { applicationId = "com.tabletdiag"; minSdk = 26; targetSdk = 34; versionCode = 30; versionName = "3.0" }
 buildFeatures { compose = true }
 composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
 packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += setOf("**/libadb.so", "**/libfastboot.so") } }
}
dependencies {
 implementation("com.github.topjohnwu.libsu:core:6.0.0")
 implementation("androidx.activity:activity-compose:1.9.0")
 implementation(platform("androidx.compose:compose-bom:2024.06.00"))
 implementation("androidx.compose.material3:material3")
 implementation("androidx.compose.foundation:foundation")
 implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
android {
    val persistentKey = System.getenv("STUDIOBOX_KEYSTORE")
    if (!persistentKey.isNullOrBlank()) {
        signingConfigs {
            create("persistent") {
                storeFile = file(persistentKey)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
        buildTypes.getByName("debug").signingConfig = signingConfigs.getByName("persistent")
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("persistent")
    }
}
