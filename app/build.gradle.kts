plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "network.sentinel.dvpn.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "network.sentinel.dvpn"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "network.sentinel.dvpn.app.HiltTestRunner"

        // Per-ABI APKs for the release publish (universal fallback keeps
        // `assembleRelease` and connected tests working without a filter).
        ndk {
            // No NDK code in this app; splits are driven by the WireGuard
            // tunnel AAR's bundled JNI libraries.
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }

    // Per-ABI output naming only. versionCode offsets are applied through the
    // modern androidComponents API below (BaseVariantOutputImpl.versionCodeOverride
    // was removed in AGP 8.x; the old applicationVariants block no longer compiles).
    applicationVariants.all {
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val abi = output.filters.firstOrNull { it.filterType == "ABI" }?.identifier
            val vn = (project.findProperty("versionName") as String?)?.takeIf { it.isNotBlank() }
                ?: versionName
            output.outputFileName = when (abi) {
                null -> "dVPN-Android_${vn}_universal.apk"
                else -> "dVPN-Android_${vn}_$abi.apk"
            }
        }
    }

    signingConfigs {
        // Release signing comes exclusively from environment variables set
        // by CI (decoded from GitHub Secrets). Nothing secret is ever read
        // from — or written to — the repository. When the variables are
        // absent (local dev), release builds fall back to the debug key so
        // `assembleRelease` keeps working.
        create("release") {
            val ksPath = System.getenv("SIGN_KEYSTORE_PATH")
            val ksPassword = System.getenv("SIGN_KEYSTORE_PASSWORD")
            val keyAlias = System.getenv("SIGN_KEY_ALIAS")
            val keyPassword = System.getenv("SIGN_KEY_PASSWORD")
            if (ksPath != null && ksPassword != null && keyAlias != null && keyPassword != null) {
                storeFile = file(ksPath)
                storePassword = ksPassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Sign with the CI keystore when present; otherwise keep local
            // debug-key builds possible (clearly an unsigned-grade build).
            signingConfig = if (System.getenv("SIGN_KEYSTORE_PATH") != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

// ---------------------------------------------------------------------------
// Modern per-output versioning (public AGP API): distinct versionCodes per
// ABI so store uploads never collide, and the release versionName injected
// via -PversionName=<tag> by CI.
// ---------------------------------------------------------------------------
androidComponents {
    onVariants { variant ->
        val ciVersionName = (project.findProperty("versionName") as String?)
            ?.takeIf { it.isNotBlank() }
        if (ciVersionName != null) {
            variant.outputs.forEach { output ->
                output.versionName.set(ciVersionName)
            }
        }
        variant.outputs.forEach { output ->
            val abi = output.filters.firstOrNull {
                it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI
            }?.identifier
            val offset = when (abi) {
                "armeabi-v7a" -> 1_000_000
                "arm64-v8a" -> 2_000_000
                "x86" -> 3_000_000
                "x86_64" -> 4_000_000
                else -> 0 // universal
            }
            if (offset > 0) {
                output.versionCode.set(1 + offset)
            }
        }
    }
}

dependencies {
    implementation(project(":core:solana"))
    implementation(project(":core:sentinel"))
    implementation(project(":core:vpn"))
    implementation(project(":core:wallet"))

    implementation(libs.android.core.ktx)
    implementation(libs.android.appcompat)
    implementation(platform(libs.compose.bom))
    implementation(libs.bundles.compose)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.datastore.preferences)
    // AppModule provides an OkHttpClient binding (generic connectivity probes).
    implementation(libs.okhttp)
    // WireGuard X25519 keypair generation in SessionOrchestrator.
    implementation(libs.wireguard.tunnel)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    // Robolectric's runtime "android-all" fetch hits Maven Central directly
    // and dies on transient 429s in CI; pinning the jar as a dependency lets
    // Gradle download it once (cached, retried) instead. Version matches
    // robolectric.properties sdk=34 (Android 14).
    testRuntimeOnly(libs.robolectric.android.all)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.rules)
    testImplementation(libs.hilt.android)
    kspTest(libs.hilt.compiler)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.hilt.android)
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)
}
