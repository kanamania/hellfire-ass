import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val ownerSigning = Properties().apply {
    val source = rootProject.file("signing.properties")
    if (source.isFile) source.inputStream().use { load(it) }
}

// -PgitCommit=<sha> is for build hosts that get the source without .git (the LAN compute node).
val gitCommit: String = (providers.gradleProperty("gitCommit").orNull ?: try {
    providers.exec { commandLine("git", "rev-parse", "HEAD"); isIgnoreExitValue = true }.standardOutput.asText.get().trim()
} catch (e: Exception) { "" }).trim().takeIf { Regex("[0-9a-f]{40}").matches(it) } ?: ""

android {
    namespace = "com.hellfire.ass"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "com.hellfire.ass"
        minSdk = 29
        targetSdk = 36
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
        versionCode = 17
        versionName = "0.15.2"
        testInstrumentationRunner = "com.hellfire.ass.PredeviceRunner"
        buildConfigField("boolean", "EMULATOR_BUILD", "false")
        // The commit this build came from; the server setup checks the same code out. Empty without git.
        buildConfigField("String", "GIT_COMMIT", "\"${gitCommit}\"")
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    signingConfigs {
        if (ownerSigning.isNotEmpty()) create("ownerRelease") {
            storeFile = rootProject.file(ownerSigning.getProperty("storeFile"))
            storePassword = ownerSigning.getProperty("storePassword")
            keyAlias = ownerSigning.getProperty("keyAlias")
            keyPassword = ownerSigning.getProperty("keyPassword")
        }
    }
    buildTypes {
        getByName("debug") { ndk { abiFilters += "arm64-v8a" } }
        create("emulator") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".emulator"
            ndk { abiFilters.clear(); abiFilters += "x86_64" }
            buildConfigField("boolean", "EMULATOR_BUILD", "true")
            matchingFallbacks += "debug"
        }
        create("deviceTest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".devicetest"
            matchingFallbacks += "debug"
        }
        getByName("release") {
            ndk { abiFilters += "arm64-v8a"; debugSymbolLevel = "FULL" }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (ownerSigning.isNotEmpty()) signingConfig = signingConfigs.getByName("ownerRelease")
        }
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".benchmark"
            matchingFallbacks += "release"
        }
        create("profile") {
            initWith(getByName("benchmark"))
            // Collect original method names; R8 rewrites these rules in the optimized build.
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
    testBuildType = providers.gradleProperty("integrationBuildType").getOrElse("emulator")
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    sourceSets.getByName("test").resources.srcDir("schemas")
    sourceSets.getByName("androidTest").assets.srcDir("schemas")
    sourceSets.getByName("profile").manifest.srcFile("src/benchmark/AndroidManifest.xml")
    lint { abortOnError = true }
    // The Hexagon skel libraries are loaded by the DSP from files, so native libraries must be extracted into nativeLibraryDir.
    // Only the HTP pieces for Hexagon v79 (Snapdragon 8 Elite, the owner's OnePlus 13s) and v81 (Snapdragon 8 Gen 5 and 8 Elite Gen 5, the newest in qnn-runtime 2.50.0) are kept; JIT (Prepare), DSP, GPU and older-HTP libraries are not needed for ahead-of-time bundles.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf("**/libQnnHtpPrepare.so", "**/libQnnDsp*.so", "**/libQnnGpu.so", "**/libQnnHtpV6*.so", "**/libQnnHtpV7[35]*.so", "**/libLiteRtCompilerPlugin_Qualcomm.so")
        }
        resources { excludes += setOf("META-INF/NOTICE.md", "META-INF/LICENSE.md", "META-INF/LICENSE.txt", "META-INF/NOTICE.txt") } }
}
// Handover builds carry their version and variant (owner naming rule); test-only variants keep Gradle's names for tools/.
@Suppress("DEPRECATION")
android.applicationVariants.all {
    val variant = this
    val type = variant.buildType.name
    if (type == "debug" || type == "release") variant.outputs.all {
        val unsigned = if (type == "release" && variant.signingConfig == null) "-unsigned" else ""
        (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
            "HellFire-Ass-${variant.versionName}-code${variant.versionCode}-$type$unsigned.apk"
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(libs.camera.core)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.service)
    implementation(libs.fused.location)
    implementation(libs.google.auth)
    implementation(libs.litertlm)
    implementation(libs.litert.npu.qualcomm)
    implementation(libs.qnn.runtime)
    implementation(libs.ocr)
    implementation(libs.image.labeling)
    implementation(libs.barcode.scanning)
    implementation(libs.mediapipe.text)
    implementation(libs.onnxruntime)
    implementation(libs.sqlcipher)
    implementation(libs.jsch)
    implementation(libs.bouncycastle)
    implementation(libs.android.mail)
    implementation(libs.android.activation)
    implementation(libs.work.runtime)
    implementation(libs.core)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.appfunctions)
    ksp(libs.appfunctions.compiler)
    implementation(libs.coroutines.android)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.transformer)
    implementation(libs.exifinterface)
    "benchmarkImplementation"(libs.profileinstaller)
    "profileImplementation"(libs.profileinstaller)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
    androidTestImplementation(libs.test.uiautomator)
    "emulatorImplementation"("androidx.compose.ui:ui-test-manifest")
    "deviceTestImplementation"("androidx.compose.ui:ui-test-manifest")
}
