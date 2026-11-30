import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "ai.sushrut.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.sushrut.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing comes from keystore.properties (git-ignored) — see docs/ANDROID_RELEASE.md
    val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }
    }
    signingConfigs {
        if (keystoreProps != null) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    // Debug builds can pin an App Check debug token already registered in the Firebase console
    // (local.properties: appCheckDebugToken=…, git-ignored), so a reinstall or cleared data never makes a new one.
    val appCheckDebugToken = rootProject.file("local.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }.getProperty("appCheckDebugToken")
    }.orEmpty()

    buildTypes {
        debug {
            buildConfigField("String", "APP_CHECK_DEBUG_TOKEN", "\"$appCheckDebugToken\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProps != null) signingConfig = signingConfigs.getByName("release")
        }
        // Release code (R8, shrinking), debug-signed and profileable, so it can be measured on an emulator.
        // Never distributed. Pass -Psushrut.collectProfile=true to build it without R8: the generator needs real
        // method names, and R8 rewrites src/main/*-prof.txt when this variant is minified again.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
            if (providers.gradleProperty("sushrut.collectProfile").orNull == "true") {
                isMinifyEnabled = false
                isShrinkResources = false
            }
        }
        // "Smooth" test build for a sideloaded phone: the release code (R8, no debuggable runtime, baseline profile
        // installed) so scrolling and animation run at real speed, but debug-signed and with the debug App Check
        // provider and pinned token so Gemini works without Play Integrity. Same applicationId as debug.
        create("preview") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
            buildConfigField("String", "APP_CHECK_DEBUG_TOKEN", "\"$appCheckDebugToken\"")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    // golden parity on device: the androidTest APK carries the same golden files as the JVM tests
    sourceSets["androidTest"].resources.srcDir("../domain/clinical/src/test/resources")
    // The benchmark build runs the release code paths (real microphone, Play Integrity App Check)
    sourceSets["benchmark"].kotlin.srcDir("src/release/kotlin")
    // The preview build uses the debug App Check provider (and the test mic hook, inert unless test_mic.wav exists)
    sourceSets["preview"].kotlin.srcDir("src/debug/kotlin")
    testOptions { unitTests { isIncludeAndroidResources = true } }
    sourceSets["preview"].manifest.srcFile("src/benchmark/AndroidManifest.xml")
    packaging { resources { excludes += setOf("META-INF/LICENSE.md", "META-INF/LICENSE-notice.md") } }
    // The language is chosen inside the app (Settings), not by the phone: a Play Store install must carry every
    // language's screens, or a phone set to English would show English after choosing Tamil.
    bundle { language { enableSplit = false } }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":domain:clinical"))
    implementation(project(":domain:conversation"))
    implementation(project(":core:data"))
    implementation(project(":data:ai"))
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.appcheck.playintegrity)
    debugImplementation(libs.firebase.appcheck.debug)
    "previewImplementation"(libs.firebase.appcheck.debug)

    implementation(libs.androidx.core.ktx)
    // Installs the baseline profile (src/main/baseline-prof.txt) on devices that don't get it from Play
    implementation(libs.profileinstaller)
    // Android 12 splash screen (and its backport): the logo mark hands off to the app's orb
    implementation(libs.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    testImplementation(libs.junit)
    // Preview screenshots (ScreenPreviewTest): Compose rendered on the JVM with Robolectric's native graphics
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.compose.ui.test.accessibility)
    androidTestImplementation(libs.firebase.ai)
    debugImplementation(libs.compose.ui.test.manifest)
}

// Firebase (Gemini via AI Logic) is configured by app/google-services.json, which is git-ignored and supplied by
// the developer. Without it the app builds and runs; the Gemini route reports "not set up".
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")
