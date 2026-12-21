import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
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
    // Round-4d: the vendored 0.8.0 classes jar AND the vendored 0.8.0 .so files were
    // both deleted. The jar was pure-JVM (no JNI), and the vendored .so files were
    // 0.8.0 (18,658,168/21,829,880 bytes) which do NOT match the 0.13.1 AAR's .so
    // (14,882,984 arm64 / 18,047,168 x86_64) — mixing 0.8.0 .so with 0.13.1 classes
    // would crash at JNI load time. The 0.13.1 AAR ships its own matching .so files.
    // Exclude its coroutines-android 1.9.0 dep: 1.9.0 pulls the coroutines-bom 1.9.0
    // which constrains kotlinx-coroutines-guava/reactive to 1.9.0 — those versions
    // are not in the local gradle cache (offline build fails). The app already
    // declares coroutines-android 1.8.1 (libs.versions.toml), and litertlm only
    // touches stable coroutines APIs (Flow/produce/SendChannel), so 1.8.1 is
    // API-compatible and fully cached.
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

// Round-4e: Split test JVMs — everything except the bridge contract test stays
// on the Gradle daemon JDK (17); the bridge contract test runs on a JDK >=21.
//
// Honest root cause (see _progress/round-4e.md):
// - The LiteRT-LM 0.13.1 AAR is Java 21 bytecode (major 65). JDK 17 CANNOT
//   load those classes at runtime (UnsupportedClassVersionError), so
//   LiteRtLmBridgeContractTest needs a test JVM >= 21.
// - Round 4d's first fix pointed ALL Test tasks at JDK 27. That broke
//   Robolectric: its bundled ASM rejects major version 71 (JDK 27 class
//   files), so every Robolectric test class hung/failed.
// - The Gradle daemon itself must also stay on 17: a 27 daemon fails at
//   startup inside the Kotlin plugin's version parser ("27.0.1.1").
//
// Fix: keep testDebugUnitTest on 17, exclude LiteRtLmBridgeContractTest from
// it (the class never imports AAR types so it still compiles under javac 17),
// and add testDebugBridgeContract — same compiled classes and classpath, but
// a separate JVM fork pointed at the first JDK >=21 found on the machine.
// The bridge task is wired into `check` so it cannot be silently skipped.
afterEvaluate {
    // Find a JDK >=21 for the bridge contract fork. The LiteRT-LM 0.13.1 AAR is
    // Java 21 bytecode (major 65): the JVM that loads those classes must be >=21.
    //
    // Round-4f fix 1 (Sakura): the candidate list named only 21s (openjdk@21,
    // zulu-21, temurin-21, JAVA_HOME_21_X64) plus the daemon JVM. The mini has
    // ONLY 17 and 27 installed, so bridgeJdk was null there, the task was never
    // registered, and the code only logged a warning — the silent skip 4e's own
    // brief banned. The mini's openjdk@27 is now a candidate: this fork runs ONLY
    // the plain-reflection bridge contract test, which does not need Robolectric's
    // ASM (the thing that chokes on major 71), so 27 is safe for THIS one fork.
    // 21 is preferred when present (closest to the AAR's own bytecode target).
    //
    // Candidates cover: homebrew openjdk@21/@27, zulu-21, Temurin 21 via sdkman,
    // GitHub Actions' setup-java toolchain caches (JAVA_HOME_21_X64), and the
    // daemon JVM itself if it happens to be >=21.
    val bridgeJdkCandidates = listOf(
        "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home",
        "/opt/homebrew/opt/openjdk@27/libexec/openjdk.jdk/Contents/Home",
        "/Library/Java/JavaVirtualMachines/zulu-21.jdk/Contents/Home",
        "/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home",
        System.getenv("JAVA_HOME_21_X64"),
        System.getProperty("java.home")  // the daemon JVM itself, if it happens to be >=21
    )
    // The daemon must stay on 17 for this project (a 27 daemon fails at startup
    // inside the Kotlin plugin's version parser), so the daemon JVM is only a
    // candidate when it is >=21 — which, given that, it never is here.
    fun majorOf(home: String): Int? = runCatching {
        val out = ByteArrayOutputStream()
        val proc = ProcessBuilder("$home/bin/java", "-version")
            .redirectErrorStream(true).start()
        proc.inputStream.copyTo(out)
        proc.waitFor()
        // e.g. 'openjdk version "21.0.4" 2024-07-16'
        Regex("\"(\\d+)").find(out.toString(StandardCharsets.UTF_8))
            ?.groupValues?.get(1)?.toInt()
    }.getOrNull()

    val bridgeJdk = bridgeJdkCandidates
        .filterNotNull()
        .distinct()
        .firstOrNull { home ->
            val bin = file("$home/bin/java")
            bin.exists() && (majorOf(home) ?: 0) >= 21
        }

    tasks.named("testDebugUnitTest", Test::class.java).configure {
        // Round-4e: exclude the bridge contract test — it needs a JDK >=21 fork
        // (AAR classes are major 65). It runs in testDebugBridgeContract instead.
        // Round-4f: the exclude pattern is a GLOB against test class FILES in
        // testClassesDirs (paths like com/charles/.../LiteRtLmBridgeContractTest.class).
        // PatternFilterable matches .class file paths, not fully-qualified class names.
        // (Filtering by class NAME uses filter { includeTestsMatching(...) }, a separate mechanism.)
        exclude("**/LiteRtLmBridgeContractTest.class")
    }

    if (bridgeJdk == null) {
        // Round-4f fix 1: a real configuration failure with a readable message,
        // NOT a warning plus a missing task. The task is still registered so the
        // failure is deterministic and names the exact requirement.
        val bridgeTask = tasks.register<Test>("testDebugBridgeContract") {
            description = "Runs only LiteRtLmBridgeContractTest on a JDK >=21 fork (AAR classes are Java 21 bytecode)"
            group = "verification"
            doFirst {
                throw GradleException(
                    "round-4f: No JDK >=21 found anywhere on this machine, but the " +
                        "LiteRT-LM 0.13.1 AAR is Java 21 bytecode (major 65) and " +
                        "LiteRtLmBridgeContractTest cannot run without one.\n" +
                        "Looked for: openjdk@21 (homebrew), openjdk@27 (homebrew), " +
                        "zulu-21, temurin-21, \$JAVA_HOME_21_X64, and the daemon JVM.\n" +
                        "Fix: install a JDK >=21 (e.g. 'brew install openjdk@21') or " +
                        "set JAVA_HOME_21_X64 to one, then rerun. Refusing to skip the " +
                        "bridge contract tests silently — a skipped bridge test is how " +
                        "rounds 4b/4c shipped a broken bridge."
                )
            }
        }
        logger.error("round-4f: No JDK >=21 found. testDebugBridgeContract is registered " +
            "but WILL FAIL at execution time with the message above (no silent skip).")
        tasks.named("check").configure { dependsOn(bridgeTask) }
        return@afterEvaluate
    }

    // Round-4f fix 2 (Sakura): derive the fork from the REAL testDebugUnitTest
    // task instead of reconstructing the classpath from sourceSets.getByName("test")
    // (the plain-Java convention). An Android unit test lives in the
    // debugUnitTest variant; its runtime classpath (mock android.jar, AAR classes
    // jars, generated R/BuildConfig) comes from that variant. Copying the real
    // task's testClassesDirs/classpath and depending on its compile tasks keeps
    // the fork honest by construction — the bridge test runs on exactly the same
    // compiled classes and classpath as testDebugUnitTest, just a different JVM.
    val debugUnitTestTask = tasks.named("testDebugUnitTest", Test::class.java)

    val bridgeTask = tasks.register<Test>("testDebugBridgeContract") {
        description = "Runs only LiteRtLmBridgeContractTest on a JDK >=21 fork (AAR classes are Java 21 bytecode)"
        group = "verification"

        // Separate JVM fork on the newer JDK. Robolectric does NOT run here:
        // only the bridge contract test is included, so the JDK 27-ASM
        // conflict from round 4d cannot occur.
        executable = "$bridgeJdk/bin/java"
        include("**/LiteRtLmBridgeContractTest.class")

        // Same compiled test classes and classpath as testDebugUnitTest.
        // Round-4f: copy the REAL task's testClassesDirs/classpath (the
        // debugUnitTest variant's, with mock android.jar, AAR classes jars,
        // generated R/BuildConfig) instead of reconstructing from
        // sourceSets("test") (the plain-Java convention, which misses the
        // variant classpath — Sakura's defect 2).
        //
        // Gradle 8.5's Test.testClassesDirs/classpath are plain fields
        // (not Property<>), and task-dependency resolution reads them BEFORE
        // doFirst runs — so assign them here with .get() on the provider.
        // afterEvaluate means the real task exists and its collections are
        // already wired; .get() inside this register block is safe.
        testClassesDirs = debugUnitTestTask.get().testClassesDirs
        classpath = debugUnitTestTask.get().classpath

        // Round-4f: do NOT dependsOn the test task itself. Copying testClassesDirs
        // and classpath already carries their builtBy compile dependencies (the
        // real task's compileDebugUnitTestKotlin / compileDebugUnitTestJavaWithJavac),
        // so Gradle compiles the test classes before the bridge runs. DependsOn on
        // the test task (debugUnitTestTask) creates an impossible circular dependency
        // (the bridge can never run unless the whole unit suite passes first).

        reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/testDebugBridgeContract"))
        reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/testDebugBridgeContract"))
    }

    logger.lifecycle("round-4f: bridge contract tests run on $bridgeJdk")

    // Wire into check so the bridge tests cannot be silently skipped.
    tasks.named("check").configure { dependsOn(bridgeTask) }
}
