import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val coreLock = providers.fileContents(layout.projectDirectory.file("../core-lock.properties")).asText.map { lock ->
    Properties().apply { lock.reader().use(::load) }
}.get()
fun lockedCore(key: String, format: Regex): String = coreLock.getProperty(key).also { value ->
    require(value != null && value.matches(format)) { "Invalid $key in core-lock.properties" }
}
val mihomoCommit = lockedCore("mihomo.commit", Regex("[0-9a-f]{40}"))
val cmfaVersion = lockedCore("cmfa.version", Regex("[0-9]+(?:\\.[0-9]+)+"))

val isolatedDeviceTest = providers.gradleProperty("weaveDeviceTest").orNull == "true"
val selfOnlyDeviceTest = isolatedDeviceTest && providers.gradleProperty("weaveSelfOnly").orNull == "true"
val rustSubscriptionArchives = providers.gradleProperty("weaveRustSubscriptionArchives").orNull

val rustQrLibraries = providers.gradleProperty("weaveRustQrLibraries").orNull

android {
    if (rustQrLibraries != null) {
        sourceSets.getByName("main").jniLibs.srcDir(rootProject.file(rustQrLibraries))
    }
    namespace = "io.weave.client"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.weave.client.next"
        minSdk = 26
        targetSdk = 36
        // New install identity: never presented as an in-place update to io.weave.client.
        versionCode = 178
        versionName = "0.8.10"

        buildConfigField("String", "BUNDLED_MIHOMO_COMMIT", "\"$mihomoCommit\"")
        buildConfigField("String", "BUNDLED_CMFA_VERSION", "\"$cmfaVersion\"")
        buildConfigField("boolean", "WEAVE_RUST_SUBSCRIPTION", (rustSubscriptionArchives != null).toString())

        buildConfigField("boolean", "SELF_ONLY_TEST", "false")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true

        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
                arguments += "-DWEAVE_CORE_REVISION=${mihomoCommit.take(7)}"
                if (rustSubscriptionArchives != null) {
                    arguments += "-DWEAVE_RUST_SUBSCRIPTION_ARCHIVES=${rootProject.file(rustSubscriptionArchives).absolutePath}"
                }
            }
        }
    }

    // Production signing comes only from the environment or ~/.gradle/gradle.properties, never
    // from this repository. Without it, assembleRelease produces unsigned APKs.
    val releaseKeystore = providers.gradleProperty("weaveReleaseKeystore")
        .orElse(providers.environmentVariable("WEAVE_RELEASE_KEYSTORE"))
        .orNull
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.gradleProperty("weaveReleaseStorePassword")
                    .orElse(providers.environmentVariable("WEAVE_RELEASE_STORE_PASSWORD")).get()
                keyAlias = providers.gradleProperty("weaveReleaseKeyAlias")
                    .orElse(providers.environmentVariable("WEAVE_RELEASE_KEY_ALIAS")).get()
                keyPassword = providers.gradleProperty("weaveReleaseKeyPassword")
                    .orElse(providers.environmentVariable("WEAVE_RELEASE_KEY_PASSWORD")).get()
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (isolatedDeviceTest) {
                applicationIdSuffix = if (selfOnlyDeviceTest) ".pixel.acceptance" else ".acceptance"
                buildConfigField("boolean", "SELF_ONLY_TEST", selfOnlyDeviceTest.toString())
                versionNameSuffix = "-device-test"
            }
        }
        release {
            isDebuggable = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // A locally installable, optimized build for device profiling. It has the same R8 and
        // resource-shrinking settings as release, but uses the debug certificate so it can be
        // installed over the development APK without requiring a signing key in this repository.
        create("localOptimized") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += listOf("release")
            // Installs over the device-test build and keeps its data, to measure a filled profile.
            if (isolatedDeviceTest) applicationIdSuffix = ".acceptance"
        }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    sourceSets.getByName("test").resources.srcDir(rootProject.file("tests/fixtures"))
    // Preview fixtures only: unfinished app-local catalogs are never shipped in a production APK.
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("translations/android"))
    if (selfOnlyDeviceTest) {
        // The owner may already have a picker fixture installed under the ordinary acceptance authority.
        sourceSets.getByName("androidTest").manifest.srcFile("src/deviceTest/AndroidManifest.xml")
    }
    if (isolatedDeviceTest) {
        // Separate UID, preferences and Keystore from the owner's installed client.
        sourceSets.getByName("debug").res.srcDir("src/deviceTest/res")
    }

    androidResources {
        // Runtime caches are not distribution assets, even if a local core test created one.
        ignoreAssetsPattern = "${ignoreAssetsPattern.orEmpty()}:cache.db"
        // Libraries bring about eighty languages; keep the ones that the app itself offers.
        localeFilters += listOf("en", "zh-rCN", "zh-rTW", "ja", "ko", "es", "fr", "de", "ru", "ar", "hi")
    }

    ndkVersion = "29.0.14206865"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            val configuredAbis = if (
                providers.gradleProperty("weaveArm64Only").orNull == "true"
            ) {
                listOf("arm64-v8a")
            } else {
                listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            }
            include(*configuredAbis.toTypedArray())
            // A universal APK would bundle all four native cores (~230 MB). Publish
            // the matching ABI split instead; Android Studio/Play can select it. GitHub
            // maintainers can pass -PweaveArm64Only=true for a phone-only artifact.
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Keep release APKs reproducible from source: no Google-encrypted dependency blob in the
    // signing block (it cannot be rebuilt by third parties such as F-Droid).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        // The pinned Go/Mihomo core is highly compressible (~47 MB -> ~17 MB on arm64). Let the
        // package manager extract it at install time: GitHub APKs stay small and OEM linkers get
        // ordinary filesystem libraries instead of relying on direct APK mmap support.
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Kotlin reflection metadata and the messages of a certificate reviewer that R8 removes.
        resources.excludes += "**/*.kotlin_builtins"
        resources.excludes += "/org/bouncycastle/x509/CertPathReviewerMessages*.properties"
    }
}

// The unshrunk debug DEX is large. Map it directly in both app processes so cold
// launches and service bindings do not repeatedly decompress it. Keep release APKs compact.
androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    variant.packaging.dex.useLegacyPackaging.set(false)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.00"))
    // Keep the existing AndroidX runtime versions; SDK 37 is needed by the HTTPS client.
    implementation("androidx.core:core:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.google.zxing:core:3.5.4")
    // On-device live QR preview/analysis. No image capture, cloud decoder or downloaded model.
    implementation("androidx.camera:camera-camera2:1.5.3")
    implementation("androidx.camera:camera-lifecycle:1.5.3")
    implementation("androidx.camera:camera-view:1.5.3")
    // Safe YAML data parsing for nested Clash providers; never construct arbitrary Java objects.
    implementation("org.yaml:snakeyaml:2.5")
    // A validated DNS implementation supplies the exact addresses used by the HTTPS socket.
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    // Starts the hotspot helper with the shell's permissions after the user allows it in Shizuku.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Verify APK bytes independently; PackageManager archive parsing does not verify them.
    implementation("com.android.tools.build:apksig:9.2.0")
    // RFC 8032 policy verification must work even when Android provides no Ed25519 JCA services.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")

    androidTestImplementation(platform("androidx.compose:compose-bom:2026.06.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestRuntimeOnly("androidx.test.espresso:espresso-core:3.7.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
}

dependencyLocking {
    lockAllConfigurations()
}
