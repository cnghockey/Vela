import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.baselineprofile)
}

// android.util.Log and friends THROW "not mocked" in a JVM unit test otherwise, which turns a
// logging line inside a runCatching into a mysterious failure of the thing being tested (cost an
// afternoon on the delta applier). Same setting :core has had for the obf engine's logging.
android.testOptions.unitTests.isReturnDefaultValues = true

dependencies {
    testImplementation(libs.junit) // app-module unit tests (SearchGatesTest, DiagScrubTest)
    // Android's org.json is a STUB on the unit-test classpath: every method throws "not mocked",
    // so code that parses JSON (the delta patch header) cannot be tested without a real one.
    testImplementation("org.json:json:20260719")
}

android {
    namespace = "app.vela"
    compileSdk { version = release(37) { minorApiLevel = 2 } } // 37.2: what tor-android asks for

    defaultConfig {
        // `-PappId=<id>` builds the app under another package name: the Android Auto ownership
        // experiment (2026-09-22, ROADMAP "A Google Play listing") sideloads Vela under the id of
        // an app the account once installed from Play, to learn whether Android Auto's check is
        // Play's library record alone or also the signing certificate. Never a shipped path.
        applicationId = (project.findProperty("appId") as String?)?.takeIf { it.isNotBlank() } ?: "app.vela"
        minSdk = 26
        targetSdk = 35
        // Overridable from CI: -PappVersionCode / -PappVersionName (ci.yml derives them from the
        // run number: 0.5.<run> / (2000+run)*10 since 2026-09-23 (0.4.<run> until 2026-10-08), the last digit being the chip
        // type in a per-chip build, see `splits` below). Defaults are local/dev only.
        versionCode = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("appVersionName") as String?) ?: "0.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // MapTiler key injected from the CI secret (-PmaptilerKey); empty for
        // local builds, in which case the app falls back to the keyless
        // OpenFreeMap basemap. Never stored in the repo.
        buildConfigField(
            "String",
            "MAPTILER_KEY",
            "\"${(project.findProperty("maptilerKey") as String?) ?: ""}\"",
        )

        // Obf region catalog (issue #214): the one offline-routing catalog since the GraphHopper
        // graphs were retired (2026-09-15). Override for
        // local testing with -PobfManifestUrl=http://127.0.0.1:8099/obf-manifest.json (adb reverse).
        buildConfigField(
            "String",
            "OBF_MANIFEST_URL",
            "\"${(project.findProperty("obfManifestUrl") as String?)
                ?: ""}\"",
        )
        // Open building-footprint overlay (Microsoft, ODbL) PMTiles catalog — same override pattern
        // (-PoverlayManifestUrl=http://127.0.0.1:8099/... for local testing via `adb reverse`).
        buildConfigField(
            "String",
            "OVERLAY_MANIFEST_URL",
            "\"${(project.findProperty("overlayManifestUrl") as String?)
                ?: ""}\"",
        )
        // Posted speed-limit overlay (OSM maxspeed, ODbL) PMTiles catalog — the "Speed B" online source that
        // shows a limit WITHOUT the offline routing graph. Same override pattern (-PmaxspeedManifestUrl=…).
        buildConfigField(
            "String",
            "MAXSPEED_MANIFEST_URL",
            "\"${(project.findProperty("maxspeedManifestUrl") as String?)
                ?: ""}\"",
        )
        // Open house-number (address-point) overlay (OpenAddresses) PMTiles catalog — same override pattern
        // (-PaddressManifestUrl=…). Rendered as a SymbolLayer of house numbers where OSM lacks addr:housenumber.
        buildConfigField(
            "String",
            "ADDRESS_MANIFEST_URL",
            "\"${(project.findProperty("addressManifestUrl") as String?)
                ?: ""}\"",
        )
        // Open-data PLACES layer (Overture Places baked to PMTiles, tools/build-places-region.sh) catalog,
        // same override pattern (-PplacesManifestUrl=…). Drawn like the Google ambient dots; Google is asked on tap.
        buildConfigField(
            "String",
            "PLACES_MANIFEST_URL",
            "\"${(project.findProperty("placesManifestUrl") as String?)
                ?: ""}\"",
        )
        // GRID CELLS (SPEC 7.6): half-degree pieces of a region, obf + pack + places slice per cell,
        // pulled by the area picker; same override pattern (-PcellsManifestUrl=...).
        buildConfigField(
            "String",
            "CELLS_MANIFEST_URL",
            "\"${(project.findProperty("cellsManifestUrl") as String?)
                ?: ""}\"",
        )
        // Offline BASEMAP tiles (planetiler bakes of the Geofabrik extracts in the OpenMapTiles schema,
        // .github/workflows/basemap-tiles.yml) catalog, same override pattern (-PbasemapManifestUrl=...).
        // An installed archive replaces the style's tile source where it covers the view.
        buildConfigField(
            "String",
            "BASEMAP_MANIFEST_URL",
            "\"${(project.findProperty("basemapManifestUrl") as String?)
                ?: ""}\"",
        )
        // The GLOBAL low-zoom basemap (`world-lowzoom.yml`): the whole planet's coastlines, water,
        // boundaries and place labels at z0-7, about 11 MB, pulled alongside the first offline
        // download so losing the network away from a saved region is a coarse map and not an empty
        // screen. Same override pattern (-PworldBasemapUrl=...).
        buildConfigField(
            "String",
            "WORLD_BASEMAP_URL",
            "\"${(project.findProperty("worldBasemapUrl") as String?)
                ?: ""}\"",
        )
        // Offline PLACE packs (whole-region POI/address SQLite, pulled with a routing-region download so a
        // state is searchable offline) — same override pattern (-PpoiPackManifestUrl=… via `adb reverse`).
        buildConfigField(
            "String",
            "POI_PACK_MANIFEST_URL",
            "\"${(project.findProperty("poiPackManifestUrl") as String?)
                ?: ""}\"",
        )
        // ALPR/Flock surveillance-camera dataset (DeFlock/OSM). A bundled floor ships in assets/, and the
        // app refreshes from this hosted manifest so camera data updates WITHOUT an app release (weekly CI
        // cron re-bakes + re-hosts). Same override pattern (-PflockManifestUrl=… via `adb reverse`).
        buildConfigField(
            "String",
            "FLOCK_MANIFEST_URL",
            "\"${(project.findProperty("flockManifestUrl") as String?)
                ?: ""}\"",
        )
        // Per-region road features (lights, stop signs, crossings, humps, speed cameras) baked on CI
        // from Geofabrik extracts and hosted on the `road-features` release; the app downloads the
        // file for the region it is in instead of querying Overpass (issue #304). Same override
        // pattern (-ProadFeaturesManifestUrl=… via `adb reverse`).
        buildConfigField(
            "String",
            "ROAD_FEATURES_MANIFEST_URL",
            "\"${(project.findProperty("roadFeaturesManifestUrl") as String?)
                ?: ""}\"",
        )
        // Self-hosted map-font glyphs (Roboto composited over Noto; see ui/map/MapFonts) served
        // from the repo's GitHub Pages — same override pattern (-PmapFontsUrl=http://127.0.0.1:8099
        // via `adb reverse` against a local `python3 -m http.server` on the glyph directory).
        buildConfigField(
            "String",
            "MAP_FONTS_URL",
            "\"${(project.findProperty("mapFontsUrl") as String?)
                ?: ""}\"",
        )
    }

    // Real release signing comes from CI env vars; local dev falls back to the
    // debug keystore so `adb install` still works.
    //   VELA_KEYSTORE_PATH / VELA_KEYSTORE_PASSWORD / VELA_KEY_ALIAS (=vela)
    signingConfigs {
        create("releaseFromEnv") {
            val path = System.getenv("VELA_KEYSTORE_PATH")
            if (!path.isNullOrBlank() && File(path).exists()) {
                storeFile = File(path)
                storePassword = System.getenv("VELA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VELA_KEY_ALIAS") ?: "vela"
                keyPassword = System.getenv("VELA_KEYSTORE_PASSWORD")
            }
        }
    }

    // One APK per chip type (2026-09-23, `-PabiSplits`, turned on in CI by the ABI_SPLITS repo
    // variable). Each output adds its chip's digit to the versionCode (ApkChoice.TAGS order:
    // armv7 1, arm64 2, x86 3, x86_64 4; the all-in-one APK keeps 0), so the F-Droid repo sees
    // distinct codes and moving from the all-in-one APK to a chip APK of the same build is an
    // upgrade. Without the flag the build is the single all-in-one APK, as before.
    splits {
        abi {
            isEnable = project.hasProperty("abiSplits")
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    buildTypes {
        release {
            // Always ship release: R8 here is what keeps map scroll/nav smooth
            // (debug builds visibly lag).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val envSigning = signingConfigs.getByName("releaseFromEnv")
            signingConfig = if (envSigning.storeFile?.exists() == true) {
                envSigning
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
        // IMapVoice, the car app's interface for taking Vela's voice (car/CarVoiceHandoff).
        aidl = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // The OsmAnd router jar is a desktop artifact and brings desktop payload with it. Three
            // parts can never run or be read on a phone, about 35 MB of the APK together:
            //  - osmand-*.lib, a native library for x86-64 Linux. It is a jar resource at the APK
            //    root, so the ABI filters (which only govern jniLibs) never see it.
            //  - net/osmand/map/regions.ocbf, the world-regions index for OsmAnd's missing-maps
            //    suggestion. ObfRouteEngine never loads it: it pins OsmandRegions(false) and turns
            //    CALCULATE_MISSING_MAPS off.
            //  - net/osmand/render/** resources, OsmAnd's own map renderer styles. Vela draws with
            //    MapLibre. (Only resources are excluded here; classes in that package still dex.)
            // Keep net/osmand/router/** (routing.xml: the profiles and the avoid parameters) and
            // net/osmand/osm/** (the type tables the obf readers parse against).
            excludes += "/osmand-*.lib"
            excludes += "/net/osmand/map/regions.ocbf"
            excludes += "/net/osmand/render/**"
        }
        // The neural-TTS runtime (ONNX Runtime + sherpa-onnx, from the vendored AAR) ships its .so
        // for all 4 ABIs; Vela targets arm64 phones, so drop the other ABIs' copies — they'd add
        // ~65 MB for no device we support. MapLibre and other libs stay multi-ABI (untouched).
        jniLibs {
            excludes += listOf(
                "**/armeabi-v7a/libonnxruntime.so", "**/armeabi-v7a/libsherpa-onnx*.so",
                "**/x86/libonnxruntime.so", "**/x86/libsherpa-onnx*.so",
                "**/x86_64/libonnxruntime.so", "**/x86_64/libsherpa-onnx*.so",
            )
            // The all-in-one APK carries Cronet for ARM only (2026-09-23): x86 emulators and
            // Chromebooks still install and run it, and their Google requests stay on OkHttp
            // (CronetHolder fails to load the library and GoogleTransport falls back). Saves
            // ~14 MB. A per-chip build keeps it: there the x86 APKs carry their own Cronet.
            if (!project.hasProperty("abiSplits")) {
                excludes += listOf("**/x86/libcronet*.so", "**/x86_64/libcronet*.so")
                excludes += "**/x86_64/libtor.so" // the same for Tor; its setting is not shown there
            }
            // The zap wallet runs on arm64 phones only (ZapWallet.supported): the library is about
            // 18 MB for each chip. Other phones keep the zaps paid by a connected wallet.
            excludes += listOf("**/armeabi-v7a/libcdk_ffi_kotlin.so", "**/x86/libcdk_ffi_kotlin.so", "**/x86_64/libcdk_ffi_kotlin.so")
        }
    }
}

dependencies {
    // Two libraries that arrive through others (commons-compress, the car app library) at
    // versions with published advisories; nothing here calls the affected code, the newer
    // versions just clear them. Dependabot's alerts are where these come from.
    constraints {
        implementation("org.apache.commons:commons-lang3:3.21.0")
        implementation("com.google.guava:guava:33.7.2-android")
    }
    // Bakes the committed baseline profile into the APK and AOT-compiles it at install time -
    // the fix for sideloaded nightlies running interpreter-cold until overnight dexopt.
    implementation(libs.androidx.profileinstaller)
    "baselineProfile"(project(":baselineprofile"))

    implementation(project(":core"))

    // sherpa-onnx: in-process neural TTS runtime (runs the downloaded Kokoro model). Vendored AAR
    // (no official Maven artifact; the JitPack coordinate doesn't resolve). Lives in :app because a
    // library module can't consume a local .aar — KokoroSynth sits in :app and bridges into :core's
    // VoiceGuide via an interface. Native .so are arm64-only in the package (see packaging{}).
    implementation(files("libs/sherpa-onnx-1.13.3.aar"))
    // Extracts the Kokoro model's .tar.bz2 at download time (Android has no built-in bzip2/tar).
    implementation("org.apache.commons:commons-compress:1.28.0")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.webkit)
    // Cronet, Chromium's own network stack, for Google-host requests (app/net/CronetTransport,
    // calibration `useCronet`) and the WebView proxy (`webProxy`). Chromium's OWN prebuilt Release
    // build for the Chrome for Android version in gradle.properties `vela.cronetVersion`, packed into
    // one AAR by scripts/build-cronet-aar.sh (gitignored; CI fetches it from the `cronet-runtime`
    // infra release). Chromium license (BSD) plus third-party licenses, LICENSE inside the AAR.
    // Maven's cronet-embedded stopped at 143 while Vela claims a current Chrome. Its protobuf is
    // shaded inside (org.chromium.net.internal), so nothing clashes with OsmAnd's.
    val cronetVersion = providers.gradleProperty("vela.cronetVersion").get()
    implementation(files("libs/cronet-$cronetVersion.aar"))
    // Tor, run inside the app for "Hide my internet address from Google" (net/TorLink): the Tor
    // Project's own code, packed for Android by the Guardian Project. BSD license (assets/licenses).
    implementation("info.guardianproject:tor-android:0.4.9.18.1")
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.splashscreen)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    implementation(libs.coil.compose)

    // The built-in zap wallet (wallet/CashuWallet): the Cashu Development Kit, MIT. It calls its
    // Rust library through JNA, which the desktop jar provides in unit tests.
    implementation("org.cashudevkit:cdk-android:0.18.8")
    testRuntimeOnly("net.java.dev.jna:jna:5.17.0")
    // Draws the QR code of an invoice that adds sats to it.
    implementation("com.google.zxing:core:3.5.4")

    // MapLibre Native — the renderer. Only the app module touches it; :core
    // stays UI-agnostic.
    implementation(libs.maplibre.android)
    implementation(libs.androidx.car.app) // Android Auto (projection): templates + car surface
    implementation(libs.androidx.car.app.projected) // projected host connector (phone → car)

    debugImplementation(libs.androidx.compose.ui.tooling)
}

// On-demand harnesses need their -D properties in the test JVM; Gradle does not forward them
// (the same trap core/build.gradle.kts documents for velaTrip).
tasks.withType<Test>().configureEach {
    listOf("velaPmtiles", "velaLat", "velaLng", "velaArchive", "velaArchiveUrl", "velaPatch", "velaFingerprint", "velaDuck", "velaLayerDump", "velaBasemaps", "velaCdkLib").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
}

// The chip digit on each per-chip APK's versionCode (see `splits` in android {}).
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier ?: return@forEach
            val digit = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64").indexOf(abi) + 1
            val base = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1
            output.versionCode.set(base + digit)
        }
    }
}

// NavSTR (this fork's name). The words come from main/res, so upstream's text merges with no conflict: at build time every
// string that says "Vela" is written again with "NavSTR", in all languages, and the copy wins over the original.
// app/src/navstr/res holds NavSTR's own words (the name, About, the donation page) and wins over both.
//
// KEEP: what really is Vela's keeps Vela's name. The donation goes to Vela's author; the place data, the voices, the map look and
// the GitHub page are Vela's work. ⛔ Do not empty this list: the app would then ask for money in the wrong name.
abstract class NavstrStrings : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val main: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val own: DirectoryProperty
    @get:Input abstract val keep: ListProperty<String>
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun write() {
        val entry = Regex("""<(string|plurals|string-array) name="([^"]+)"[^>]*>.*?</\1>""", RegexOption.DOT_MATCHES_ALL)
        val comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        fun entries(f: File) = if (f.isFile) entry.findAll(f.readText().replace(comment, "")).associate { it.groupValues[2] to it.value } else emptyMap()
        val kept = keep.get().map { Regex(it) }
        val root = out.get().asFile.apply { deleteRecursively() }
        // The credit to Vela stands in every language: in English where NavSTR has no words of its own.
        val credit = entries(File(own.get().asFile, "values/strings.xml")).filterKeys { it == "settings_about_hint" }
        var renamed = 0
        main.get().asFile.listFiles().orEmpty().filter { it.name.startsWith("values") }.sortedBy { it.name }.forEach { dir ->
            val old = entries(File(dir, "strings.xml"))
            val mine = credit.filterKeys { it in old } + entries(File(own.get().asFile, "${dir.name}/strings.xml"))
            val new = old
                .filter { (name, text) -> name !in mine && "Vela" in text && kept.none { it.matches(name) } }
                .mapValues { (_, text) -> text.replace("Vela Maps", "NavSTR").replace(Regex("""Vela(?=s?(?!\p{IsLatin}))"""), "NavSTR") } // "Velas": German, Swedish; no space after it: Japanese
            if (mine.isEmpty() && new.isEmpty()) return@forEach
            renamed += new.size
            File(root, dir.name).mkdirs()
            File(root, "${dir.name}/navstr.xml").writeText(
                (listOf("<?xml version=\"1.0\" encoding=\"utf-8\"?>", "<resources>") + mine.values + new.values + "</resources>").joinToString("\n") + "\n",
            )
        }
        if (renamed < 100) throw GradleException("NavSTR: only $renamed strings renamed, upstream's string files have moved")
        logger.lifecycle("NavSTR: $renamed strings renamed")
    }
}
val navstrStrings = tasks.register<NavstrStrings>("navstrStrings") {
    main.set(layout.projectDirectory.dir("src/main/res"))
    own.set(layout.projectDirectory.dir("src/navstr/res"))
    keep.set(
        listOf(
            ".*donate.*", "settings_support_.*", "settings_project_github_button", "car_alt_gearslip",
            ".*voice_vela.*", ".*vela_voice.*", "settings_voice_(test_hint|install_vela|remove_body|volume_hint|search_.*)", "settings_browse_voices_hint",
            "map_voice_.*", "root_voice_.*", "mapvm_asr_ready", "map_asr_.*",
            "settings_places_source_.*", "settings_places_lookup_hint", "settings_offline_places_with_downloads_hint", "settings_google_free_hint",
            "settings_map_look_.*", "settings_map_colors_hint", "settings_route_picker_hint",
        ),
    )
}
androidComponents {
    onVariants { it.sources.res?.addGeneratedSourceDirectory(navstrStrings, NavstrStrings::out) }
}
