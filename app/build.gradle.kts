import com.android.build.api.variant.ApplicationVariant
import java.time.Duration
import java.util.Properties
import java.io.File
import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    kotlin("plugin.serialization") version "2.4.0"
    kotlin("plugin.compose") version "2.4.0"
}

android {
    // M3E (2026-12-09): Compose 1.13.0 / material3 1.5.0 require compileSdk 37.1
    // (checkDebugAarMetadata fails otherwise); AGP 9.1.1 supports the minorApiLevel DSL.
    // targetSdk stays 37.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    // fork: release signing from environment (CI secrets) or a git-ignored keystore.properties at the repository
    // root (storeFile, storePassword, keyAlias, keyPassword), skipped when not configured
    val keystoreProps = Properties().apply {
        rootProject.file("keystore.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
    }
    fun signingValue(env: String, prop: String): String? = System.getenv(env) ?: keystoreProps.getProperty(prop)
    val releaseKeystore = signingValue("SIGNING_KEYSTORE_FILE", "storeFile")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = signingValue("SIGNING_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = signingValue("SIGNING_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("SIGNING_KEY_PASSWORD", "keyPassword")
            }
        }
        // 鯨魚鍵盤 v1.0.8-7: pinned disposable TEST keystore (app/test-signing.jks).
        // Every CI runner used to generate its own throwaway debug keystore, so
        // each release had a different signature and upgrading from an older build
        // forced a reinstall. This committed test keystore (NOT the release key;
        // the release keystore stays out of the repo) makes every debug build share
        // one signature from v1.0.8 on. Passwords are disposable test values; CI
        // needs no secret to build. Certificate SHA-256 is asserted in CI
        // (build-debug-apk.yml); update it there if this keystore is ever replaced.
        create("testSigning") {
            storeFile = file("test-signing.jks")
            storePassword = "tuxun-test"
            keyAlias = "tuxun-test"
            keyPassword = "tuxun-test"
        }
    }

    defaultConfig {
        applicationId = "com.tuxun.keyboard" // 鯨魚鍵盤 v1.0.0, installs next to stock LatinIME / upstream HeliBoard
        // M3E (2026-12-09): material3 1.5.0's material3-ripple library declares minSdk 24;
        // manifest merger refuses minSdk 21 (CI run 48118430276). Raised to 24 — drops
        // Android 5.0-7.0 (API 21-23); the user's Meizu 20 is Android 16, unaffected.
        minSdk = 24
        targetSdk = 37
        versionCode = 10047
        versionName = "1.0.47"
        // 鯨魚鍵盤 v1.0.2 opt: only ship UI strings for English + Chinese. The app's
        // supported languages are zh/en (design card v1.0.0 §7); the other ~110 locale
        // string sets only bloat resources.arsc (3.2 MB, stored uncompressed). Other
        // languages fall back to the English strings, as before for missing keys.
        resourceConfigurations += setOf("en", "zh", "zh-rCN", "zh-rTW")
        // 鯨魚鍵盤 v1.0.1: delivery is arm64-only (user decision, v1.0.0), and the
        // Sherpa-ONNX AAR is only packaged for arm64-v8a — the other ABIs would
        // only bloat the APK with native code no shipped device runs.
        ndk {
            abiFilters.clear()
            // 鯨魚鍵盤 v1.0.45: -PvoiceTestX86 adds x86_64 for the emulator
            // voice e2e test only (the test APK runs on an x86_64 emulator);
            // shipping builds stay arm64-v8a — the voice-e2e workflow is the
            // only caller that passes the property.
            abiFilters.addAll(listOf("arm64-v8a") +
                if (project.hasProperty("voiceTestX86")) listOf("x86_64") else emptyList())
        }
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }

    buildTypes {
        release {
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = false
            isDebuggable = false
            isJniDebuggable = false
        }
        create("nouserlib") { // same as release, but does not allow the user to provide a library
            isMinifyEnabled = true
            isShrinkResources = false
            isDebuggable = false
            isJniDebuggable = false
        }
        debug {
            // v1.0.8-7: pin the committed test keystore (see signingConfigs
            // "testSigning") so every CI debug build shares one signature.
            signingConfig = signingConfigs.getByName("testSigning")
            // "normal" debug has minify for smaller APK to fit the GitHub 25 MB limit when zipped
            // and for better performance in case users want to install a debug APK
            isMinifyEnabled = true
            // v1.0.2 opt: also strip unused resources. Resources that are only
            // reached through Resources.getIdentifier() with runtime-built names
            // (label_*/layout_*/theme_name_*/style_name_*/popup_keys_* strings and
            // the bare toolbar-key names) are protected by res/values/keep.xml —
            // without it the shrinker would silently delete them.
            isShrinkResources = true
            isJniDebuggable = false
            applicationIdSuffix = ".debug"
        }
        create("fast") { // fork: optimized like release, but debug-signed with the debug app id, so it updates a debug install
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".debug"
            matchingFallbacks += listOf("release")
        }
        create("runTests") { // build variant for running tests on CI that skips tests known to fail
            isMinifyEnabled = false
            isJniDebuggable = false
            // 鯨魚鍵盤 v1.0.45: connected (instrumented) tests need the
            // variant debuggable and signed; runTests is CI-only and never
            // shipped, so this does not touch debug / release. The debug
            // signing config is the AGP auto-generated one — app and test
            // APKs share it, which is what instrumentation requires.
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
        create("debugNoMinify") { // for faster builds in IDE
            isDebuggable = true
            isMinifyEnabled = false
            isJniDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".debug"
            //isDefault = true // would be nice as default, but breaks unit test handling in Android Studio
        }

        androidComponents.onVariants { variant: ApplicationVariant ->
            // fork: provider authorities derived from the applicationId so variants / upstream never clash
            val appId = variant.applicationId.get()
            variant.resValues.put(variant.makeResValueKey("string", "clipboard_provider_authority"),
                com.android.build.api.variant.ResValue("$appId.clipprovider"))
            variant.resValues.put(variant.makeResValueKey("string", "gesture_data_provider_authority"),
                com.android.build.api.variant.ResValue("$appId.provider"))
            variant.resValues.put(variant.makeResValueKey("string", "emoji_kitchen_provider_authority"),
                com.android.build.api.variant.ResValue("$appId.emojikitchen"))
            if (variant.buildType == "debug") {
                // v1.0.2 opt: only package the dictionaries the app actually ships
                // for — Chinese is in assets/chinese, English here. The other 16
                // language dicts cost ~12 MB compressed and their subtypes are not
                // enabled by default (design card v1.0.0 §7: delete in batches when
                // slimming). The files stay in the repo; a user who enables one of
                // these languages can still download its dictionary at runtime
                // (dictionaries_in_dict_repo.txt) — a missing asset dict simply
                // means no suggestions for that locale, it does not crash
                // (DictionaryFactory skips dicts it cannot find).
                variant.androidResources.ignoreAssetsPatterns = listOf(
                    "main_bg.dict", "main_bn.dict", "main_de.dict", "main_el.dict",
                    "main_es.dict", "main_fr.dict", "main_hu.dict", "main_it.dict",
                    "main_nl.dict", "main_pl.dict", "main_pt-BR.dict", "main_pt-PT.dict",
                    "main_ro.dict", "main_ru.dict", "main_sv.dict", "main_tr.dict",
                )
                variant.proguardFiles = emptyList()
                //noinspection ProguardAndroidTxtUsage we intentionally use the "normal" file here
                variant.proguardFiles.add(project.layout.buildDirectory.file(project.buildFile.parent + "/dontoptimize.pro"))
                variant.proguardFiles.add(project.layout.buildDirectory.file(project.buildFile.parent + "/proguard-rules.pro"))
            }
            variant.outputs.forEach { output ->
                if (output is com.android.build.api.variant.impl.VariantOutputImpl) {
                    output.outputFileName = "TuxunKeyboard_${defaultConfig.versionName}-${variant.buildType}.apk"
                }
            }
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        resValues = true
        compose = true
    }

    externalNativeBuild {
        ndkBuild {
            path = File("src/main/jni/Android.mk")
        }
    }
    ndkVersion = "28.0.13004108"

    packaging {
        jniLibs {
            // shrinks APK by 3 MB, zipped size unchanged
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    // 鯨魚鍵盤 v1.0.45: the voice e2e connected test reads real wav files
    // from the test APK's assets. The wavs come from the official model
    // tarball (see copyVoiceTestWav below) and live only in the build dir
    // — never in the repo, never in the shipping APK.
    sourceSets {
        getByName("androidTest") {
            assets.srcDirs("build/voice-test-assets")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // see https://github.com/HeliBorg/HeliBoard/issues/477
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // fork: AGP only creates unit test tasks for testBuildType; runTests skips known-failing/network tests
    testBuildType = "runTests"

    // 鯨魚鍵盤 v1.0.0: namespace deliberately stays helium314.keyboard.latin (renaming it would
    // move the R class and touch every import); only the applicationId (install identity) changed.
    namespace = "helium314.keyboard.latin"
    lint {
        abortOnError = true
        // fork: translations come from upstream's Weblate; new fork strings are English-only for now
        disable += "MissingTranslation"
    }
}

// fork: Robolectric downloads its Android framework jar (~150 MB) itself during the first test, without retries or a
// timeout: on CI's flaky network the tests then hung for hours. Gradle fetches it instead (cached, retried, a clear
// error when it fails) and Robolectric runs offline from that copy. The version is the one Robolectric 4.16.1 uses
// for sdk=36 (app/src/test/resources/robolectric.properties); update both together.
val robolectricJars = configurations.create("robolectricJars") { isTransitive = false }
val robolectricDir = layout.buildDirectory.dir("robolectric-jars")
val copyRobolectricJars = tasks.register<Copy>("copyRobolectricJars") {
    from(robolectricJars)
    into(robolectricDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricDir.get().asFile.absolutePath)
    timeout.set(Duration.ofMinutes(25)) // the suite takes about a minute; never hang a CI runner for hours
    testLogging { events("failed") }
}

// 鯨魚鍵盤 v1.0.1: offline voice input runs on Sherpa-ONNX 2.0.1 (Apache-2.0).
// Upstream ships no Maven coordinate for it — the AAR is a GitHub Release asset
// (49,441,341 bytes) — and the GitHub API refuses a 49 MB blob (HTTP 422), so it
// cannot be committed to this repo. Gradle fetches it once (cached, sha256-checked;
// a clear error when it fails), same pattern as the Robolectric jars above.
// The AAR carries all four ABIs; only arm64-v8a is packaged (see abiFilters).
val sherpaAarFile = layout.projectDirectory.file("libs/sherpa-onnx-2.0.1.aar")
val sherpaAarSha256 = "a8d09d1d32f3eb8520482c6d3d43fae674681c5b050385967c70a3c2c9bf0ee7"
val downloadSherpaOnnxAar = tasks.register("downloadSherpaOnnxAar") {
    // Configuration cache cannot serialize this task's action (it closes over
    // build-script state: sherpaAarFile / sherpaAarSha256). Opt this one task
    // out instead of disabling the cache for the whole build — the APK itself
    // builds fine; only storing the cache entry failed (CI round 3).
    notCompatibleWithConfigurationCache("downloads the Sherpa-ONNX AAR at execution time; action references build-script state")
    outputs.file(sherpaAarFile)
    doLast {
        val file = sherpaAarFile.asFile
        fun sha256(f: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) digest.update(buffer, 0, read)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        if (file.exists() && sha256(file) == sherpaAarSha256) return@doLast
        file.parentFile?.mkdirs()
        try {
            URI("https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.1/sherpa-onnx-2.0.1.aar")
                .toURL().openStream().use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
        } catch (e: Exception) {
            file.delete()
            throw org.gradle.api.GradleException(
                "Cannot download the Sherpa-ONNX AAR (offline?): ${e.message}. Download it by hand from " +
                    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.1/sherpa-onnx-2.0.1.aar " +
                    "into app/libs/sherpa-onnx-2.0.1.aar and rebuild."
            )
        }
        if (sha256(file) != sherpaAarSha256) {
            file.delete()
            throw org.gradle.api.GradleException("Sherpa-ONNX AAR checksum mismatch — deleted the bad copy, please rebuild.")
        }
    }
}
tasks.named("preBuild").configure { dependsOn(downloadSherpaOnnxAar) }

// 鯨魚鍵盤 v1.0.8: built-in voice model — Paraformer small Chinese+English
// int8 (sherpa-onnx-paraformer-zh-small-2024-03-09). Same pattern as the
// Sherpa AAR above: the 78 MB tarball cannot be committed (the GitHub API
// refuses blobs that big), so CI downloads it once (cached, sha256-checked)
// and extracts only the two files the app needs into assets/voice-model.
// The model is then copied from assets into the app's private files dir on
// first use (ParaformerVoiceEngine.prepareModelFromAssets).
// License: Apache-2.0 as declared on the original FunASR model card
// (iic/speech_paraformer_asr_nat-zh-cn-16k-common-vocab8358-tensorflow1);
// the tarball itself carries no license file, only a README pointing at its
// ModelScope source — the full chain is in assets/voice-model/NOTICE.txt
// (committed) and on the VoiceModel screen. Tarball sha256 verified
// 2026-12-09 against the official GitHub release asset (77,920,048 bytes).
val paraformerModelDir = layout.projectDirectory.dir("src/main/assets/voice-model")
val paraformerModelFile = paraformerModelDir.asFile.resolve("model.int8.onnx")
val paraformerTokensFile = paraformerModelDir.asFile.resolve("tokens.txt")
val paraformerModelTarball = layout.buildDirectory.file("paraformer-model/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2")
val paraformerModelSha256 = "da92b3db5218c5be53aad53e57d1b6e63e7fc98a0e054fbdd6dbe18e9c6b1450"
// 鯨魚鍵盤 v1.0.45: the tarball's own test wavs (real recorded speech) for
// the voice e2e connected test and the host probe — build dir only, never
// in src/main/assets, never in the shipping APK (see copyVoiceTestWav).
val paraformerTestWavsDir = layout.buildDirectory.dir("paraformer-model/test_wavs")
val downloadParaformerModel = tasks.register("downloadParaformerModel") {
    // Same configuration-cache opt-out as downloadSherpaOnnxAar: the action
    // closes over build-script state.
    notCompatibleWithConfigurationCache("downloads and extracts the Paraformer model at execution time; action references build-script state")
    // Declare the two files (not the whole dir: NOTICE.txt lives in the same
    // dir, is committed, and must never be treated as a task output).
    outputs.files(paraformerModelFile, paraformerTokensFile)
    outputs.dir(paraformerTestWavsDir)
    doLast {
        val modelFile = paraformerModelFile
        val tokensFile = paraformerTokensFile
        fun sha256(f: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) digest.update(buffer, 0, read)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        // Ensures the downloaded tarball (downloads + sha256-checks only
        // when missing or corrupt); shared by the model part and the test
        // wav part below, so a warm checkout (model files present, build
        // dir wiped) does not re-download when nothing is missing.
        fun ensureTarball(): File {
            val tarball = paraformerModelTarball.get().asFile
            if (!tarball.isFile || sha256(tarball) != paraformerModelSha256) {
                tarball.parentFile?.mkdirs()
                try {
                    URI("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2")
                        .toURL().openStream().use { input ->
                            tarball.outputStream().use { output -> input.copyTo(output) }
                        }
                } catch (e: Exception) {
                    tarball.delete()
                    throw org.gradle.api.GradleException(
                        "Cannot download the Paraformer voice model (offline?): ${e.message}. Download it by hand from " +
                            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2 " +
                            "and extract model.int8.onnx + tokens.txt into app/src/main/assets/voice-model/, then rebuild."
                    )
                }
                if (sha256(tarball) != paraformerModelSha256) {
                    tarball.delete()
                    throw org.gradle.api.GradleException("Paraformer voice model checksum mismatch — deleted the bad copy, please rebuild.")
                }
            }
            return tarball
        }
        // Extracts the given tarball members into a scratch dir (caller
        // copies what it needs out, then deletes the scratch dir).
        fun extractMembers(tarball: File, members: List<String>, what: String): File {
            val extractDir = layout.buildDirectory.dir("paraformer-model/extracted").get().asFile
            extractDir.deleteRecursively()
            extractDir.mkdirs()
            try {
                // Gradle 9 removed Project.exec; use ProcessBuilder (pure JDK, no
                // Gradle API) so this task compiles on the Gradle 9.7.1 wrapper.
                val proc = ProcessBuilder(
                    listOf("tar", "xjf", tarball.absolutePath, "-C", extractDir.absolutePath) + members,
                ).redirectErrorStream(true).start()
                val exitCode = proc.waitFor()
                if (exitCode != 0) throw RuntimeException("tar exited $exitCode")
            } catch (e: Exception) {
                throw org.gradle.api.GradleException(
                    "Cannot extract the Paraformer $what (is `tar` installed?): ${e.message}."
                )
            }
            return extractDir
        }
        if (!modelFile.isFile || !tokensFile.isFile) {
            val tarball = ensureTarball()
            // Extract only the two files the app needs (not test_wavs / scripts).
            // `tar` ships on the CI runners (ubuntu-latest); the build fails with
            // manual instructions when it is missing.
            val extractDir = extractMembers(tarball, listOf(
                "sherpa-onnx-paraformer-zh-small-2024-03-09/model.int8.onnx",
                "sherpa-onnx-paraformer-zh-small-2024-03-09/tokens.txt",
            ), "voice model")
            paraformerModelDir.asFile.mkdirs()
            extractDir.resolve("sherpa-onnx-paraformer-zh-small-2024-03-09/model.int8.onnx")
                .copyTo(modelFile, overwrite = true)
            extractDir.resolve("sherpa-onnx-paraformer-zh-small-2024-03-09/tokens.txt")
                .copyTo(tokensFile, overwrite = true)
            extractDir.deleteRecursively()
        }
        if (!modelFile.isFile || !tokensFile.isFile) {
            throw org.gradle.api.GradleException("Paraformer voice model extraction produced no files — please rebuild.")
        }
        // 鯨魚鍵盤 v1.0.45: also extract the tarball's own test wavs
        // (test_wavs/0.wav + 1.wav, real recorded speech) for the voice e2e
        // connected test and the host probe. Same tarball, same sha256, no
        // extra download. They live only in the build dir — never in
        // src/main/assets, never in the shipping APK.
        val testWavsDir = paraformerTestWavsDir.get().asFile
        val testWav0 = testWavsDir.resolve("0.wav")
        val testWav1 = testWavsDir.resolve("1.wav")
        if (!testWav0.isFile || !testWav1.isFile) {
            val tarball = ensureTarball()
            val extractDir = extractMembers(tarball, listOf(
                "sherpa-onnx-paraformer-zh-small-2024-03-09/test_wavs/0.wav",
                "sherpa-onnx-paraformer-zh-small-2024-03-09/test_wavs/1.wav",
            ), "test wavs")
            testWavsDir.mkdirs()
            extractDir.resolve("sherpa-onnx-paraformer-zh-small-2024-03-09/test_wavs/0.wav")
                .copyTo(testWav0, overwrite = true)
            extractDir.resolve("sherpa-onnx-paraformer-zh-small-2024-03-09/test_wavs/1.wav")
                .copyTo(testWav1, overwrite = true)
            extractDir.deleteRecursively()
        }
        if (!testWav0.isFile || !testWav1.isFile) {
            throw org.gradle.api.GradleException("Paraformer test wav extraction produced no files — please rebuild.")
        }
    }
}
tasks.named("preBuild").configure { dependsOn(downloadParaformerModel) }

// 鯨魚鍵盤 v1.0.45: copies the test wavs into the directory the androidTest
// source set reads as assets (see sourceSets above), so the test APK carries
// 0.wav + 1.wav while the shipping APK never sees them. Runs on every build
// via preBuild — it is a plain copy out of the build dir, no network.
val copyVoiceTestWav = tasks.register<Copy>("copyVoiceTestWav") {
    dependsOn(downloadParaformerModel)
    from(paraformerTestWavsDir)
    into(layout.buildDirectory.dir("voice-test-assets"))
}
tasks.named("preBuild").configure { dependsOn(copyVoiceTestWav) }

dependencies {
    "robolectricJars"("org.robolectric:android-all-instrumented:16-robolectric-13921718-i7")

    // androidx
    implementation("androidx.core:core-ktx:1.17.0") // 1.18.0 requires minSdk 23
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")

    // kotlin
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    // 鯨魚鍵盤 v1.0.1: offline voice input — Sherpa-ONNX 2.0.1 AAR, fetched at
    // build time by the downloadSherpaOnnxAar task above (see there for why it
    // is not committed); arm64-v8a only at package time, onnxruntime 1.28.2.
    implementation(files("libs/sherpa-onnx-2.0.1.aar"))

    // compose — M3E (2026-12-09): BOM 2026.11.01 maps material3 to 1.5.0 (Compose 1.13.0);
    // official floor is Kotlin 2.2+ and compileSdk 37.1, so Kotlin 2.4.0 stays.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // 鯨魚鍵盤 v1.0.25-6: createComposeRule 要用的測試 Activity（只進 debug 變體，
    // 供 instrumented test 用；單元測試 testRunTestsUnitTest 跑的是 runTests 變體，
    // 吃不到這一行）。
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    "debugNoMinifyImplementation"("androidx.compose.ui:ui-tooling")
    implementation("androidx.navigation:navigation-compose:2.9.8")
    implementation("sh.calvin.reorderable:reorderable:3.1.0") // for easier re-ordering
    implementation("com.github.skydoves:colorpicker-compose:1.1.3") // for user-defined colors, newer requires minSdk 23

    // test
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit")
    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation("org.robolectric:robolectric:4.16.1")
    // 鯨魚鍵盤 v1.0.25-8: 單元測試不再用 Compose test rule（見 ButtonGroupCrashTest 檔頭：
    // runTests 變體的單元測試 manifest 解析不到 ComponentActivity，ui-test-manifest
    // 放 testImplementation 也進不去，兩輪都已在 CI 證實無效），ui-test-junit4 與
    // testImplementation 的 ui-test-manifest 一併拿掉；上面 debugImplementation 那行留著，
    // 供 instrumented test 用。
    testImplementation("androidx.test:runner:1.7.0")
    testImplementation("androidx.test:core:1.7.0")
    // 鯨魚鍵盤 v1.0.45: instrumented (connected) voice e2e test — real
    // sherpa-onnx engine + real wav on an x86_64 emulator. These are
    // androidTest-only; the Robolectric unit tests above never see them.
    androidTestImplementation("junit:junit:4.13.2")
    // kotlin-test: the voice e2e tests assert with kotlin.test (assertNotNull
    // smart-casts the receiver afterwards); without it `kotlin.test` is
    // unresolved and every assert + every nullable call after it fails
    // (voice-e2e round 4 died in compileRunTestsAndroidTestKotlin).
    androidTestImplementation("org.jetbrains.kotlin:kotlin-test:2.4.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
}
