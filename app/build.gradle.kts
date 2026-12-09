import java.util.Properties

plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
}

android {
    namespace = "jp.mu.nutritionbridge"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "jp.mu.nutritionbridge"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "0.5"
    }

    // Persistent signing: the default debug keystore lives outside the
    // workspace and is regenerated whenever the build environment is
    // replaced, which silently breaks overwrite installs (signature
    // mismatch) — the exact failure ScreenTime Bridge hit. A dedicated
    // keystore kept with the project secrets (../.secrets/, never
    // committed elsewhere) keeps the signature stable across builds and
    // machines from day one. If the properties file is absent, fall back
    // to the default debug signing.
    signingConfigs {
        create("persistent") {
            val propsFile = rootProject.file("../.secrets/signing.properties")
            if (propsFile.exists()) {
                val props = Properties().apply {
                    propsFile.inputStream().use { load(it) }
                }
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            val persistent = signingConfigs.getByName("persistent")
            if (persistent.storeFile?.exists() == true) {
                signingConfig = persistent
            }
        }
        release {
            val persistent = signingConfigs.getByName("persistent")
            if (persistent.storeFile?.exists() == true) {
                signingConfig = persistent
            }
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
}

dependencies {
    // Health Connect client: the only writer path into Health Connect.
    // Pinned to 1.1.0-alpha10: the 1.1.0 release requires compileSdk 36,
    // while this toolchain has the android-35 platform; alpha10's AAR
    // metadata declares minCompileSdk 35 and its API surface (including
    // Metadata.manualEntryWithClientRecordId) is the 1.1.0 one.
    implementation("androidx.health.connect:connect-client:1.1.0-alpha10")
    // ComponentActivity + Activity Result API, used for the Health Connect
    // permission contract and the SAF folder picker.
    implementation("androidx.activity:activity-ktx:1.9.3")
    // DocumentFile, for walking the SAF-picked folder tree.
    implementation("androidx.documentfile:documentfile:1.0.1")
    // (v0.5 removed play-services-auth: the SAF relay needs no Google
    // sign-in and requests no OAuth scopes.)
    // Background import every 15 minutes (SPEC section 8, corrected:
    // WorkManager's minimum periodic interval).
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
    // The real org.json implementation for local unit tests: the org.json
    // classes inside android.jar are stubs that throw when called off a
    // device, so the entry-parsing tests need the genuine artifact on the
    // test classpath.
    testImplementation("org.json:json:20240303")
}
