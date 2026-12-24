import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing: ~/.android-manina/keystore.properties (storeFile, storePassword, keyAlias, keyPassword), or the file
// named by MANINA_ANDROID_KEYSTORE_PROPERTIES. Never committed.
val keystoreFile = System.getenv("MANINA_ANDROID_KEYSTORE_PROPERTIES")?.let { File(it) }
    ?: File(System.getProperty("user.home"), ".android-manina/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) }
}

android {
    namespace = "ai.manina.agent"
    compileSdk = 36

    defaultConfig {
        vectorDrawables.useSupportLibrary = true // no PNGs for API < 24: Compose reads the XML itself (vectorResource crashed on Android 6)
        applicationId = "ai.manina.agent"
        minSdk = 23
        targetSdk = 36
        versionCode = 45
        versionName = "0.2.38"
        // Debug builds' sandbox backend (Settings › Diagnostics), from ~/.gradle/gradle.properties; empty in the public build
        buildConfigField("String", "SANDBOX_SITE", "\"${(findProperty("manina.sandboxSite") ?: "")}\"")
        buildConfigField("String", "SANDBOX_API", "\"${(findProperty("manina.sandboxApi") ?: "")}\"")
        // ML Kit OCR ships a ~11 MB native library per ABI; phones are ARM (x86 only matters for emulators).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // Instrumentation tests (src/androidTest): real runs with a simulated board on an emulator (android/tools/simtest.sh).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["clearPackageData"] = "true" // every test starts from a fresh install's state
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = keystoreFile.parentFile.resolve(keystoreProps.getProperty("storeFile").replaceFirst("~", System.getProperty("user.home")))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            ndk { debugSymbolLevel = "FULL" } // Play wants symbols for the bundled native libraries
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        // A real-device test of Manina AI Free (tools/testlab-freerun.sh): the debug build under the store app id, signed
        // with the upload key, so the gateway enrolls it as a dev phone (Play Integrity checks the package name and
        // the certificate). Play flavor only; instrumented only with -PtestBuildType=devrun.
        create("devrun") {
            initWith(getByName("debug"))
            applicationIdSuffix = null
            versionNameSuffix = "-devrun"
            matchingFallbacks += "debug"
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    testBuildType = (findProperty("testBuildType") as String?) ?: "debug"

    // play: the Play Store build (Play's automatic protection needs minSdk 24). oss: GitHub/sideload, Android 6 too.
    flavorDimensions += "dist"
    productFlavors {
        // ACCOUNTS: manina.ai sign-in and pasted keys. Off on Play until the site's /cli/login and the API's
        // /api/playground routes are live (2026-11-30: both 404); Manina AI Free needs neither.
        create("play") { dimension = "dist"; minSdk = 24; buildConfigField("boolean", "ACCOUNTS", "false") }
        create("oss") { dimension = "dist"; minSdk = 23; buildConfigField("boolean", "ACCOUNTS", "true") }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        animationsDisabled = true
    }
}

// The Android prompts live once, in the repo's prompts/android (next to the iOS ones); each build copies them into the
// app's assets as prompts/*.md (model/LlmBrain.kt reads them).
abstract class CopyPrompts : DefaultTask() {
    @get:InputDirectory abstract val source: DirectoryProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun copy() {
        val dir = output.get().asFile.resolve("prompts").apply { deleteRecursively(); mkdirs() }
        source.get().asFile.listFiles { f -> f.extension == "md" }!!.forEach { it.copyTo(dir.resolve(it.name)) }
    }
}

val copyPrompts = tasks.register<CopyPrompts>("copyPrompts") {
    source.set(rootProject.layout.projectDirectory.dir("../prompts/android"))
    output.set(layout.buildDirectory.dir("generated/promptAssets"))
}

androidComponents {
    beforeVariants(selector().withBuildType("devrun").withFlavor("dist" to "oss")) { it.enable = false }
    onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(copyPrompts, CopyPrompts::output) }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // On-device OCR (ocr/MlKitOcr.kt): the BUNDLED recognizer, model in the APK, no Google Play services needed.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    // Manina AI Free's anonymous enrollment (trial/Attestors.kt): Play Integrity, the play build only. oss keeps sign-in.
    "playImplementation"("com.google.android.play:integrity:1.6.0")
    // App updates (update/StoreUpdates.kt): Google Play in-app updates, the play build only. oss reads GitHub releases.
    "playImplementation"("com.google.android.play:app-update:2.1.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestUtil("androidx.test:orchestrator:1.5.1")
}
