import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.kapt)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

val localProps = Properties()
rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { localProps.load(it) }
val adsEnabled = localProps.getProperty("ADS_ENABLED", "false").toBoolean()
val admobAppId = localProps.getProperty("ADMOB_APP_ID", "")
val admobBannerId = localProps.getProperty("ADMOB_BANNER_ID", "")
val admobInterstitialId = localProps.getProperty("ADMOB_INTERSTITIAL_ID", "")
val admobRewardedId = localProps.getProperty("ADMOB_REWARDED_ID", "")
val admobOpenAdId = localProps.getProperty("ADMOB_OPEN_AD_ID", "")

// Release signing — reads from keystore.properties at the repo root.
// Create one by copying keystore.properties.template and filling in the
// values for the upload key you generated with keytool. Never commit it.
val keystoreProps = Properties()
val keystoreFile = rootProject.file("keystore.properties")
if (keystoreFile.exists()) {
    keystoreFile.inputStream().use { keystoreProps.load(it) }
}

val ciVersionCode = System.getenv("ANDROID_VERSION_CODE")?.toIntOrNull() ?: 1
val ciVersionName = System.getenv("ANDROID_VERSION_NAME") ?: "1.0.0"

android {
    namespace = "com.charles.pocketassistant"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.charles.pocketassistant"
        minSdk = 26
        targetSdk = 36
        versionCode = ciVersionCode
        versionName = ciVersionName

        testInstrumentationRunner = "com.charles.pocketassistant.HiltTestRunner"
        vectorDrawables.useSupportLibrary = true

        buildConfigField("boolean", "ADS_ENABLED", "$adsEnabled")
        buildConfigField("String", "ADMOB_BANNER_ID", "\"$admobBannerId\"")
        buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"$admobInterstitialId\"")
        buildConfigField("String", "ADMOB_REWARDED_ID", "\"$admobRewardedId\"")
        buildConfigField("String", "ADMOB_OPEN_AD_ID", "\"$admobOpenAdId\"")
        manifestPlaceholders["admobAppId"] = if (adsEnabled && admobAppId.isNotBlank()) admobAppId else "ca-app-pub-3940256099942544~3347511713"
    }

    signingConfigs {
        if (!keystoreProps.isEmpty) {
            create("release") {
                val storeFilePath = keystoreProps.getProperty("storeFile")
                // storeFile is resolved relative to the :app module directory.
                storeFile = file(storeFilePath)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")

            // Production ad IDs baked into the release build
            buildConfigField("boolean", "ADS_ENABLED", "true")
            buildConfigField("String", "ADMOB_BANNER_ID", "\"ca-app-pub-8382831211800454/6213916177\"")
            buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"ca-app-pub-8382831211800454/9638856567\"")
            buildConfigField("String", "ADMOB_REWARDED_ID", "\"ca-app-pub-8382831211800454/2887280805\"")
            buildConfigField("String", "ADMOB_OPEN_AD_ID", "\"ca-app-pub-8382831211800454/6355548601\"")
            manifestPlaceholders["admobAppId"] = "ca-app-pub-8382831211800454~6392077823"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += "-Xskip-metadata-version-check"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    testOptions {
        unitTests {
            // Lets android.util.Log no-op in JVM tests (AiJsonParser and similar).
            isReturnDefaultValues = true
        }
    }
    lint {
        baseline = file("lint-baseline.xml")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.google.material)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.work.hilt)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(libs.hilt.android)
    kapt(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.gson)

    implementation(libs.coil.compose)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.entity.extraction)
    implementation(libs.mlkit.language.id)
    implementation(libs.mlkit.smart.reply)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.digital.ink)
    implementation(libs.mlkit.document.scanner)
    implementation(libs.mediapipe.tasks.text)
    implementation(libs.google.aicore)
    implementation(libs.google.gms.ads)
    implementation(libs.play.review.ktx)
    // Round-4c: the vendored 0.8.0 classes jar is pure-JVM (no JNI .so libs), so the
    // model could never run on device. Use the real AAR which ships arm64-v8a/x86_64
    // native libs. Exclude its coroutines-android 1.9.0 dep: 1.9.0 pulls the
    // coroutines-bom 1.9.0 which constrains kotlinx-coroutines-guava/reactive to
    // 1.9.0 — those versions are not in the local gradle cache (offline build fails).
    // The app already declares coroutines-android 1.8.1 (libs.versions.toml), and
    // litertlm only touches stable coroutines APIs (Flow/produce/SendChannel), so
    // 1.8.1 is API-compatible and fully cached.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.13.1") {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-android")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    }
    // Round-4c: litertlm 0.13.1's POM pulls kotlin-reflect 2.2.21 (Kotlin metadata 2.2.0),
    // which the Kotlin 1.9.24 kapt metadata reader rejects (cap 2.1.0). litertlm only uses
    // kotlin-reflect for its optional tool-calling (ToolKt/ReflectionTool), which this app
    // never invokes — LiteRtLmBridge uses pure Java reflection (Class.forName/Method.invoke).
    // Exclude kotlin-reflect from the litertlm dep entirely.

    testImplementation(libs.junit)
    // Plain-SQLite harness for the real Room migration test (non-Android JVM).
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
    // Round-2e: Robolectric for real Room database integration tests on JVM.
    testImplementation("org.robolectric:robolectric:4.12.2")
    testImplementation("androidx.test:core:1.5.0")
    testImplementation("androidx.arch.core:core-testing:2.2.0")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.hilt.android.testing)
    kaptAndroidTest(libs.hilt.compiler)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

kapt {
    correctErrorTypes = true
}
