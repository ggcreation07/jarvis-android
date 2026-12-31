import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.shilex.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.shilex.android"
        minSdk = 26
        targetSdk = 36
        // Dynamic monotonic versionCode: UTC minutes since ~Feb 2025 (always > 100 and well under Int.MAX_VALUE).
        val dynamicVersionCode = ((System.currentTimeMillis() / 60_000L) - 29_000_000L)
            .coerceIn(101L, 2_000_000_000L)
            .toInt()
        versionCode = (providers.gradleProperty("versionCode").orNull
            ?: System.getenv("JARVIS_VERSION_CODE"))?.toIntOrNull()
            ?: dynamicVersionCode
        versionName = providers.gradleProperty("versionName").orNull
            ?: System.getenv("JARVIS_VERSION_NAME")
            ?: "0.2.6"
        val phonesOnly = providers.gradleProperty("phonesOnly").orNull == "true"
        ndk {
            abiFilters += if (phonesOnly) listOf("arm64-v8a", "armeabi-v7a") else listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    val releaseKeystore = System.getenv("SHILEX_KEYSTORE")
    val localDebugKeystore = file("${rootDir}/debug.keystore")
    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
        }
        if (localDebugKeystore.exists()) {
            create("debugConfig") {
                storeFile = localDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
                enableV1Signing = true
                enableV2Signing = true
            }
        }
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("SHILEX_KEYSTORE_PASSWORD")
                keyAlias = "jarvis"
                keyPassword = System.getenv("SHILEX_KEYSTORE_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    fun admob(name: String, test: String) = providers.gradleProperty(name).orNull ?: test
    defaultConfig.manifestPlaceholders["admobAppId"] = admob("ADMOB_APP_ID", "ca-app-pub-3940256099942544~3347511713")
    defaultConfig.buildConfigField("String", "ADMOB_BANNER_ID", "\"${admob("ADMOB_BANNER_ID", "ca-app-pub-3940256099942544/9214589741")}\"")
    defaultConfig.buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"${admob("ADMOB_INTERSTITIAL_ID", "ca-app-pub-3940256099942544/1033173712")}\"")
    defaultConfig.buildConfigField("boolean", "ADS", "false")
    defaultConfig.buildConfigField("boolean", "PLAY_BILLING", "false")
    defaultConfig.buildConfigField("boolean", "AI_SCREEN_CONTROL", "true")
    defaultConfig.buildConfigField("String", "STORE", "\"github\"")
    val updateJsonUrl = (providers.gradleProperty("updateUrl").orNull
        ?: System.getenv("JARVIS_UPDATE_URL")
        ?: "").replace("\"", "")
    defaultConfig.buildConfigField("String", "UPDATE_JSON_URL", "\"$updateJsonUrl\"")

    buildTypes {
        debug {
            if (localDebugKeystore.exists()) signingConfig = signingConfigs.getByName("debugConfig")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = when {
                releaseKeystore != null -> signingConfigs.getByName("release")
                localDebugKeystore.exists() -> signingConfigs.getByName("debugConfig")
                else -> signingConfigs.getByName("debug")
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
    }
    androidResources {
        noCompress += listOf("vrm", "glb")
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/LICENSE*",
                "META-INF/*.version",
            )
        }
    }
    // Android calls such as Log do nothing in local unit tests instead of throwing.
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.okhttp)
    implementation(libs.jsch)
    // On-device wake word (openWakeWord ONNX models), MIT licence.
    implementation(libs.onnxruntime.android)
    // Offline speech for local commands (Vosk, Apache 2.0); the model comes from fetchVoskModel.
    implementation(libs.vosk.android)
    // Real 3D PBR VRM/GLB humanoid renderer (Google Filament, Apache 2.0).
    implementation(libs.filament.android)
    implementation(libs.filament.gltfio)
    debugImplementation(libs.androidx.compose.ui.tooling)
    // Usage statistics (opt-in, allowlisted events only; see data/UsageStats).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    // Ads and Google's consent form (both builds); the ad-free pass (Play build only).
    implementation(libs.play.services.ads)
    implementation(libs.ump)

    testImplementation(libs.junit)
    // Android's own org.json is a stub in local unit tests.
    testImplementation(libs.org.json)
}

// Vosk's small Indian-English model (Apache 2.0, 36 MB zip): too big for git, so it is
// downloaded once at build time and checked against a pinned SHA-256.
val voskModel = "vosk-model-small-en-in-0.4"
val voskSha256 = "20663dcac4d5cb783a579c54d98339344a688e4ec6e1b4a4b059fd1235454cc7"
val voskAssets = layout.buildDirectory.dir("generated/vosk-assets")

val fetchVoskModel by tasks.registering {
    val out = voskAssets.get().asFile
    outputs.dir(out)
    doLast {
        if (out.resolve("vosk/am/final.mdl").exists()) return@doLast
        val zip = temporaryDir.resolve("$voskModel.zip")
        uri("https://alphacephei.com/vosk/models/$voskModel.zip").toURL().openStream().use { input ->
            zip.outputStream().use { input.copyTo(it) }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(zip.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(digest == voskSha256) { "Vosk model download doesn't match its pinned hash ($digest)" }
        project.copy {
            from(zipTree(zip))
            into(out)
            exclude("**/README")
            eachFile { path = path.replaceFirst(voskModel, "vosk") }
            includeEmptyDirs = false
        }
    }
}

android.sourceSets["main"].assets.srcDir(voskAssets)
tasks.named("preBuild") { dependsOn(fetchVoskModel) }

// Mina pilot 3D VRM (Jade R6 Green, 45,269,136 bytes): if omitted from source sync/CI snapshots,
// fetch automatically into generated assets and verify exact byte size + SHA-256 without duplicating src/main/assets.
val minaVrmBytes = 45_269_136L
val minaVrmSha256 = "b4ffd9a157ee8217d287ac00a73bb9c864b485dbacce602ad1e29f45c120895e"
val minaVrmUrl = "https://drive.usercontent.google.com/download?id=1xh5JfSludQK-Uijy4PBkLR1JSuOhMfBU&export=download&confirm=t"
val vrmGeneratedAssets = layout.buildDirectory.dir("generated/vrm-assets")

val fetchMinaVrmAsset by tasks.registering {
    val staticAsset = file("src/main/assets/avatars/f_cloud.vrm")
    val outDir = vrmGeneratedAssets.get().asFile
    val generatedAsset = outDir.resolve("avatars/f_cloud.vrm")
    outputs.dir(outDir)
    doLast {
        if (staticAsset.isFile && staticAsset.length() == minaVrmBytes) {
            if (generatedAsset.exists()) generatedAsset.delete()
            return@doLast
        }
        if (generatedAsset.isFile && generatedAsset.length() == minaVrmBytes) {
            return@doLast
        }
        generatedAsset.parentFile.mkdirs()
        val tmp = generatedAsset.parentFile.resolve("f_cloud.vrm.download")
        val conn = (uri(minaVrmUrl).toURL().openConnection() as java.net.HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 120_000
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        conn.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    md.update(buf, 0, n)
                    total += n
                }
            }
        }
        val digest = md.digest().joinToString("") { "%02x".format(it) }
        check(total == minaVrmBytes && digest == minaVrmSha256) {
            tmp.delete()
            "Mina f_cloud.vrm download failed verification (size=$total expected=$minaVrmBytes, sha256=$digest)"
        }
        if (generatedAsset.exists()) generatedAsset.delete()
        check(tmp.renameTo(generatedAsset)) { "Failed moving $tmp to $generatedAsset" }
    }
}

android.sourceSets["main"].assets.srcDir(vrmGeneratedAssets)
tasks.named("preBuild") { dependsOn(fetchMinaVrmAsset) }

// Firebase config (app/google-services.json) is private to the publisher and not in the repo.
// Without it the build still works; usage statistics are then simply off.
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")
