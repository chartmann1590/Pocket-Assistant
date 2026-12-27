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
// Debug-only fallback prices for the premium screen (local.properties only).
// The release buildType below hard-overrides this to false.
val billingDebugPrices = localProps.getProperty("BILLING_DEBUG_PRICES", "false").toBoolean()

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

// Round-4j: pin kotlinx-serialization to the app's version (1.6.3,
// libs.versions.toml) against the transitive 1.7.3 that comes in via
// litertlm-android 0.21.0 -> litert-api 2.5.0 -> lifecycle-runtime 2.10.0
// (which bumps the whole lifecycle family to 2.10.0; its
// lifecycle-viewmodel-savedstate 2.10.0 POM declares
// kotlinx-serialization-core 1.7.3, which wins over the app's 1.6.3 by the
// normal highest-version resolution).
//
// Why this breaks without the force: serialization 1.7.x is compiled with
// Kotlin 2.0.0-RC1+, and its Kotlin metadata is rejected by this project's
// Kotlin 1.9.24 compiler when the app's own @Serializable classes
// (AiJsonParser, BulkTaskApplier, BulkTaskExecutor, ...) compile against the
// classpath's serialization-core. First 4j build after removing the litert
// excludes died in compileDebugKotlin: "serialization 1.7.3 requires Kotlin
// 2.0.0-RC1 or newer".
//
// Why 1.6.3 is safe under lifecycle 2.10.0: javap inspection of
// lifecycle-viewmodel-savedstate 2.10.0 and savedstate 1.4.0 shows their
// serialization usage is limited to APIs that are source/binary-stable across
// 1.6.x -> 1.7.x (KSerializer, SerializationStrategy, DeserializationStrategy,
// SerializersKt.serializer, SerializersModule, SerialDescriptor,
// CompositeDecoder/Encoder, BuiltinSerializersKt, StructureKind,
// PolymorphicSerializer, internal.PluginGeneratedSerialDescriptor,
// internal.IntSerializer). The app itself never uses SavedStateHandle
// serialization delegates. Gradle constraints only raise minimums and cannot
// downgrade, so resolutionStrategy.force is the only mechanism that pins below
// a transitively requested version.
// Round-6b: billing-ktx 9.1.0's Gradle module metadata carries a
// "consistent resolution" constraint pinning kotlin-stdlib to {strictly 2.2.10}
// on the compile/runtime classpaths. That drags kotlin-stdlib 2.2.10 (class-file
// metadata version 2.2.0) onto debugCompileClasspath, and kapt's javac then
// reads 2.2.0 metadata through dagger-spi 2.52's shaded kotlinx-metadata reader
// (cap: 2.1.0) -> "Provided Metadata instance has version 2.2.0". Hilt 2.61
// fixes the reader but its Android Gradle plugin requires AGP >= 9.0.0 (project
// is on AGP 8.13.2), so instead we force the whole Kotlin stdlib family back to
// the project's 1.9.24. billing-ktx/billing only use stable stdlib APIs that
// exist in 1.9.24, so the 1.9.24 runtime is sufficient.
configurations.all {
    resolutionStrategy.force(
        "org.jetbrains.kotlinx:kotlinx-serialization-core:1.6.3",
        "org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3",
        "org.jetbrains.kotlin:kotlin-stdlib:1.9.24",
        "org.jetbrains.kotlin:kotlin-stdlib-common:1.9.24"
    )
}

android {
    namespace = "com.charles.pocketassistant"
    compileSdk = 36
    // Round 26: pin the NDK to the locally-installed r27c. The default NDK
    // (27.0.12077973) is a symlink to /Volumes/AI-SSD (external volume) whose
    // source.properties is unreadable in this environment ("Operation not
    // permitted"), which fails stripDebugDebugSymbols. See _progress/round-23.md.
    ndkVersion = "27.2.12479018"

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
        // Debug-only fallback prices for the premium screen. MUST be false in
        // release: shipped UI may never show hardcoded prices (Play policy).
        buildConfigField("boolean", "BILLING_DEBUG_PRICES", "$billingDebugPrices")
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
            // Hardcoded fallback prices are a debug-only escape hatch and can
            // NEVER ship in a release build.
            buildConfigField("boolean", "BILLING_DEBUG_PRICES", "false")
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
    implementation(libs.billing.ktx)
    // Round-4d: the vendored 0.8.0 classes jar AND the vendored 0.8.0 .so files were
    // both deleted. The jar was pure-JVM (no JNI), and the vendored .so files were
    // 0.8.0 (18,658,168/21,829,880 bytes) which do NOT match the 0.13.1 AAR's .so
    // (14,882,984 arm64 / 18,047,168 x86_64) — mixing 0.8.0 .so with 0.13.1 classes
    // would crash at JNI load time. The AAR ships its own matching .so files.
    // Round-4i: bump to 0.21.0 — newest on Google Maven (maven-metadata.xml
    // 2026-12-21). Required by Qwen3-0.6B.litertlm ("requires LiteRT-LM 0.18.0 or
    // newer" — on 0.18.0+ the chat template handles user turns; the legacy
    // mixed_int4 path that dropped user turns, the route-A symptom, is removed).
    // Satisfies every profile: qwen2.5 1.5B card "needs 0.18.0 or newer"; qwen3
    // card "requires 0.18.0 or newer"; gemma4 e2b/e4b cards state no explicit
    // minimum (verified HEAD + Dec-14 commit); 0.21.0 release notes: "Gemma 4
    // output quality improved".
    //
    // Round-4j: REMOVED `exclude(group = "com.google.ai.edge.litert")`. That group
    // is what ships the native libraries liblitertlm_jni.so NEEDS at runtime:
    //   litert-ynnpack 2.5.0 -> libLiteRt.so            (DT_NEEDED of liblitertlm_jni.so)
    //   litert-gpu     2.5.0 -> libLiteRtClGlAccelerator.so
    //   litert-api     2.5.0 -> liblitert_jni.so
    // Sakura's Pixel 8 Pro device run (build 072c8e6, evidence/r4i-device-2026-12-21.md)
    // proved the consequence: every self-test route died at Engine.initialize with
    // UnsatisfiedLinkError: Failed to load native library litertlm_jni — the APK had
    // liblitertlm_jni.so (10,005,600 B) but NOT libLiteRt.so, so dlopen failed on the
    // missing DT_NEEDED. The old exclusion's rationale (lifecycle 2.10 / compose 1.9
    // require AGP 8.6+) is STALE: this project is on AGP 8.13.2 / Gradle 8.14.5 since
    // round 4i (commit c0e4988). scripts/check-apk-so.sh now fails the gate on any
    // unsatisfiable DT_NEEDED, so this class of bug cannot ship silently again.
    //
    // Exclusions kept (each still load-bearing — verified by the 4j build):
    // - kotlinx-coroutines-android: 0.21.0's POM wants 1.11.0, which pulls
    //   coroutines-bom 1.11.0 constraining kotlinx-coroutines-guava/reactive to
    //   1.11.0 — those are NOT in the local gradle cache (offline build fails).
    //   The app declares coroutines-android 1.8.1 and litertlm only touches stable
    //   coroutines APIs (Flow/produce/SendChannel), so 1.8.1 is API-compatible.
    // - kotlin-reflect: 0.21.0's POM pulls 2.4.0 (Kotlin metadata 2.4.0), which the
    //   Kotlin 1.9.24 kapt metadata reader rejects (cap 2.1.0). litertlm only uses
    //   kotlin-reflect for optional tool-calling (ToolKt/ReflectionTool), which this
    //   app never invokes — LiteRtLmBridge uses pure Java reflection.
    // - gson: 0.21.0's POM pulls 2.14.0; the app pins 2.10.1 (via mlkit). litertlm's
    //   own code only uses basic Gson APIs (JsonObject, Gson()), stable across
    //   2.10→2.14.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0") {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-android")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
        exclude(group = "com.google.code.gson", module = "gson")
    }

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

// Round-4i: Split test JVMs — everything except the bridge contract test stays
// on the Gradle daemon JDK (17); the bridge contract test runs on a JDK >=25.
//
// Honest root cause (see _progress/round-4e.md and round-4i.md):
// - The LiteRT-LM 0.21.0 AAR is Java 25 bytecode (class file major 69). JDK 17
//   and JDK 21 CANNOT load those classes at runtime
//   (UnsupportedClassVersionError), so LiteRtLmBridgeContractTest needs a test
//   JVM >= 25. (0.13.1 was major 65 / JDK 21; the bar moved with the upgrade.)
// - Round 4d's first fix pointed ALL Test tasks at JDK 27. That broke
//   Robolectric: its bundled ASM rejects major version 71 (JDK 27 class
//   files), so every Robolectric test class hung/failed.
// - The Gradle daemon itself must also stay on 17: a 27 daemon fails at
//   startup inside the Kotlin plugin's version parser ("27.0.1.1").
//
// Fix: keep testDebugUnitTest on 17, exclude LiteRtLmBridgeContractTest from
// it (the class never imports AAR types so it still compiles under javac 17),
// and add testDebugBridgeContract — same compiled classes and classpath, but
// a separate JVM fork pointed at the first JDK >=25 found on the machine.
// The bridge task is wired into `check` so it cannot be silently skipped.
afterEvaluate {
    // Find a JDK >=25 for the bridge contract fork. The LiteRT-LM 0.21.0 AAR is
    // Java 25 bytecode (major 69): the JVM that loads those classes must be >=25.
    //
    // Round-4f fix 1 (Sakura) history: the candidate list named only 21s and
    // the mini had ONLY 17 and 27 installed, so bridgeJdk was null there. The
    // mini's openjdk@27 is still a candidate — this fork runs ONLY the
    // plain-reflection bridge contract test, which does not need Robolectric's
    // ASM (the thing that chokes on major 71), so 27 is safe for THIS one fork.
    //
    // Candidates cover: homebrew openjdk@25/@26/@27, Temurin via sdkman,
    // GitHub Actions' setup-java toolchain caches (JAVA_HOME_25_X64), and the
    // daemon JVM itself if it happens to be >=25.
    val bridgeJdkCandidates = listOf(
        "/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home",
        "/opt/homebrew/opt/openjdk@26/libexec/openjdk.jdk/Contents/Home",
        "/opt/homebrew/opt/openjdk@27/libexec/openjdk.jdk/Contents/Home",
        "/Library/Java/JavaVirtualMachines/zulu-25.jdk/Contents/Home",
        "/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home",
        System.getenv("JAVA_HOME_25_X64"),
        System.getProperty("java.home")  // the daemon JVM itself, if it happens to be >=25
    )
    // The daemon must stay on 17 for this project (a 27 daemon fails at startup
    // inside the Kotlin plugin's version parser), so the daemon JVM is only a
    // candidate when it is >=25 — which, given that, it never is here.
    fun majorOf(home: String): Int? = runCatching {
        val out = ByteArrayOutputStream()
        val proc = ProcessBuilder("$home/bin/java", "-version")
            .redirectErrorStream(true).start()
        proc.inputStream.copyTo(out)
        proc.waitFor()
        // e.g. 'openjdk version "25.0.1" 2025-10-21'
        Regex("\"(\\d+)").find(out.toString(StandardCharsets.UTF_8))
            ?.groupValues?.get(1)?.toInt()
    }.getOrNull()

    val bridgeJdk = bridgeJdkCandidates
        .filterNotNull()
        .distinct()
        .firstOrNull { home ->
            val bin = file("$home/bin/java")
            bin.exists() && (majorOf(home) ?: 0) >= 25
        }

    tasks.named("testDebugUnitTest", Test::class.java).configure {
        // Round-4e: exclude the bridge contract test — it needs a JDK >=25 fork
        // (AAR classes are major 69). It runs in testDebugBridgeContract instead.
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
            description = "Runs only LiteRtLmBridgeContractTest on a JDK >=25 fork (AAR classes are Java 25 bytecode)"
            group = "verification"
            doFirst {
                throw GradleException(
                    "round-4i: No JDK >=25 found anywhere on this machine, but the " +
                        "LiteRT-LM 0.21.0 AAR is Java 25 bytecode (major 69) and " +
                        "LiteRtLmBridgeContractTest cannot run without one.\n" +
                        "Looked for: openjdk@25/@26/@27 (homebrew), zulu-25, " +
                        "temurin-25, \$JAVA_HOME_25_X64, and the daemon JVM.\n" +
                        "Fix: install a JDK >=25 (e.g. 'brew install openjdk@25') or " +
                        "set JAVA_HOME_25_X64 to one, then rerun. Refusing to skip the " +
                        "bridge contract tests silently — a skipped bridge test is how " +
                        "rounds 4b/4c shipped a broken bridge."
                )
            }
        }
        logger.error("round-4i: No JDK >=25 found. testDebugBridgeContract is registered " +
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
        description = "Runs only LiteRtLmBridgeContractTest on a JDK >=25 fork (AAR classes are Java 25 bytecode)"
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

    logger.lifecycle("round-4i: bridge contract tests run on $bridgeJdk")

    // Wire into check so the bridge tests cannot be silently skipped.
    tasks.named("check").configure { dependsOn(bridgeTask) }
}
