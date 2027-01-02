import org.jetbrains.kotlin.config.KotlinCompilerVersion
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmOptions
import java.util.Properties
import java.io.FileInputStream
import java.io.InputStreamReader
// 顶层 `java` 被 Gradle 扩展名遮蔽：java.util.zip / java.io 的全限定名无法解析，
// 必须显式 import 这些 JDK 类后用短名（否则末尾的 dex 注入任务编译不过）。
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.FileOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.Adler32
import java.security.MessageDigest

// 轻量 JSON 校验（构建期用，避免把坏的身份文件打进 APK）。只验语法合法性，不校验字段语义——
// 字段语义由运行时的 IdentityAssets.parse 负责，这里只兜「文件被改坏/编码损坏/截断」这类问题。
fun identityJsonValidator(text: String) {
    var i = 0
    val n = text.length
    fun skipWs() { while (i < n && text[i].isWhitespace()) i++ }
    fun expect(s: String) {
        if (i + s.length > n || text.substring(i, i + s.length) != s) throw IllegalArgumentException("非法字面量")
        i += s.length
    }
    fun parseString() {
        i++
        while (i < n) {
            val c = text[i]
            if (c == '"') { i++; return }
            if (c == '\\') {
                i++
                if (i >= n) throw IllegalArgumentException("字符串转义不完整")
                when (text[i]) {
                    '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> i++
                    'u' -> { i++; repeat(4) { if (i >= n) throw IllegalArgumentException("unicode 转义不完整"); i++ } }
                    else -> throw IllegalArgumentException("非法转义")
                }
            } else i++
        }
        throw IllegalArgumentException("字符串未闭合")
    }
    fun parseNumber() {
        if (i < n && text[i] == '-') i++
        var saw = false
        while (i < n && text[i].isDigit()) { i++; saw = true }
        if (i < n && text[i] == '.') { i++; while (i < n && text[i].isDigit()) i++ }
        if (i < n && (text[i] == 'e' || text[i] == 'E')) {
            i++
            if (i < n && (text[i] == '+' || text[i] == '-')) i++
            while (i < n && text[i].isDigit()) i++
        }
        if (!saw) throw IllegalArgumentException("数字不合法")
    }
    fun parseValue() {
        skipWs()
        if (i >= n) throw IllegalArgumentException("意外结尾")
        when (text[i]) {
            '{' -> { i++; skipWs(); if (i < n && text[i] == '}') { i++; return }; while (true) { skipWs(); if (i >= n || text[i] != '"') throw IllegalArgumentException("对象键必须是字符串"); parseString(); skipWs(); if (i >= n || text[i] != ':') throw IllegalArgumentException("缺少冒号"); i++; parseValue(); skipWs(); if (i < n && text[i] == ',') { i++; continue }; if (i < n && text[i] == '}') { i++; return }; throw IllegalArgumentException("对象结束符不对") } }
            '[' -> { i++; skipWs(); if (i < n && text[i] == ']') { i++; return }; while (true) { parseValue(); skipWs(); if (i < n && text[i] == ',') { i++; continue }; if (i < n && text[i] == ']') { i++; return }; throw IllegalArgumentException("数组结束符不对") } }
            '"' -> parseString()
            't' -> expect("true")
            'f' -> expect("false")
            'n' -> expect("null")
            '-', in '0'..'9' -> parseNumber()
            else -> throw IllegalArgumentException("非法字符 '${text[i]}'")
        }
    }
    parseValue()
    skipWs()
    if (i != n) throw IllegalArgumentException("JSON 后有多余内容")
}

plugins {
    id("com.android.application")
    kotlin("android")
}

// Single source of truth for the BYD HUD gate's package allowlist.
//
// BydStandaloneHudOutput used to carry these as a Kotlin literal, so when this fork changed
// `applicationId` the gate kept testing the upstream package names and Channel A could never
// pass on this build — see the 2026-10-22 BYD diagnostics review. The list now lives here,
// is injected into BuildConfig, and release builds fail if the two drift apart.
//
// Debug variants are deliberately absent: they are never installed in a car, so the gate must
// keep refusing them (`com.qplay.app.debug` is not a release identity).
//
// A Set because this list is only ever membership-tested; `distinct()` keeps a stray duplicate from
// reaching BuildConfig, where it would be invisible.
val bydHudAllowedPackages = setOf(
    "com.andrerinas.headunitrevived",
    "com.shihab.diplay",
    "com.andrerinas.headunitrevived.bydhudtest",
    "com.shihab.diplay.hudtest",
    "com.qplay.app",
)

// ---- 双版本构建（iCAR03，2026-11-17）----
// 浮窗版 / 全屏版只差清单里的一个静态属性 `resizeableActivity`，运行时切不了，所以按构建开关出两个包：
//   • 默认（不带参数）      → 全屏版：resizeableActivity=false，ROM 给全屏容器，开发以它为主；
//   • `-Pfloating=true`    → 浮窗版：resizeableActivity=true，ROM 把它停靠成窗口（原仓库行为，可保留底部栏）。
// 产物名自动带 _floating 后缀，避免两个包互相覆盖。
val floatingWindow = (findProperty("floating") as String?)?.toBoolean() ?: false
val windowResizeable = if (floatingWindow) "true" else "false"
val overrideLibraries = buildString {
    append("rikka.shizuku.provider, rikka.shizuku.api, rikka.shizuku.shared, rikka.shizuku.aidl, com.topjohnwu.superuser, io.github.gcbond.openhc.platform")
}

android {
    compileSdk = 36
    namespace = "com.andrerinas.openheadunit"

    buildFeatures {
        buildConfig = true
        aidl = true // needed for shizuku
    }

    val copyRootAssets = tasks.register<Copy>("copyRootAssets") {
        // CHANGELOG.md is the English default; the About screen picks a locale-specific
        // CHANGELOG-<lang>[-<COUNTRY>].md when one exists. CHANGELOG-UPSTREAM.md holds the
        // inherited DiAuto / Open Headunit history and is deliberately not shipped.
        from(
            "${project.rootDir}/CHANGELOG.md",
            "${project.rootDir}/CHANGELOG-zh.md",
            "${project.rootDir}/CHANGELOG-zh-TW.md",
            "${project.rootDir}/LICENSE"
        )
        into("${project.layout.buildDirectory.get().asFile}/generated/assets/root")
    }

    val validateIdentityJson = tasks.register("validateIdentityJson") {
        val identityFile = file("src/main/assets/openhc-identity.json")
        inputs.file(identityFile)
        doLast {
            val f = identityFile
            check(f.exists()) { "缺少身份文件 $f" }
            val text = f.readText()
            check(text.length <= 64 * 1024) { "身份文件过大（超过 64KB），不像身份参数" }
            identityJsonValidator(text)
        }
    }

    // Scan available locales at configuration time and store as BuildConfig field
    val resDir = file("src/main/res")
    val availableLocales = resDir.listFiles { file ->
        file.isDirectory && file.name.startsWith("values-") &&
        // Filter out non-language qualifiers (night mode, screen size, etc.)
        !file.name.contains("night") &&
        !file.name.contains("land") &&
        !file.name.contains("port") &&
        !file.name.matches(Regex("values-[whsml]\\d+.*")) &&
        !file.name.matches(Regex("values-v\\d+")) &&
        // Check that it contains strings.xml (actual translation)
        file.resolve("strings.xml").exists()
    }?.map { dir ->
        // Extract locale code from directory name (e.g., "values-es" -> "es", "values-pt-rBR" -> "pt-rBR")
        dir.name.removePrefix("values-")
    }?.sorted() ?: emptyList()

    println("Detected available locales: $availableLocales")

    sourceSets {
        getByName("main") {
            assets.srcDirs("${project.layout.buildDirectory.get().asFile}/generated/assets/root")
        }
    }

    tasks.withType<com.android.build.gradle.tasks.MergeSourceSetFolders>().configureEach {
        dependsOn(copyRootAssets)
        dependsOn(validateIdentityJson)
    }

    tasks.configureEach {
        if (name.contains("lint", ignoreCase = true)) {
            dependsOn(copyRootAssets)
        }
    }

    defaultConfig {
        // QPlay installs as its own package so it can sit alongside DiAuto / DiPlay.
        applicationId = "com.qplay.app"
        minSdk = 16
        targetSdk = 36
        versionCode = 208
        versionName = "0.9.69"
        setProperty(
            "archivesBaseName",
            if (floatingWindow) "QPlay-${versionName}_floating"
            else "QPlay-${versionName}"
        )
        // 清单里 application / 投屏页的 resizeableActivity 都取这个占位符（见文件头部说明）。
        manifestPlaceholders["windowResizeable"] = windowResizeable
        manifestPlaceholders["overrideLibraries"] = overrideLibraries
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        multiDexEnabled = true
        vectorDrawables.useSupportLibrary = true

        // Store available locales in BuildConfig for runtime access
        // This is scanned at build time from values-XX directories
        buildConfigField("String", "AVAILABLE_LOCALES", "\"${availableLocales.joinToString(",")}\"")
        // QPlay replaces the phone protocol with ICCOA CarLink (Xiaomi CarWith), so the Android
        // Auto half of the codebase is dead weight at runtime. This flag lets the shared code —
        // chiefly AapService, which QPlay keeps only as the foreground keep-alive — skip the
        // AA-only side effects: the car-mode UI switch, the media-key hijack, and the one that
        // actually breaks the link, grabbing the WiFi Direct group and local hotspot that the
        // ICCOA SDK needs for its own data channel.
        buildConfigField("boolean", "ICCOA_ONLY", "true")

        // The BYD HUD allowlist, comma separated. Read by BydStandaloneHudOutput.
        buildConfigField(
            "String",
            "BYD_HUD_ALLOWED_PACKAGES",
            "\"${bydHudAllowedPackages.distinct().joinToString(",")}\"",
        )
    }

    flavorDimensions.add("distribution")
    productFlavors {
        create("playstore") {
            dimension = "distribution"
            minSdk = 21
        }
        create("github") {
            dimension = "distribution"
            // Default minSdk 16 from defaultConfig is used
        }
    }

    signingConfigs {
        getByName("debug") {
            // storeFile = file("../keystore.jkc")
            // storePassword = property("HEADUNIT_KEYSTORE_PASSWORD") as String
            // keyAlias = property("HEADUNIT_KEYSTORE_ALIAS") as String
            // keyPassword = property("HEADUNIT_KEYSTORE_PASSWORD") as String
        }
        create("release") {
            val defaultStoreFile = when {
                rootProject.file("headunit-release-key.jks").exists() -> rootProject.file("headunit-release-key.jks")
                file("../headunit-release-key.jks").exists() -> file("../headunit-release-key.jks")
                else -> null
            }
            if (defaultStoreFile != null) {
                storeFile = defaultStoreFile
            }
            keyAlias = "headunit-revived"

            val keyfile = rootProject.file("key.properties")
            val signingPropsFile = rootProject.file("secrets.properties")

            if (keyfile.exists()) {
                val keyprops = Properties()
                // 显式按 UTF-8 解码：Properties.load(InputStream) 用 ISO-8859-1，
                // storeFile 含非 ASCII 目录（如中文 home 路径）时会被静默解成乱码 → 无签名产物。
                InputStreamReader(FileInputStream(keyfile), Charsets.UTF_8)
                    .use { s -> keyprops.load(s) }

                // key.properties lives at the repo root, so resolve a relative storeFile
                // against the root project too — `file(...)` would resolve it against the
                // `app` module directory and silently produce an UNSIGNED release APK.
                if (keyprops.containsKey("storeFile")) {
                    val declared = keyprops.getProperty("storeFile")
                    val candidates = listOf(rootProject.file(declared), file(declared))
                    storeFile = candidates.firstOrNull { it.exists() } ?: candidates.first()
                }
                if (keyprops.containsKey("storePassword")) storePassword = keyprops.getProperty("storePassword")
                if (keyprops.containsKey("keyAlias")) keyAlias = keyprops.getProperty("keyAlias")
                if (keyprops.containsKey("keyPassword")) keyPassword = keyprops.getProperty("keyPassword")
            } else if (signingPropsFile.exists()) {
                val props = Properties()
                InputStreamReader(FileInputStream(signingPropsFile), Charsets.UTF_8)
                    .use { s -> props.load(s) }

                storePassword = props.getProperty("HEADUNIT_KEYSTORE_PASSWORD")
                keyPassword = props.getProperty("HEADUNIT_KEY_PASSWORD")
            } else {
                val envStorePass = System.getenv("HEADUNIT_KEYSTORE_PASSWORD") ?: (project.findProperty("HEADUNIT_KEYSTORE_PASSWORD") as? String)
                val envKeyPass = System.getenv("HEADUNIT_KEY_PASSWORD") ?: (project.findProperty("HEADUNIT_KEY_PASSWORD") as? String)
                if (envStorePass != null) storePassword = envStorePass
                if (envKeyPass != null) keyPassword = envKeyPass
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-project.txt"
            )

            val relConfig = signingConfigs.getByName("release")
            if (relConfig.storeFile != null && relConfig.storeFile!!.exists()) {
                signingConfig = relConfig
            }
        }

        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    packaging {
        resources {
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/LICENSE"
            excludes += "META-INF/LICENSE.txt"
            excludes += "META-INF/license.txt"
            excludes += "META-INF/NOTICE"
            excludes += "META-INF/NOTICE.txt"
            excludes += "META-INF/notice.txt"
            excludes += "META-INF/ASL2.0"
            excludes += "META-INF/*.kotlin_module"
        }
    }

    lint {
        abortOnError = false
        disable += "PackagedPrivateKey"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
        // 2026-12-03: 源文件统一 UTF-8（CarLifeManager.kt 原为 GBK，混合编码会让中文注释/文案乱码）。
        encoding = "UTF-8"
        // 0.9.2: 4.4(Dalvik/API19) 启动即崩根因之一：代码用 java.time/stream 但无 core-library
        // desugaring，老系统类不存在 → NoClassDefFoundError。开启后 D8 把 java.time/stream 等
        // 脱糖到兼容实现，4.1+ 全可用。
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        (this as KotlinJvmOptions).let {
            it.jvmTarget = "1.8"
            // CarPlay 协议栈（wheelplay）里 media/OpusEncoder 用了 ByteArray.toHexString()，
            // 属于 Kotlin 的实验性 stdlib API，不显式 opt-in 会直接编译失败（2026-12-03）。
            it.freeCompilerArgs = listOf("-opt-in=kotlin.ExperimentalStdlibApi")
        }
    }

    applicationVariants.all {
        val variant = this
        variant.outputs
            .map { it as com.android.build.gradle.internal.api.BaseVariantOutputImpl }
            .forEach { output ->
                // 2026-12-05：产物名统一用 QPlay（不再带 applicationId / miauto），
                // debug 的 versionName 本身已带 "-debug" 后缀，这里不再重复追加。
                var outputFileName = "QPlay-${variant.versionName}.apk"
                if(variant.buildType.name == "release") {
                    outputFileName = "QPlay-${variant.versionName}.apk"
                }
                // 浮窗版与全屏版同版本号，靠后缀区分，避免互相覆盖。
                if (floatingWindow) {
                    outputFileName = outputFileName.removeSuffix(".apk") + "_floating.apk"
                }
                output.outputFileName = outputFileName
            }
    }
}

// Static launcher shortcuts carry android:targetPackage as a *literal* string: manifest
// placeholders are not substituted outside AndroidManifest.xml, and @string/... cannot be
// used either because ShortcutParser resolves that attribute against the system Resources.
// A literal that no longer matches the variant's applicationId compiles and packages
// perfectly well, yet every long-press menu entry silently does nothing at runtime
// ("ActivityNotFoundException: Shortcut could not be started"). Fail the build on drift.
androidComponents {
    onVariants { variant ->
        val applicationId = variant.applicationId.get()
        // A release identity that is absent from the HUD allowlist silently disables Channel A
        // on hardware where every other gate passes, and nothing at runtime can explain why.
        //
        // Debug variants are exempt from the allowlist itself (they are not meant to pass the gate),
        // but not from this failure: `onVariants` runs while the module is configured, so every
        // variant is checked and a mismatch stops `assembleGithubDebug` too. That is the intent -
        // an unmapped applicationId is a packaging bug in whichever variant asks for it.
        if (variant.buildType == "release" && applicationId !in bydHudAllowedPackages) {
            throw GradleException(
                "applicationId \"$applicationId\" is missing from bydHudAllowedPackages in " +
                    "app/build.gradle.kts. The BYD HUD gate would reject every release build " +
                    "of this variant even on supported firmware."
            )
        }
        if (variant.buildType != "debug") return@onVariants
        val shortcuts = file("src/debug/res/xml/shortcuts.xml")
        if (!shortcuts.exists()) return@onVariants
        val expected = applicationId
        val mismatched = Regex("android:targetPackage=\"([^\"]+)\"")
            .findAll(shortcuts.readText())
            .map { it.groupValues[1] }
            .filter { it != expected }
            .toSet()
        if (mismatched.isNotEmpty()) {
            throw GradleException(
                "src/debug/res/xml/shortcuts.xml targets $mismatched but the " +
                    "${variant.name} applicationId is \"$expected\". Static shortcuts " +
                    "would launch nothing; update the android:targetPackage literals."
            )
        }
    }
}

dependencies {
    // 0.9.2: core-library desugaring（java.time/stream/Optional 等到 API16+），修 4.4 启动崩溃。
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    // ★ ICCOA CarLink 车机端 SDK（小米 CarWith）分两步引入：
    //   编译期用 stubs/icar-sdk-stubs.jar（纯签名存根，compileOnly 不进 APK）；
    //   运行期把 SDK dex 作为 classesN.dex 追加进 APK —— 见文件末尾 injectIccoaDex 任务。
    //   AGP 不消费 .dex 依赖，故不能写成 implementation(files("libs/icar-sdk.dex"))。
    compileOnly(files("stubs/icar-sdk-stubs.jar"))
    testImplementation(files("stubs/icar-sdk-stubs.jar"))

    // ★ ICCOA SDK 运行期依赖：SDK 内部用 Room 维护「信任设备(Peer)」表与跨进程失效。
    //   已用 dex 解析器确认注入的 icar-sdk.dex 里 androidx/room/* 的【定义数 = 0】（只有引用），
    //   缺这个依赖会在 SDK 首次访问 Peer 库时抛 NoClassDefFoundError，使 init/广播链路中断。
    //   2.4.3 与已验证的旧 poc 工程一致，且本机 Gradle 缓存已有（可离线构建）。
    implementation("androidx.room:room-runtime:2.4.3")

    implementation("com.google.protobuf:protobuf-java:3.25.1")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.10.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.startup:startup-runtime:1.1.1")
    // ViewModel and LiveData
    implementation("androidx.lifecycle:lifecycle-extensions:2.2.0")

    // KTX
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")

    implementation(project(":contract"))

    // ★ HiCar 第三种连接方式（OpenHC，AGPL-3.0）：见 settings.gradle.kts 的 includeBuild。
    //   只依赖安卓适配层，协议核心 core:* 由它 api 传递进来。
    implementation("com.qplay:openhc-platform")
    implementation("com.qplay:openhc-session")

    // ── CarPlay 接收端协议栈（2026-12-03 从 DiPlay / xcertplay 移植，GPL-3.0）───────────
    // bouncycastle：P-256 / Ed25519 / X25519 曲线运算，MFi 签名与 AirPlay 配对全靠它。
    //   系统自带的 JCA 在 Android 7 上缺 X25519，且 MFi 要求 NONEwithECDSA 的 raw 签名，
    //   自己实现容易踩 DER 编码的坑，直接用 BC 最稳。
    // jmdns：AirPlay 的 Bonjour/_airplay._tcp 与 _raop._tcp 服务公告 —— iPhone 靠 mDNS
    //   发现车机，没有它无线侧根本不会出现「CarPlay 可用」。
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.jmdns:jmdns:3.5.9")
    // Concentus：老 Android 没有 Opus 解码器时的纯 Java Opus 实现。
    //   与 CarPlay 的 Opus 能力探测（AudioCodecAvailability）配套；APK 体积增加约 300 KB。
    implementation("io.github.jaredmdobson:concentus:1.0.2")

    // Multidex
    implementation("androidx.multidex:multidex:2.0.1")

    // Navigation Component
    implementation("androidx.navigation:navigation-fragment-ktx:2.3.5")
    implementation("androidx.navigation:navigation-ui-ktx:2.3.5")

    // Glide for image/GIF loading (custom loading screen)
    implementation("com.github.bumptech.glide:glide:4.16.0")

    // ZXing for QR Code generation
    implementation("com.google.zxing:core:3.5.3")

    // Shizuku for root / shell access
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")

    // CarLife SDK 依赖（百度 Apollo 开源，Apache-2.0）
    // 2026-12-03：排除 libs/ 里的 bcprov-jdk15-146.jar（2011 年的老包，没有 X25519 /
    // Ed25519 / ChaCha20-Poly1305）—— CarPlay 协议栈的 AirPlay 配对必须用新版
    // bcprov-jdk18on，两者类名完全重叠，不排除会直接 duplicate class 构建失败。
    implementation(fileTree("libs") { include("*.jar"); exclude("bcprov-*.jar") })
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
}

// =====================================================================
// ICCOA CarLink SDK dex 注入 + 重签（让 assemble*Debug / assemble*Release 直接产出完整可装 APK）
//
//   AGP 不消费 .dex 文件依赖（implementation/runtimeOnly files("*.dex") 都不会进 APK），
//   所以打包完成后把 SDK dex 作为下一个 classesN.dex 追加进 APK，再 zipalign + 重签。
//   debug 变体沿用默认 debug keystore；release 变体用 key.properties 里的发布密钥
//   （改 zip 会作废 AGP 的签名，所以两者都必须重签）。
//   纯 java.util.zip 实现，不依赖外部脚本。
// =====================================================================
val sdkDex = file("libs/icar-sdk.dex")

/**
 * API < 26 兼容补丁（三部分，均在 D8 重写之前完成）：
 *
 * 一）java.util.Base64：SDK dex 的 CarVerificationData.build() 调用
 *     getEncoder()/getDecoder()，API 24 老车机（alps MT8665_65_P）NoClassDefFoundError。
 *     字符串池**等长**替换，指向 app dex 里的 com.qplay.aB64xx：
 *       Ljava/util/Base64;         (18 B) -> Lcom/qplay/aB64xx;         (18 B)
 *       Ljava/util/Base64$Encoder; (26 B) -> Lcom/qplay/aB64xx$Encoder; (26 B)
 *       Ljava/util/Base64$Decoder; (26 B) -> Lcom/qplay/aB64xx$Decoder; (26 B)
 *     不能靠 app 源码定义 java.util.Base64 —— D8 认为与 android.jar 重复而丢弃。
 *
 * 二）java.lang.Byte.toUnsignedInt(B)I：API 26 才有，AOAPreambleBuilder.encodeVersion /
 *     ProtocolParser.parseVersionToString 共 4 处调用，API 24 车机 NoSuchMethodError。
 *     见 redirectByteToUnsignedInt()：只改那一个 method_id 的 class_idx（2 字节），
 *     重定向到已存在的 aB64xx type_id。**不能**全量替换 "Ljava/lang/Byte;" 字符串——
 *     该描述符还被 Guava Bytes$ByteArrayAsList.get()/set() 与 protobuf
 *     ByteString$AbstractByteIterator.next() 的 proto 签名共用，改了会污染返回类型，
 *     ART verifier 拒载整个 dex。
 *
 * 三）ShareLinkService.startServices() 里的 startAOAConnectManager() 调用：
 *     32 位 Android ≤6 的 libc 没有 __aeabi_memcpy 等符号（LIBC_N 节点，API 24 才引入），
 *     libusbio.so dlopen 必抛 UnsatisfiedLinkError，而 onBind → startServices →
 *     startAOAConnectManager → AOAConnectManager.init → AOAHostSetup.init →
 *     UsbNative.<clinit> 全链无 try/catch → 启动即崩（GitHub issue #1）。
 *     见 patchAoaStartupCall()：把这条 invoke-direct 定点换成 6×nop，AOA 初始化
 *     改由 app 侧 AoaStartupGuard 在探测 libusbio 可加载后反射补调；加载失败则
 *     永久跳过（无线 CarLink 不受影响）。startAOAConnectManager 是 SDK dex 内
 *    **有定义**的私有方法，不能走 class_idx 重定向（会破坏 class_data 定义一致性），
 *    只能 NOP 调用点。
 *
 * 四）AudioPlayerMgr.handleLossAudioFocus() 里的 2×sendKeyEvent(MEDIA_PAUSE)：
 *    车机本地音源（微车流 BtBrowserClient / 爱趣听 / 车机锁屏提示音）抢焦点时，
 *    SDK 会替手机按 PAUSE，实车取证证明这会引发「暂停→恢复→再暂停」的焦点乒乓
 *    （2026-12-19）。NOP 掉这两条，通话需要的暂停由 app 侧补发。
 *    见 patchAudioLossPauseKey()。
 *
 * 四步都不改变任何 DEX 偏移；最后统一重算 header 校验，再交给 D8 重写
 * （等长替换会打乱 string_ids 升序，D8 会自动重排所有 id 表）。
 */
fun patchSdkDex(bytes: ByteArray): ByteArray {
    val replacements = listOf(
        "Ljava/util/Base64;\u0000" to "Lcom/qplay/aB64xx;\u0000",
        "Ljava/util/Base64\$Encoder;\u0000" to "Lcom/qplay/aB64xx\$Encoder;\u0000",
        "Ljava/util/Base64\$Decoder;\u0000" to "Lcom/qplay/aB64xx\$Decoder;\u0000"
    )
    var out = bytes
    replacements.forEach { (from, to) ->
        require(from.length == to.length) { "DEX 替换必须等长: $from -> $to" }
        val f = from.toByteArray(Charsets.UTF_8)
        val t = to.toByteArray(Charsets.UTF_8)
        // 只替换 MUTF-8 字符串池中「长度前缀 + 内容 + NUL」完整项，避免误伤别的字节序列。
        var idx = 0
        var count = 0
        while (true) {
            val pos = indexOfBytes(out, f, idx)
            if (pos < 0) break
            t.copyInto(out, pos)
            count++
            idx = pos + f.size
        }
        if (count == 0) throw GradleException("SDK dex 未找到预期描述符: $from（SDK 版本变了？）")
    }
    // API 26: Byte.toUnsignedInt -> aB64xx.toUnsignedInt（定点改 method_id 的 class_idx）。
    // 必须在重算校验之前做，method_ids 位于 byte[0x20:] 范围内。
    redirectByteToUnsignedInt(out)
    // API < 26: WifiP2pService.initialize() 里的 invoke-virtual Channel.close()V
    // 在 Android 7.1.2 (API 25) 上抛 NoSuchMethodError（close() 是 API 26 才加入
    // WifiP2pManager.Channel 的），而 SDK 的 try/catch(Exception) 捕不住 Error ——
    // 无线 CarPlay 创建组时直接崩。定点把这条 6 字节指令换成 const/4 v0,0 + nop：
    // 旧 Channel 对象丢弃（SDK 紧接着用 mP2pManager.initialize 重建 channel）。
    // 只改指令字节，不动任何 id 表 → 零偏移变化。
    patchWifiP2pChannelClose(out)
    // 32 位 Android ≤6：libusbio.so 加载失败时 AOA 初始化链启动即崩（issue #1）。
    // NOP 掉 startServices 里唯一的 startAOAConnectManager() 调用，改由 app 侧守护补调。
    patchAoaStartupCall(out)
    // 车机本地音源抢焦点（微车流 BtBrowserClient / 爱趣听 / 车机锁屏音）时，SDK 会替手机按
    // PAUSE —— 手机音乐被暂停后 AVRCP 状态翻转又引来下一轮抢焦点，形成「暂停→恢复→再暂停」
    // 的乒乓。NOP 掉 handleLossAudioFocus 里两条 sendKeyEvent（MEDIA_PAUSE DOWN/UP），
    // 丢焦点只压低本地播放、不再动手机；通话需要的暂停由 app 侧补发。
    patchAudioLossPauseKey(out)
    // 丢焦点后 SDK 写死的「2 秒内丢帧不申请焦点」窗口太长（车机本地音源抢焦点在实车上
    // 表现为 2~3 秒静音）。定点把窗口常量 2000ms 改成 500ms，配合 app 侧 600ms 的快速
    // 补闩，恢复压到 1 秒内。
    patchAudioLossIgnoreWindow(out)
    // #2 Unisoc SC9863A（Android 10）「重新打开车机」：UCarAdapter init 等 ShareLink 绑定
    // 写死 3000ms，慢芯片 bindService→连接回调 ~3.15s 刚好超时 → init 判失败、服务才连上，
    // SDK 未就绪 + 兜底广播序列号不一致 → 手机当成两个会话。放宽到 10000ms。
    patchShareLinkInitTimeout(out)
    // 0.8.9 实测发现快速补闩会点燃与微车流的焦点拉锯战（LOSS→GAIN→再 LOSS 每 0.4~3 秒
    // 一轮，音乐一卡一卡）。终极解法：音乐流彻底不依赖焦点——丢焦点时不再清 mHasFocus
    //（写入门禁保持放行）、不再暂停本地播放器。拉锯战即使发生也完全无感；SDK 误以为
    // 自己还持有焦点，也就不再参与抢，战争从我们这侧熄火。
    patchMusicFocusIndependence(out)
    // 车机广播名：MiAutoCar → QPlay-Car（手机端设备列表显示的名字）。
    patchCarName(out)
    // DEX header 校验：signature = SHA1(byte[0x20:])，checksum = adler32(byte[0x0C:])。
    // checksum 范围覆盖 signature 字段本身 —— 必须先写 signature 再算 checksum，顺序反了会校验失败。
    val sha = MessageDigest.getInstance("SHA-1")
    sha.update(out, 0x20, out.size - 0x20)
    sha.digest().copyInto(out, 0x0C)
    val adler = Adler32()
    adler.update(out, 0x0C, out.size - 0x0C)
    val cs = adler.value.toInt()
    out[8] = (cs and 0xFF).toByte()
    out[9] = ((cs ushr 8) and 0xFF).toByte()
    out[10] = ((cs ushr 16) and 0xFF).toByte()
    out[11] = ((cs ushr 24) and 0xFF).toByte()
    // 自检：按 ART 的校验规则复算一遍，防止 header 顺序再写错导致老车机拒载 dex。
    val check = Adler32()
    check.update(out, 0x0C, out.size - 0x0C)
    require(check.value.toInt() == cs) { "SDK dex checksum 自检失败" }
    return out
}

fun indexOfBytes(haystack: ByteArray, needle: ByteArray, from: Int): Int {
    if (needle.isEmpty()) return from
    var i = from
    while (i + needle.size <= haystack.size) {
        var j = 0
        while (j < needle.size && haystack[i + j] == needle[j]) j++
        if (j == needle.size) return i
        i++
    }
    return -1
}

// --- 最小 DEX 表读取（只用到 header / string_ids / type_ids / method_ids）---
fun dexU16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

fun dexU32(b: ByteArray, o: Int): Long =
    (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
        ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

fun dexUleb(b: ByteArray, o: Int): Pair<Long, Int> {
    var v = 0L
    var s = 0
    var p = o
    while (true) {
        val x = b[p].toInt() and 0xFF
        p++
        v = v or ((x and 0x7F).toLong() shl s)
        if (x and 0x80 == 0) break
        s += 7
    }
    return v to p
}

/** 读 string_ids[i] 指向的 MUTF-8 字符串；只比较 ASCII 类型描述符/方法名。 */
fun dexString(b: ByteArray, strOff: Int, i: Int): String {
    val o = dexU32(b, strOff + 4 * i).toInt()
    val (n, p) = dexUleb(b, o)
    return String(b, p, n.toInt(), Charsets.US_ASCII)
}

/**
 * 车机广播名：SDK 的 Device.getShortName() 是 dex 常量 "MiAutoCar"（手机端 CarWith/Car+
 * 列表显示的就是它）。等长替换成 "QPlay-Car" —— 长度不变、偏移全不动、零结构风险。
 * 兜底广播经反射读同一个常量，自动同步。
 */
fun patchCarName(b: ByteArray) {
    val strIdsSize = dexU32(b, 0x38).toInt()
    val strIdsOff = dexU32(b, 0x3C).toInt()
    val from = "MiAutoCar"
    val to = "QPlay-Car"
    require(from.length == to.length) { "车机名替换必须等长" }
    var hits = 0
    for (i in 0 until strIdsSize) {
        val o = dexU32(b, strIdsOff + 4 * i).toInt()
        val (n, p) = dexUleb(b, o)
        if (n.toInt() == from.length && String(b, p, n.toInt(), Charsets.US_ASCII) == from) {
            for (j in 0 until from.length) b[p + j] = to[j].code.toByte()
            hits++
        }
    }
    require(hits >= 1) { "SDK dex 未找到车机名常量 MiAutoCar（SDK 版本变了？）" }
}

/**
 * 把 SDK dex 里「Ljava/lang/Byte;->toUnsignedInt(B)I」的 method_id 定点重定向到
 *「Lcom/qplay/aB64xx;->toUnsignedInt(B)I」。
 *
 * 为什么只改 class_idx：
 *  - 4 处调用点（AOAPreambleBuilder.encodeVersion ×2、ProtocolParser.parseVersionToString ×2）
 *    共享同一个 method_id，改 1 项即全覆盖；
 *  - 「Ljava/lang/Byte;」字符串还被 Guava / protobuf 的 proto 签名引用，全量替换会污染
 *    方法声明返回类型 → ART verifier 拒载（比 0.3.9 的 string_ids 乱序更隐蔽）；
 *  - 只覆写 method_ids 项的 2 字节 class_idx，不动字符串池/proto/code，DEX 偏移零变化。
 *
 * aB64xx 的 type_id 由上面的 Base64 字符串替换引入（原 Base64 method_id 已指向它），
 * 因此这里无需新增任何表项，直接复用该 type_idx。
 */
fun redirectByteToUnsignedInt(out: ByteArray) {
    val strOff = dexU32(out, 0x3C).toInt()
    val strSize = dexU32(out, 0x38).toInt()
    val typeOff = dexU32(out, 0x44).toInt()
    val typeSize = dexU32(out, 0x40).toInt()
    val methOff = dexU32(out, 0x5C).toInt()
    val methSize = dexU32(out, 0x58).toInt()

    var shimStr = -1
    var byteStr = -1
    var nameStr = -1
    for (i in 0 until strSize) {
        when (dexString(out, strOff, i)) {
            "Lcom/qplay/aB64xx;" -> shimStr = i
            "Ljava/lang/Byte;" -> byteStr = i
            "toUnsignedInt" -> nameStr = i
        }
    }
    if (shimStr < 0) throw GradleException("SDK dex 缺少 aB64xx 字符串：Base64 替换未生效？")
    if (byteStr < 0 || nameStr < 0)
        throw GradleException("SDK dex 缺少 Byte/toUnsignedInt 字符串（SDK 版本变了？重新评估此补丁）")

    var shimType = -1
    var byteType = -1
    for (i in 0 until typeSize) {
        val si = dexU32(out, typeOff + 4 * i).toInt()
        if (si == shimStr) shimType = i
        if (si == byteStr) byteType = i
    }
    if (shimType < 0) throw GradleException("SDK dex 缺少 aB64xx type_id")
    if (byteType < 0) throw GradleException("SDK dex 缺少 Ljava/lang/Byte; type_id")

    var patched = 0
    for (i in 0 until methSize) {
        val o = methOff + 8 * i
        if (dexU16(out, o) == byteType && dexU32(out, o + 4).toInt() == nameStr) {
            out[o] = (shimType and 0xFF).toByte()
            out[o + 1] = ((shimType ushr 8) and 0xFF).toByte()
            patched++
        }
    }
    if (patched == 0)
        throw GradleException("SDK dex 未找到 Byte.toUnsignedInt method_id（SDK 版本变了？）")
    logger.lifecycle(">>> SDK dex: $patched 个 Byte.toUnsignedInt 重定向到 aB64xx (type_idx=$shimType)")
}

/**
 * 把 WifiP2pService.initialize() 里唯一一条 invoke-virtual
 * Channel;->close()V（API 26+ 才有）定点改写为「const/4 v0, #+0 + 4×nop」：
 * 6 字节对 6 字节，v0（旧 Channel 对象）被清成 null，SDK 后续 iput 把 mChannel
 * 置空、紧接着 mP2pManager.initialize 重建 channel —— 与原逻辑（close 后置空）
 * 净效果一致，且不依赖 dex 里任何现成方法。
 * 曾经指向 Platform.checkGwtRpcEnabled（invoke-static），在 API 26+ 设备上因
 * 包可见性抛 IllegalAccessError（com.share.connect.wifip2p 访问不了
 * com.google.common.base 的 package-private 类），已废弃。
 * 只改指令字节，不动任何 id 表 → 全部偏移不变。
 * 定位全部按内容查表（class/name/proto 三元组），不硬编码 method_idx ——
 * SDK 换版本后若结构变化直接 GradleException 报错，不会静默打错字节。
 */
fun patchWifiP2pChannelClose(out: ByteArray) {
    val strOff = dexU32(out, 0x3C).toInt()
    val strSize = dexU32(out, 0x38).toInt()
    val typeOff = dexU32(out, 0x44).toInt()
    val typeSize = dexU32(out, 0x40).toInt()
    val protoOff = dexU32(out, 0x4C).toInt()
    val protoSize = dexU32(out, 0x48).toInt()
    val methOff = dexU32(out, 0x5C).toInt()
    val methSize = dexU32(out, 0x58).toInt()
    val classOff = dexU32(out, 0x64).toInt()
    val classSize = dexU32(out, 0x60).toInt()

    fun strIdx(s: String): Int {
        for (i in 0 until strSize) if (dexString(out, strOff, i) == s) return i
        return -1
    }
    val closeStr = strIdx("close")
    val initName = strIdx("initialize")
    val channelDesc = strIdx("Landroid/net/wifi/p2p/WifiP2pManager\$Channel;")
    val svcDesc = strIdx("Lcom/share/connect/wifip2p/WifiP2pService;")
    val shortyV = strIdx("V")
    require(closeStr >= 0 && initName >= 0 && channelDesc >= 0 &&
        svcDesc >= 0 && shortyV >= 0) {
        "SDK dex 缺少补丁所需字符串（SDK 版本变了？）"
    }

    fun typeIdx(desc: Int): Int {
        for (i in 0 until typeSize) if (dexU32(out, typeOff + 4 * i).toInt() == desc) return i
        return -1
    }
    val channelType = typeIdx(channelDesc)
    val svcType = typeIdx(svcDesc)
    val voidType = typeIdx(shortyV)
    require(channelType >= 0 && svcType >= 0 && voidType >= 0) {
        "SDK dex 缺少 Channel/WifiP2pService/V type_id"
    }

    // proto ()V：shorty="V"，返回 void，无参数（parameters_off 为 0/NO_INDEX）
    var voidProto = -1
    var protoCount = 0
    for (i in 0 until protoSize) {
        val o = protoOff + 12 * i
        if (dexU32(out, o).toInt() == shortyV && dexU32(out, o + 4).toInt() == voidType) {
            val params = dexU32(out, o + 8)
            if (params == 0L || params == 0xFFFFFFFFL) { voidProto = i; protoCount++ }
        }
    }
    require(protoCount == 1) { "SDK dex ()V proto_id 命中 $protoCount 个（SDK 版本变了？）" }

    // method_id_item：class_idx u16 | proto_idx u16 | name_idx u32
    fun findMethod(cls: Int, name: Int, proto: Int): List<Int> {
        val hits = mutableListOf<Int>()
        for (i in 0 until methSize) {
            val o = methOff + 8 * i
            if (dexU16(out, o) == cls && dexU16(out, o + 2) == proto && dexU32(out, o + 4).toInt() == name) {
                hits += i
            }
        }
        return hits
    }
    val closeIds = findMethod(channelType, closeStr, voidProto)
    val initIds = findMethod(svcType, initName, voidProto)
    require(closeIds.size == 1) { "SDK dex Channel.close method_id 命中 ${closeIds.size} 个（SDK 版本变了？）" }
    require(initIds.size == 1) { "SDK dex WifiP2pService.initialize method_id 命中 ${initIds.size} 个（SDK 版本变了？）" }
    val closeIdx = closeIds[0]
    val initIdx = initIds[0]

    // class_defs（32B）→ class_data → WifiP2pService.initialize 的 code_off
    var codeOff = -1
    for (i in 0 until classSize) {
        val o = classOff + 32 * i
        if (dexU32(out, o).toInt() == svcType) {
            val dataOff = dexU32(out, o + 24).toInt()
            if (dataOff != 0) {
                var p = dataOff
                val (sf, q1) = dexUleb(out, p); p = q1
                val (inf, q2) = dexUleb(out, p); p = q2
                val (dm, q3) = dexUleb(out, p); p = q3
                val (vm, q4) = dexUleb(out, p); p = q4
                var fields = (sf + inf).toInt()
                for (f in 0 until fields) {
                    val (_, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                }
                var methods = (dm + vm).toInt()
                var cur = 0
                for (m in 0 until methods) {
                    val (diff, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                    val (code, c) = dexUleb(out, p); p = c
                    cur += diff.toInt()
                    if (cur == initIdx) { codeOff = code.toInt(); break }
                }
            }
            break
        }
    }
    require(codeOff > 0) { "SDK dex 未找到 WifiP2pService.initialize 的 code_off" }

    // code_item 头 16B；insns_size 以 16 位为单位。
    val insnsOff = codeOff + 16
    val insnsEnd = insnsOff + dexU32(out, codeOff + 12).toInt() * 2
    val lo = closeIdx and 0xFF
    val hi = (closeIdx ushr 8) and 0xFF
    var site = -1
    var hits = 0
    var i = insnsOff
    while (i + 4 <= insnsEnd) {
        if ((out[i].toInt() and 0xFF) == 0x6E &&
            (out[i + 2].toInt() and 0xFF) == lo && (out[i + 3].toInt() and 0xFF) == hi) {
            site = i
            hits++
        }
        i++
    }
    require(hits == 1 && site >= 0) { "SDK dex Channel.close 指令命中 $hits 个（SDK 版本变了？）" }

    // 6 字节整体替换：const/4 v0, #+0（12 00）+ 4× nop（00×4）。
    // v0 被清成 null；后续 iput 把 mChannel 置空、SDK 重建 channel，净效果
    // 与原逻辑一致；且不触碰任何 method_id，杜绝跨包可见性 IllegalAccessError。
    out[site] = 0x12
    out[site + 1] = 0x00
    out[site + 2] = 0x00
    out[site + 3] = 0x00
    out[site + 4] = 0x00
    out[site + 5] = 0x00
    logger.lifecycle(">>> SDK dex: WifiP2pService.initialize 的 Channel.close()V -> const/4 v0,0 + nop (site=0x${site.toString(16)}, method_id $closeIdx 不变)")
}

/**
 * 把 ShareLinkService.startServices() 里唯一一条 invoke-direct
 * startAOAConnectManager()V 定点改写为 6×nop（GitHub issue #1：32 位 Android ≤6
 * 的 libc 缺 __aeabi_memcpy 等 LIBC_N 符号，libusbio.so dlopen 抛 UnsatisfiedLinkError，
 * onBind 全链无 try/catch → 启动即崩）。
 *
 * 与 Channel.close 补丁同手法：只改指令字节，不动任何 id 表 → 零偏移变化。
 * 区别有二：
 *  - 这里用纯 nop 而非 const/4 v0,0 —— startServices 的 v0 就是 p0(this)，
 *    没有「顺带清寄存器」的语义需求，纯 nop 零副作用最稳；
 *  - startAOAConnectManager 在 SDK dex 内有定义，不能像 Byte.toUnsignedInt 那样
 *    重定向 method_id 的 class_idx（定义一致性会被 verifier 拒载），只能 NOP 调用点。
 *
 * AOA 初始化的恢复由 app 侧 AoaStartupGuard 负责：onInitSuccess 后先探测
 * System.loadLibrary("usbio")，成功才 bind ShareLinkService、经 stub.this$0 反射
 * 补调本方法；失败则永久跳过，无线 CarLink 不受影响。方法定义本身保留（反射目标）。
 * 定位全部按内容查表（class/name/proto 三元组 + 完整 6 字节指令模式），
 * SDK 换版本后结构变化直接 GradleException 报错，不会静默打错字节。
 */
fun patchAoaStartupCall(out: ByteArray) {
    val strOff = dexU32(out, 0x3C).toInt()
    val strSize = dexU32(out, 0x38).toInt()
    val typeOff = dexU32(out, 0x44).toInt()
    val typeSize = dexU32(out, 0x40).toInt()
    val protoOff = dexU32(out, 0x4C).toInt()
    val protoSize = dexU32(out, 0x48).toInt()
    val methOff = dexU32(out, 0x5C).toInt()
    val methSize = dexU32(out, 0x58).toInt()
    val classOff = dexU32(out, 0x64).toInt()
    val classSize = dexU32(out, 0x60).toInt()

    fun strIdx(s: String): Int {
        for (i in 0 until strSize) if (dexString(out, strOff, i) == s) return i
        return -1
    }
    val startAoaName = strIdx("startAOAConnectManager")
    val startSvcName = strIdx("startServices")
    val svcDesc = strIdx("Lcom/share/connect/ShareLinkService;")
    val shortyV = strIdx("V")
    require(startAoaName >= 0 && startSvcName >= 0 && svcDesc >= 0 && shortyV >= 0) {
        "SDK dex 缺少补丁所需字符串（SDK 版本变了？）"
    }

    fun typeIdx(desc: Int): Int {
        for (i in 0 until typeSize) if (dexU32(out, typeOff + 4 * i).toInt() == desc) return i
        return -1
    }
    val svcType = typeIdx(svcDesc)
    val voidType = typeIdx(shortyV)
    require(svcType >= 0 && voidType >= 0) { "SDK dex 缺少 ShareLinkService/V type_id" }

    // proto ()V：shorty="V"，返回 void，无参数
    var voidProto = -1
    var protoCount = 0
    for (i in 0 until protoSize) {
        val o = protoOff + 12 * i
        if (dexU32(out, o).toInt() == shortyV && dexU32(out, o + 4).toInt() == voidType) {
            val params = dexU32(out, o + 8)
            if (params == 0L || params == 0xFFFFFFFFL) { voidProto = i; protoCount++ }
        }
    }
    require(protoCount == 1) { "SDK dex ()V proto_id 命中 $protoCount 个（SDK 版本变了？）" }

    fun findMethod(cls: Int, name: Int, proto: Int): List<Int> {
        val hits = mutableListOf<Int>()
        for (i in 0 until methSize) {
            val o = methOff + 8 * i
            if (dexU16(out, o) == cls && dexU16(out, o + 2) == proto && dexU32(out, o + 4).toInt() == name) {
                hits += i
            }
        }
        return hits
    }
    val aoaIds = findMethod(svcType, startAoaName, voidProto)
    val svcIds = findMethod(svcType, startSvcName, voidProto)
    require(aoaIds.size == 1) { "SDK dex startAOAConnectManager method_id 命中 ${aoaIds.size} 个（SDK 版本变了？）" }
    require(svcIds.size == 1) { "SDK dex startServices method_id 命中 ${svcIds.size} 个（SDK 版本变了？）" }
    val aoaIdx = aoaIds[0]
    val svcIdx = svcIds[0]

    // class_defs（32B）→ class_data → ShareLinkService.startServices 的 code_off
    var codeOff = -1
    for (i in 0 until classSize) {
        val o = classOff + 32 * i
        if (dexU32(out, o).toInt() == svcType) {
            val dataOff = dexU32(out, o + 24).toInt()
            if (dataOff != 0) {
                var p = dataOff
                val (sf, q1) = dexUleb(out, p); p = q1
                val (inf, q2) = dexUleb(out, p); p = q2
                val (dm, q3) = dexUleb(out, p); p = q3
                val (vm, q4) = dexUleb(out, p); p = q4
                val fields = (sf + inf).toInt()
                for (f in 0 until fields) {
                    val (_, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                }
                val methods = (dm + vm).toInt()
                var cur = 0
                for (m in 0 until methods) {
                    val (diff, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                    val (code, c) = dexUleb(out, p); p = c
                    cur += diff.toInt()
                    if (cur == svcIdx) { codeOff = code.toInt(); break }
                }
            }
            break
        }
    }
    require(codeOff > 0) { "SDK dex 未找到 ShareLinkService.startServices 的 code_off" }

    // code_item 头 16B；insns_size 以 16 位为单位。
    // 目标指令：invoke-direct {v0}, startAOAConnectManager@aoaIdx
    //   = 70 10 <lo> <hi> 00 00（A=1,G=0；p0=v0；完整 6 字节模式，比只配 opcode+idx 更严）
    val insnsOff = codeOff + 16
    val insnsEnd = insnsOff + dexU32(out, codeOff + 12).toInt() * 2
    val lo = aoaIdx and 0xFF
    val hi = (aoaIdx ushr 8) and 0xFF
    var site = -1
    var hits = 0
    var i = insnsOff
    while (i + 6 <= insnsEnd) {
        if ((out[i].toInt() and 0xFF) == 0x70 && (out[i + 1].toInt() and 0xFF) == 0x10 &&
            (out[i + 2].toInt() and 0xFF) == lo && (out[i + 3].toInt() and 0xFF) == hi &&
            out[i + 4] == 0.toByte() && out[i + 5] == 0.toByte()) {
            site = i
            hits++
        }
        i++
    }
    require(hits == 1 && site >= 0) { "SDK dex startAOAConnectManager 调用指令命中 $hits 个（SDK 版本变了？）" }

    // 6 字节整体替换为 3×nop：零寄存器副作用，调用消失；方法定义保留供反射补调。
    for (k in 0 until 6) out[site + k] = 0
    logger.lifecycle(">>> SDK dex: ShareLinkService.startServices 的 startAOAConnectManager()V -> 6×nop (site=0x${site.toString(16)}, method_id $aoaIdx 保留)")
}

/**
 * 把 AudioPlayerMgr.handleLossAudioFocus(...) 里仅有的两条
 * invoke-virtual UCarAdapter;->sendKeyEvent(...)Z（MEDIA_PAUSE 的 DOWN 与 UP）
 * 定点改写为 6×nop：丢焦点只 pause 本地播放器，**不再替手机按 PAUSE**。
 *
 * 为什么必须动它（2026-12-19 实车取证，iCAR03/微车流）：
 *  - 车机本地音源（微车流 com.tencent.wecarflow 的 BtBrowserClient、爱趣听、
 *    车机自己的锁屏/解锁提示音）以 GAIN 抢焦点时，SDK 的音乐轨收到永久 LOSS；
 *  - handleLossAudioFocus 对 focusGain==1 且非瞬时的丢失，会向手机代发一对
 *    KEY_CODE_MEDIA_PAUSE —— 手机音乐真被暂停；
 *  - 车机侧随后把 PLAY 补回去（自动恢复），AVRCP 播放状态一翻转，微车流的
 *    蓝牙源又来抢一次焦点 → 再 LOSS → 再 PAUSE —— 用户看到的就是
 *    「锁屏暂停 → 几秒后恢复 → 又暂停」的乒乓循环（08:48:17 / 08:48:24 两次
 *    wecarflow requestAudioFocus(GAIN) 与 SDK 音乐 LOSS 逐条对上）。
 *  - NOP 掉这两条后：手机不再被按停 → 播放状态不翻转 → 没有下一轮抢焦点；
 *    丢焦点期间音频帧被 SDK 丢弃（本地静音），看门狗补 allowGainAudioFocus 后
 *    下一帧重新申请焦点、声音自动回来 —— 车机本地抢焦点退化成一次短暂压低。
 *
 * 通话语义由 app 侧补齐：modem/VoIP 通话开始时 IccoaManager 自己发一对 PAUSE
 * （通话中的暂停是应该的），与原 SDK 行为一致。
 *
 * 与 Channel.close / startAOAConnectManager 补丁同手法：只改指令字节，不动任何
 * id 表 → 零偏移变化。sendKeyEvent 方法定义保留（方控转发照用）。
 * 定位按 class/name 查表 + opcode 0x6E + method_idx 全模式，SDK 换版本直接
 * GradleException 报错，不会静默打错字节。
 */
fun patchAudioLossPauseKey(out: ByteArray) {
    val strOff = dexU32(out, 0x3C).toInt()
    val strSize = dexU32(out, 0x38).toInt()
    val typeOff = dexU32(out, 0x44).toInt()
    val typeSize = dexU32(out, 0x40).toInt()
    val methOff = dexU32(out, 0x5C).toInt()
    val methSize = dexU32(out, 0x58).toInt()
    val classOff = dexU32(out, 0x64).toInt()
    val classSize = dexU32(out, 0x60).toInt()

    fun strIdx(s: String): Int {
        for (i in 0 until strSize) if (dexString(out, strOff, i) == s) return i
        return -1
    }
    val mgrDesc = strIdx("Lcom/ucar/vehiclesdk/player/AudioPlayerMgr;")
    val adapterDesc = strIdx("Lcom/ucar/vehiclesdk/UCarAdapter;")
    val lossName = strIdx("handleLossAudioFocus")
    val sendName = strIdx("sendKeyEvent")
    require(mgrDesc >= 0 && adapterDesc >= 0 && lossName >= 0 && sendName >= 0) {
        "SDK dex 缺少 AudioPlayerMgr/sendKeyEvent 补丁所需字符串（SDK 版本变了？）"
    }

    fun typeIdx(desc: Int): Int {
        for (i in 0 until typeSize) if (dexU32(out, typeOff + 4 * i).toInt() == desc) return i
        return -1
    }
    val mgrType = typeIdx(mgrDesc)
    val adapterType = typeIdx(adapterDesc)
    require(mgrType >= 0 && adapterType >= 0) { "SDK dex 缺少 AudioPlayerMgr/UCarAdapter type_id" }

    // 只按 class_idx + name_idx 找（不锁 proto：sendKeyEvent 在 UCarAdapter 只有一个定义，
    // handleLossAudioFocus 在 AudioPlayerMgr 只有一个定义，命中数必须各为 1）。
    fun findMethodIdx(cls: Int, name: Int): List<Int> {
        val hits = mutableListOf<Int>()
        for (i in 0 until methSize) {
            val o = methOff + 8 * i
            if (dexU16(out, o) == cls && dexU32(out, o + 4).toInt() == name) hits += i
        }
        return hits
    }
    val lossIds = findMethodIdx(mgrType, lossName)
    val sendIds = findMethodIdx(adapterType, sendName)
    require(lossIds.size == 1) { "SDK dex handleLossAudioFocus method_id 命中 ${lossIds.size} 个（SDK 版本变了？）" }
    require(sendIds.size == 1) { "SDK dex UCarAdapter.sendKeyEvent method_id 命中 ${sendIds.size} 个（SDK 版本变了？）" }
    val lossIdx = lossIds[0]
    val sendIdx = sendIds[0]

    // class_defs（32B）→ class_data → AudioPlayerMgr.handleLossAudioFocus 的 code_off
    var codeOff = -1
    for (i in 0 until classSize) {
        val o = classOff + 32 * i
        if (dexU32(out, o).toInt() == mgrType) {
            val dataOff = dexU32(out, o + 24).toInt()
            if (dataOff != 0) {
                var p = dataOff
                val (sf, q1) = dexUleb(out, p); p = q1
                val (inf, q2) = dexUleb(out, p); p = q2
                val (dm, q3) = dexUleb(out, p); p = q3
                val (vm, q4) = dexUleb(out, p); p = q4
                val fields = (sf + inf).toInt()
                for (f in 0 until fields) {
                    val (_, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                }
                val methods = (dm + vm).toInt()
                var cur = 0
                for (m in 0 until methods) {
                    val (diff, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                    val (code, c) = dexUleb(out, p); p = c
                    cur += diff.toInt()
                    if (cur == lossIdx) { codeOff = code.toInt(); break }
                }
            }
            break
        }
    }
    require(codeOff > 0) { "SDK dex 未找到 AudioPlayerMgr.handleLossAudioFocus 的 code_off" }

    // code_item 头 16B；insns_size 以 16 位为单位。
    // 目标指令：invoke-virtual {v..}, UCarAdapter;->sendKeyEvent(...)Z
    //   = 6E xx <lo> <hi> xx xx（A=4 寄存器在次高半字节，寄存器序不锁，只锁 opcode+method_idx）。
    // handleLossAudioFocus 里恰好两条（MEDIA_PAUSE 的 DOWN 与 UP）。
    val insnsOff = codeOff + 16
    val insnsEnd = insnsOff + dexU32(out, codeOff + 12).toInt() * 2
    val lo = sendIdx and 0xFF
    val hi = (sendIdx ushr 8) and 0xFF
    val sites = mutableListOf<Int>()
    var i = insnsOff
    while (i + 6 <= insnsEnd) {
        if ((out[i].toInt() and 0xFF) == 0x6E &&
            (out[i + 2].toInt() and 0xFF) == lo && (out[i + 3].toInt() and 0xFF) == hi) {
            sites += i
        }
        i++
    }
    require(sites.size == 2) {
        "SDK dex handleLossAudioFocus 内 sendKeyEvent 调用命中 ${sites.size} 个（应为 2，SDK 版本变了？）"
    }

    // 每条 6 字节 → 3×nop：调用消失，寄存器零副作用（invoke-static getInstance 与
    // sget-object 留在原分支里，未消费的返回值对 verifier 合法）。
    for (site in sites) {
        for (k in 0 until 6) out[site + k] = 0
    }
    logger.lifecycle(">>> SDK dex: AudioPlayerMgr.handleLossAudioFocus 的 2×sendKeyEvent(MEDIA_PAUSE) -> 6×nop×2 (sites=0x" +
        sites.joinToString(",") { it.toString(16) } + ", method_id $sendIdx 保留)")
}

/**
 * 在 class_data 里按 method_idx 找 code_off（class_defs → class_data → encoded_method 的
 * diff 序）。与 Channel.close / startAOAConnectManager 补丁里内联的那份逻辑等价，
 * 抽出来给第五个补丁共用，不动旧补丁。
 */
fun dexFindCodeOff(out: ByteArray, classTypeIdx: Int, methodIdx: Int): Int {
    val classOff = dexU32(out, 0x64).toInt()
    val classSize = dexU32(out, 0x60).toInt()
    for (i in 0 until classSize) {
        val o = classOff + 32 * i
        if (dexU32(out, o).toInt() == classTypeIdx) {
            val dataOff = dexU32(out, o + 24).toInt()
            if (dataOff != 0) {
                var p = dataOff
                val (sf, q1) = dexUleb(out, p); p = q1
                val (inf, q2) = dexUleb(out, p); p = q2
                val (dm, q3) = dexUleb(out, p); p = q3
                val (vm, q4) = dexUleb(out, p); p = q4
                val fields = (sf + inf).toInt()
                for (f in 0 until fields) {
                    val (_, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                }
                val methods = (dm + vm).toInt()
                var cur = 0
                for (m in 0 until methods) {
                    val (diff, a) = dexUleb(out, p); p = a
                    val (_, b) = dexUleb(out, p); p = b
                    val (code, c) = dexUleb(out, p); p = c
                    cur += diff.toInt()
                    if (cur == methodIdx) return code.toInt()
                }
            }
            break
        }
    }
    return -1
}

/**
 * 把 AudioPlayerMgr.ignoreRequestAudioFocusIfNeeded() 的丢帧窗口常量
 * OTHER_IGNORE_DATA_DURATION_WHEN_LOSS_FOCUS（2000ms，静态 final，javac 直接内联）
 * 定点改写为 500ms：const/16 vX, #2000（13 xx D0 07）→ #500（13 xx F4 01）。
 *
 * 为什么动它：这个窗口是「丢焦点后，这段时间内连焦点都不申请、直接丢帧」的静默期。
 * 原本 2 秒是给「真被通话/用户切源挤掉焦点」的保守缓冲；但 NOP 掉 PAUSE 代发之后，
 * 车机本地音源的短暂抢焦点不再按停手机（播放状态不翻转、不会诱发下一轮抢焦点），
 * 静音期只剩「等窗口过了重新申请焦点」这一件事 —— 2 秒纯白等。500ms 足够让系统
 * 把焦点交接处理完（丢失回调 → 通知双方 → 栈更新），配合 app 侧 600ms 的快速补闩，
 * 实车恢复时间从 2~3 秒压到 1 秒内。
 *
 * 只改字面量（2 字节），指令长度、寄存器分配都不变 → 零偏移变化。
 * OPPO 分支的 10000ms（0x2710）不在此模式内，不受影响。
 * 定位按 class/name 查表 + const/16 字面量全模式，SDK 换版本直接报错。
 */
fun patchAudioLossIgnoreWindow(out: ByteArray) {
    val strOff = dexU32(out, 0x3C).toInt()
    val strSize = dexU32(out, 0x38).toInt()
    val typeOff = dexU32(out, 0x44).toInt()
    val typeSize = dexU32(out, 0x40).toInt()
    val methOff = dexU32(out, 0x5C).toInt()
    val methSize = dexU32(out, 0x58).toInt()

    fun strIdx(s: String): Int {
        for (i in 0 until strSize) if (dexString(out, strOff, i) == s) return i
        return -1
    }
    val mgrDesc = strIdx("Lcom/ucar/vehiclesdk/player/AudioPlayerMgr;")
    val ignoreName = strIdx("ignoreRequestAudioFocusIfNeeded")
    require(mgrDesc >= 0 && ignoreName >= 0) {
        "SDK dex 缺少 ignoreRequestAudioFocusIfNeeded 补丁所需字符串（SDK 版本变了？）"
    }
    fun typeIdx(desc: Int): Int {
        for (i in 0 until typeSize) if (dexU32(out, typeOff + 4 * i).toInt() == desc) return i
        return -1
    }
    val mgrType = typeIdx(mgrDesc)
    require(mgrType >= 0) { "SDK dex 缺少 AudioPlayerMgr type_id" }
    val hits = mutableListOf<Int>()
    for (i in 0 until methSize) {
        val o = methOff + 8 * i
        if (dexU16(out, o) == mgrType && dexU32(out, o + 4).toInt() == ignoreName) hits += i
    }
    require(hits.size == 1) {
        "SDK dex ignoreRequestAudioFocusIfNeeded method_id 命中 ${hits.size} 个（SDK 版本变了？）"
    }
    val codeOff = dexFindCodeOff(out, mgrType, hits[0])
    require(codeOff > 0) { "SDK dex 未找到 ignoreRequestAudioFocusIfNeeded 的 code_off" }

    // const/16 vX, #int 2000：13 xx D0 07（21s 格式：opcode + 寄存器 + 16 位字面量）。
    val insnsOff = codeOff + 16
    val insnsEnd = insnsOff + dexU32(out, codeOff + 12).toInt() * 2
    val sites = mutableListOf<Int>()
    var i = insnsOff
    while (i + 4 <= insnsEnd) {
        if ((out[i].toInt() and 0xFF) == 0x13 &&
            (out[i + 2].toInt() and 0xFF) == 0xD0 && (out[i + 3].toInt() and 0xFF) == 0x07) {
            sites += i
        }
        i++
    }
    // javac 大概率只内联一次（赋值给局部 duration 后复用）；万一复用失败内联两次也全改。
    require(sites.isNotEmpty() && sites.size <= 2) {
        "SDK dex 丢帧窗口常量 2000 命中 ${sites.size} 个（预期 1~2，SDK 版本变了？）"
    }
    for (site in sites) {
        out[site + 2] = 0xF4.toByte()   // 500 = 0x01F4
        out[site + 3] = 0x01
    }
    logger.lifecycle(">>> SDK dex: AudioPlayerMgr 丢帧窗口 2000ms -> 500ms (${sites.size} 处 const/16)（OPPO 分支 10000ms 不变）")
}

/**
 * ShareLink 绑定超时放宽（#2 Unisoc SC9863A / Android 10「重新打开车机」）。
 *
 * UCarAdapter 的 init lambda 在 initConnectProxy() 发起 ShareLinkService 绑定后，用
 * mShareLinkLatch.await(3000ms) 等 onShareLinkServiceConnected。低端慢芯片 bindService→
 * 连接回调实测 ~3.15s，刚好踩过写死的 3 秒窗口：init 判 ERROR_INIT_FAILED，服务却在
 * ~140ms 后才连上 → SDK 未真正就绪、兜底广播序列号与 SDK 不一致，手机当成两个会话，
 * 一直「重新打开车机」。定点把 const-wide/16 vAA, #3000（16 xx B8 0B）改成 #10000
 * （16 xx 10 27）。10000 仍在 16 位有符号范围，指令长度/寄存器不变 → 零偏移变化。
 * 定位按 class/name 查表 + 方法体内字面量全模式，SDK 换版本直接报错。
 */
fun patchShareLinkInitTimeout(out: ByteArray) {
    val strOff = dexU32(out, 0x3C).toInt()
    val strSize = dexU32(out, 0x38).toInt()
    val typeOff = dexU32(out, 0x44).toInt()
    val typeSize = dexU32(out, 0x40).toInt()
    val methOff = dexU32(out, 0x5C).toInt()
    val methSize = dexU32(out, 0x58).toInt()
    fun strIdx(s: String): Int {
        for (i in 0 until strSize) if (dexString(out, strOff, i) == s) return i
        return -1
    }
    val latchDesc = strIdx("Ljava/util/concurrent/CountDownLatch;")
    val awaitName = strIdx("await")
    require(latchDesc >= 0 && awaitName >= 0) {
        "SDK dex 缺少 CountDownLatch.await 补丁所需字符串（SDK 版本变了？）"
    }
    fun typeIdx(desc: Int): Int {
        for (i in 0 until typeSize) if (dexU32(out, typeOff + 4 * i).toInt() == desc) return i
        return -1
    }
    val latchType = typeIdx(latchDesc)
    require(latchType >= 0) { "SDK dex 缺少 CountDownLatch type_id" }
    // await 有两个重载（await()V / await(J,TimeUnit)Z），都收进来；目标调用点回溯到 3000 的那个唯一。
    val awaitIds = mutableListOf<Int>()
    for (i in 0 until methSize) {
        val o = methOff + 8 * i
        if (dexU16(out, o) == latchType && dexU32(out, o + 4).toInt() == awaitName) awaitIds += i
    }
    require(awaitIds.isNotEmpty()) { "SDK dex 未找到 CountDownLatch.await method_id" }
    // 全 dex 扫 invoke-virtual {..}, await：6e xx <lo> <hi> xx xx；回溯前 12 字节找
    // const-wide/16 vAA, #3000（16 xx B8 0B）。init lambda 的 await(3000ms) 是唯一命中。
    val sites = mutableListOf<Int>()
    for (aid in awaitIds) {
        val lo = aid and 0xFF
        val hi = (aid ushr 8) and 0xFF
        var i = 0
        while (i + 6 <= out.size) {
            if ((out[i].toInt() and 0xFF) == 0x6E &&
                (out[i + 2].toInt() and 0xFF) == lo && (out[i + 3].toInt() and 0xFF) == hi) {
                val from = maxOf(0, i - 12)
                var j = from
                while (j + 4 <= i) {
                    if ((out[j].toInt() and 0xFF) == 0x16 &&
                        (out[j + 2].toInt() and 0xFF) == 0xB8 && (out[j + 3].toInt() and 0xFF) == 0x0B) {
                        sites += j
                    }
                    j++
                }
            }
            i++
        }
    }
    require(sites.size == 1) {
        "SDK dex await(3000ms) 调用点命中 ${sites.size} 个（应为 1，SDK 版本变了？）"
    }
    val site = sites[0]
    out[site + 2] = 0x10.toByte()   // 10000 = 0x2710
    out[site + 3] = 0x27
    logger.lifecycle(">>> SDK dex: UCarAdapter ShareLink init 超时 3000ms -> 10000ms (const-wide/16 site=0x${site.toString(16)})")
}

/**
 * 音乐流焦点独立（2026-12-19 晚，0.8.10）：
 *  1）handleLossAudioFocus 里的 `bean.mHasFocus = false`（iput-boolean）→ 4×nop：
 *     丢焦点后写入门禁 `if (bean.mHasFocus) player.write(data)` 保持放行，数据不再被丢；
 *  2）handleLossAudioFocus 里的 `player.pause()`（invoke-virtual）→ 6×nop：
 *     丢焦点不再暂停本地播放器（否则清了 mHasFocus 也一样静音，且 GAIN 永远不再来）。
 *
 * 为什么这是对的（0.8.9 实车取证）：
 *  - 微车流蓝牙源抢焦点后会反复再抢，我们每次补闩重申请都会点燃下一轮，
 *    拉锯战节拍 0.4~3 秒/轮，音乐「一卡一卡」；
 *  - Android 焦点是协作式的：没焦点 ≠ 系统静音。清 mHasFocus + pause + 丢帧这三件
 *    事全是 SDK 自己干的，NOP 掉之后丢焦点对声音零影响；
 *  - NOP 掉 mHasFocus=false 还有个副产品：SDK 以为自己仍持有焦点，write() 的重申请
 *    分支永远不触发 —— 我们不再参与抢焦点，拉锯战从应用这侧熄火。
 *  - 通话语义不受影响：来电时 app 侧会代发 PAUSE（0.8.8 的补偿逻辑）；
 *    -3（duck）本来就只打日志；-2/-1 走同一个 handleLossAudioFocus，一并 NOP。
 *
 * 已知取舍（记录在案）：用户主动切车机本地音源（收音机/爱趣听）时手机音乐不会被
 * 自动暂停，会继续混音播放，需方控暂停。焦点拉锯战变为不可闻的 binder 噪音。
 * 只改指令字节，不动任何 id 表 → 零偏移变化；定位按 class/name/field 查表 +
 * opcode + id 全模式，SDK 换版本直接 GradleException。
 */
fun patchMusicFocusIndependence(out: ByteArray) {
    val strOff = dexU32(out, 0x3C).toInt()
    val strSize = dexU32(out, 0x38).toInt()
    val typeOff = dexU32(out, 0x44).toInt()
    val typeSize = dexU32(out, 0x40).toInt()
    val protoOff = dexU32(out, 0x4C).toInt()
    val protoSize = dexU32(out, 0x48).toInt()
    val fieldOff = dexU32(out, 0x54).toInt()
    val fieldSize = dexU32(out, 0x50).toInt()
    val methOff = dexU32(out, 0x5C).toInt()
    val methSize = dexU32(out, 0x58).toInt()

    fun strIdx(s: String): Int {
        for (i in 0 until strSize) if (dexString(out, strOff, i) == s) return i
        return -1
    }
    val mgrDesc = strIdx("Lcom/ucar/vehiclesdk/player/AudioPlayerMgr;")
    val stateDesc = strIdx("Lcom/ucar/vehiclesdk/player/AudioPlayerMgr\$AudioFocusState;")
    val playerDesc = strIdx("Lcom/ucar/vehiclesdk/player/AudioPlayerV2;")
    val hasFocusName = strIdx("mHasFocus")
    val boolDesc = strIdx("Z")
    val lossName = strIdx("handleLossAudioFocus")
    val pauseName = strIdx("pause")
    val shortyV = strIdx("V")
    require(mgrDesc >= 0 && stateDesc >= 0 && playerDesc >= 0 && hasFocusName >= 0 &&
        boolDesc >= 0 && lossName >= 0 && pauseName >= 0 && shortyV >= 0) {
        "SDK dex 缺少焦点独立补丁所需字符串（SDK 版本变了？）"
    }

    fun typeIdx(desc: Int): Int {
        for (i in 0 until typeSize) if (dexU32(out, typeOff + 4 * i).toInt() == desc) return i
        return -1
    }
    val mgrType = typeIdx(mgrDesc)
    val stateType = typeIdx(stateDesc)
    val playerType = typeIdx(playerDesc)
    val voidType = typeIdx(shortyV)
    require(mgrType >= 0 && stateType >= 0 && playerType >= 0 && voidType >= 0) {
        "SDK dex 缺少焦点独立补丁所需 type_id"
    }

    // proto ()V
    var voidProto = -1
    var protoCount = 0
    for (i in 0 until protoSize) {
        val o = protoOff + 12 * i
        if (dexU32(out, o).toInt() == shortyV && dexU32(out, o + 4).toInt() == voidType) {
            val params = dexU32(out, o + 8)
            if (params == 0L || params == 0xFFFFFFFFL) { voidProto = i; protoCount++ }
        }
    }
    require(protoCount == 1) { "SDK dex ()V proto_id 命中 $protoCount 个（SDK 版本变了？）" }

    // field_idx：AudioFocusState.mHasFocus（class_idx u16 | type_idx u16 | name_idx u32）
    val boolType = typeIdx(boolDesc)
    var hasFocusField = -1
    var fieldHits = 0
    for (i in 0 until fieldSize) {
        val o = fieldOff + 8 * i
        if (dexU16(out, o) == stateType && dexU16(out, o + 2) == boolType &&
            dexU32(out, o + 4).toInt() == hasFocusName) {
            hasFocusField = i
            fieldHits++
        }
    }
    require(fieldHits == 1) { "SDK dex mHasFocus field_id 命中 $fieldHits 个（SDK 版本变了？）" }

    // method_idx：handleLossAudioFocus（AudioPlayerMgr 内唯一）与 AudioPlayerV2.pause()V
    fun findMethodIdx(cls: Int, name: Int, proto: Int = -1): List<Int> {
        val hits = mutableListOf<Int>()
        for (i in 0 until methSize) {
            val o = methOff + 8 * i
            if (dexU16(out, o) == cls && dexU32(out, o + 4).toInt() == name &&
                (proto < 0 || dexU16(out, o + 2) == proto)) hits += i
        }
        return hits
    }
    val lossIds = findMethodIdx(mgrType, lossName)
    val pauseIds = findMethodIdx(playerType, pauseName, voidProto)
    require(lossIds.size == 1) { "SDK dex handleLossAudioFocus 命中 ${lossIds.size} 个（SDK 版本变了？）" }
    require(pauseIds.size == 1) { "SDK dex AudioPlayerV2.pause 命中 ${pauseIds.size} 个（SDK 版本变了？）" }
    val lossIdx = lossIds[0]
    val pauseIdx = pauseIds[0]

    val codeOff = dexFindCodeOff(out, mgrType, lossIdx)
    require(codeOff > 0) { "SDK dex 未找到 handleLossAudioFocus 的 code_off" }
    val insnsOff = codeOff + 16
    val insnsEnd = insnsOff + dexU32(out, codeOff + 12).toInt() * 2

    // 1) iput-boolean vX, vY, mHasFocus：5C xx <fldLo> <fldHi> → 2×nop
    val fldLo = hasFocusField and 0xFF
    val fldHi = (hasFocusField ushr 8) and 0xFF
    var iputSite = -1
    var iputHits = 0
    var i = insnsOff
    while (i + 4 <= insnsEnd) {
        if ((out[i].toInt() and 0xFF) == 0x5C &&
            (out[i + 2].toInt() and 0xFF) == fldLo && (out[i + 3].toInt() and 0xFF) == fldHi) {
            iputSite = i
            iputHits++
        }
        i++
    }
    require(iputHits == 1 && iputSite >= 0) {
        "SDK dex handleLossAudioFocus 内 mHasFocus 置 false 命中 $iputHits 个（应为 1，SDK 版本变了？）"
    }
    for (k in 0 until 4) out[iputSite + k] = 0

    // 2) invoke-virtual AudioPlayerV2.pause()V：6E xx <lo> <hi> → 3×nop
    val pLo = pauseIdx and 0xFF
    val pHi = (pauseIdx ushr 8) and 0xFF
    var pauseSite = -1
    var pauseHits = 0
    i = insnsOff
    while (i + 6 <= insnsEnd) {
        if ((out[i].toInt() and 0xFF) == 0x6E &&
            (out[i + 2].toInt() and 0xFF) == pLo && (out[i + 3].toInt() and 0xFF) == pHi) {
            pauseSite = i
            pauseHits++
        }
        i++
    }
    require(pauseHits == 1 && pauseSite >= 0) {
        "SDK dex handleLossAudioFocus 内 player.pause() 命中 $pauseHits 个（应为 1，SDK 版本变了？）"
    }
    for (k in 0 until 6) out[pauseSite + k] = 0

    logger.lifecycle(">>> SDK dex: 音乐流焦点独立 —— mHasFocus=false 与 player.pause() 均已 nop" +
        " (iput=0x${iputSite.toString(16)}, pause=0x${pauseSite.toString(16)})")
}

// SDK 根目录探测顺序：ANDROID_HOME / ANDROID_SDK_ROOT 环境变量 → local.properties 的 sdk.dir
// → 用户目录下默认的 Android/Sdk。
// （Windows 侧原先在此硬编码回退到 C:/Users/Administrator/AppData/Local/Android/Sdk，
//   换机器/换系统一律失效；改成跨平台探测，本机为 /home/administrator/Android/Sdk。）
val iccoaSdkFallback = file(System.getProperty("user.home")).resolve("Android/Sdk")
val iccoaSdkHome = listOfNotNull(
    System.getenv("ANDROID_HOME")?.let { file(it) },
    System.getenv("ANDROID_SDK_ROOT")?.let { file(it) },
    Properties().let { p ->
        val lp = rootProject.file("local.properties")
        if (lp.exists()) {
            InputStreamReader(FileInputStream(lp), Charsets.UTF_8).use { s -> p.load(s) }
        }
        p.getProperty("sdk.dir")?.let { file(it) }
    },
    iccoaSdkFallback,
).firstOrNull { it.exists() } ?: iccoaSdkFallback
val iccoaBuildToolsDir = iccoaSdkHome.resolve("build-tools").listFiles()
    ?.filter { it.isDirectory }
    // Windows 侧可执行文件带 .exe 后缀，跨平台两种名字都探测（原版只认 Linux 名，
    // 在 Windows 上会全部漏检回落到不存在的 34.0.0，注入任务的 zipalign 随即失败）。
    ?.filter { (it.resolve("zipalign").exists() || it.resolve("zipalign.exe").exists()) && it.resolve("lib/apksigner.jar").exists() }
    ?.maxByOrNull { it.name }
    ?: iccoaSdkHome.resolve("build-tools/34.0.0")
val iccoaZipalignName = if (System.getProperty("os.name").lowercase().contains("win")) "zipalign.exe" else "zipalign"
val iccoaZipalign = iccoaBuildToolsDir.resolve(iccoaZipalignName)
val iccoaApksignerJar = iccoaBuildToolsDir.resolve("lib/apksigner.jar")
val iccoaDebugKeystore = file(System.getProperty("user.home")).resolve(".android/debug.keystore")

/**
 * 等长字符串替换后 string_ids 不再升序：'Lcom/qplay/aB64xx;' ('c') 排在 'Ljava/util/Arrays;' ('j') 之前。
 * ART 的 DexFileVerifier 强制 string_ids 升序，乱序 → 整个 classesN.dex 拒载 → SDK 全部类
 * ClassNotFoundException（0.3.9/0.3.10 在所有机型上「打开就崩」的根因，0.3.7 无 patch 不受影响）。
 * 字节级自检（checksum/signature/引用计数）验不出这种结构问题 —— 必须 D8 重写。
 * D8 重写同时：重排全部 id 表并重算校验；对默认接口方法 desugar（--min-api 16），
 * 顺带把 SDK dex 修好到 API 23 设备（default methods 原生支持是 API 24+）也能加载。
 */
fun rewriteWithD8(patched: ByteArray): ByteArray {
    val d8Jar = iccoaBuildToolsDir.resolve("lib/d8.jar")
    require(d8Jar.exists()) { "找不到 d8.jar: $d8Jar（需要 build-tools ≥ 24）" }
    val javaBin = File(System.getProperty("java.home"), "bin").let { bin ->
        listOf("java.exe", "java").map { File(bin, it) }.firstOrNull { it.exists() } ?: File(bin, "java")
    }
    val tmpDir = createTempDir("miauto-dex")
    try {
        val inDex = File(tmpDir, "patched.dex").apply { writeBytes(patched) }
        val outDir = File(tmpDir, "out").apply { mkdirs() }
        val proc = ProcessBuilder(
            javaBin.absolutePath, "-cp", d8Jar.absolutePath, "com.android.tools.r8.D8",
            "--release", "--min-api", "16", "--output", outDir.absolutePath, inDex.absolutePath,
        ).redirectErrorStream(true).start()
        val log = proc.inputStream.readBytes().toString(Charsets.UTF_8)
        val code = proc.waitFor()
        if (code != 0) throw GradleException("D8 重写 SDK dex 失败 (exit $code):\n$log")
        val rewritten = File(outDir, "classes.dex").takeIf { it.exists() }?.readBytes()
            ?: throw GradleException("D8 未产出 classes.dex:\n$log")
        // 自检：旧引用必须清零，新引用必须存在（d8 成功 ≠ 替换成功，兜底防 SDK 换版）
        if (indexOfBytes(rewritten, "Ljava/util/Base64".toByteArray(), 0) >= 0)
            throw GradleException("D8 重写后仍存在 Ljava/util/Base64 引用")
        if (indexOfBytes(rewritten, "Lcom/qplay/aB64xx".toByteArray(), 0) < 0)
            throw GradleException("D8 重写后丢失 com.qplay.aB64xx 引用")
        logger.lifecycle(">>> SDK dex D8 重写完成: ${patched.size}B -> ${rewritten.size}B")
        return rewritten
    } finally {
        tmpDir.deleteRecursively()
    }
}

val sdkDexBytes: ByteArray = if (sdkDex.exists()) rewriteWithD8(patchSdkDex(sdkDex.readBytes())) else ByteArray(0)

val injectIccoaDex = tasks.register("injectIccoaDex") {
    group = "build"
    description = "Appends the ICCOA CarLink SDK dex into the APKs and re-signs them"
    onlyIf { sdkDex.exists() }
    doLast {
        val apkRoot = layout.buildDirectory.dir("outputs/apk").get().asFile
        val apks = (apkRoot.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            // debug *and* release: a release APK needs the SDK dex just as much, and
            // modifying the zip invalidates whatever AGP signed, so it is re-signed below.
            .flatMap { flavor -> (flavor.listFiles() ?: emptyArray()).filter {
                it.isDirectory && (it.name == "debug" || it.name == "release")
            } }
            .flatMap { buildTypeDir -> (buildTypeDir.listFiles() ?: emptyArray()).filter {
                it.isFile && it.name.endsWith(".apk") &&
                    !it.name.endsWith("-injected.apk") && !it.name.endsWith("-aligned.apk")
            } }
        require(apks.isNotEmpty()) { "未找到 APK：先运行 assembleGithubDebug / assembleGithubRelease" }

        // Signing material for the release variant is resolved here (rather than reusing
        // android.signingConfigs) so a missing/misconfigured key.properties degrades into a
        // loud warning instead of an exec() crash mid-build.
        val releaseKeyProps = rootProject.file("key.properties").takeIf { it.exists() }?.let { kf ->
            Properties().apply {
                InputStreamReader(FileInputStream(kf), Charsets.UTF_8).use { s -> load(s) }
            }
        }
        val releaseKeystore = releaseKeyProps?.getProperty("storeFile")?.let { declared ->
            listOf(rootProject.file(declared), file(declared)).firstOrNull { it.exists() }
        }

        apks.forEach { apk ->
            val isRelease = apk.parentFile?.name == "release"
            val base = apk.name.removeSuffix(".apk")
            val tmpInjected = File(apk.parentFile, "$base-injected.apk")
            val tmpAligned = File(apk.parentFile, "$base-aligned.apk")

            // --- 1. 追加 classesN.dex（保留原压缩方式 + 剥离 META-INF 签名）---
            val zin = ZipFile(apk)
            val entries = zin.entries().toList()

            // ★ 幂等保护：这是个 finalizer，每次 build 都会跑；若 APK 里已有历史注入副本
            //   （内容与 SDK dex 逐字节相同的 classesN.dex），必须先剔除，否则会再追加一份，
            //   APK 每 build 膨胀一次（曾出现 classes5 + classes6 两份 SDK）。
            val staleCopies = entries.filter { e ->
                e.name.matches(Regex("classes\\d+\\.dex")) &&
                    e.size == sdkDexBytes.size.toLong() &&
                    zin.getInputStream(e).readBytes().contentEquals(sdkDexBytes)
            }.map { it.name }.toSet()
            if (staleCopies.isNotEmpty()) {
                logger.lifecycle(">>> [${apk.name}] 移除历史注入副本: ${staleCopies.joinToString(", ")}")
            }
            val kept = entries.filter { it.name !in staleCopies }
            val existing = kept.map { it.name }.toSet()
            var n = 2
            while (existing.contains("classes$n.dex")) n++
            val newName = "classes$n.dex"
            BufferedOutputStream(FileOutputStream(tmpInjected)).use { bos ->
                val zout = ZipOutputStream(bos)
                for (e in kept) {
                    val fn = e.name
                    if (fn.startsWith("META-INF/") &&
                        (fn.endsWith(".RSA") || fn.endsWith(".SF") || fn.endsWith(".MF") ||
                         fn.endsWith(".DSA") || fn.endsWith(".EC"))) continue
                    val data = zin.getInputStream(e).readBytes()
                    val ne = ZipEntry(fn)
                    ne.method = e.method
                    ne.size = e.size
                    ne.crc = e.crc
                    ne.time = e.time
                    // STORED 必须 compressedSize == size；DEFLATED 不能预设（重压后大小会变）。
                    if (e.method == ZipEntry.STORED) ne.compressedSize = e.size
                    zout.putNextEntry(ne)
                    zout.write(data)
                }
                val de = ZipEntry(newName)
                de.method = ZipEntry.DEFLATED
                zout.putNextEntry(de)
                zout.write(sdkDexBytes)
                zout.closeEntry()
                zout.close()
            }
            zin.close()
            logger.lifecycle(">>> [${apk.name}] 已附加 $newName (${sdkDex.length()} B)")

            // --- 2. zipalign ---
            exec { commandLine(iccoaZipalign.absolutePath, "-p", "-f", "4", tmpInjected.absolutePath, tmpAligned.absolutePath) }

            // --- 3. 重签（release 用发布密钥，其余沿用默认 debug keystore）---
            require(iccoaApksignerJar.exists()) { "找不到 apksigner.jar：$iccoaApksignerJar" }
            // key.properties 读到的字段可能为 null，拼进命令行会得到 "pass:null" 这种假参数，
            // apksigner 随后报一个完全不指向根因的错误 —— 这里显式要求齐全。
            fun requireProp(key: String): String =
                requireNotNull(releaseKeyProps?.getProperty(key)) {
                    "key.properties 缺 $key（需 storeFile/storePassword/keyAlias/keyPassword 四项）"
                }
            val signArgs: List<String>? = if (isRelease) {
                if (releaseKeystore != null && releaseKeyProps != null) {
                    listOf(
                        "--ks", releaseKeystore.absolutePath,
                        "--ks-key-alias", requireProp("keyAlias"),
                        "--ks-pass", "pass:" + requireProp("storePassword"),
                        "--key-pass", "pass:" + requireProp("keyPassword")
                    )
                } else {
                    logger.warn(">>> 未找到 key.properties/miauto-release-key.jks，${apk.name} 将按未签名输出")
                    null
                }
            } else if (iccoaDebugKeystore.exists()) {
                listOf(
                    "--ks", iccoaDebugKeystore.absolutePath,
                    "--ks-key-alias", "androiddebugkey",
                    "--ks-pass", "pass:android",
                    "--key-pass", "pass:android"
                )
            } else {
                logger.warn(">>> 未找到 debug.keystore，${apk.name} 将按未签名输出")
                null
            }
            // 日志文案由分支内部赋值：判定只有一处，物理上不可能出现「日志说重签了、实际没签」。
            val sealNote: String
            if (signArgs != null) {
                exec {
                    commandLine(
                        listOf("java", "-jar", iccoaApksignerJar.absolutePath, "sign") +
                            signArgs + listOf("--out", apk.absolutePath, tmpAligned.absolutePath)
                    )
                }
                sealNote = " 并重签"
            } else {
                // 没有密钥时不能只打个警告就走人：上面这一步 apksigner 不只是"重签"，它还是
                // **把注入后的包写回成品路径的唯一出口**。跳过它，下面 delete() 掉的就是含
                // SDK dex 的那份，成品 APK 停留在 AGP 原始输出 —— 没有 classesN.dex，
                // 装上车也连不了手机，而日志照样打印"已注入"，极具误导性。
                // 这里显式把对齐后的包拷回成品：保持"未签名但完整"，事后任何密钥补签即可。
                tmpAligned.copyTo(apk, overwrite = true)
                logger.warn(">>> ${apk.name} 无可用签名密钥 → 已保留注入后的未签名包（完整但需补签后才能安装）")
                sealNote = "（未签名）"
            }
            tmpInjected.delete()
            tmpAligned.delete()
            logger.lifecycle(">>> ${apk.name} 已注入 ICCOA SDK$sealNote：${apk.absolutePath}")
        }
    }
}

// AGP 在配置后期才生成变体任务，tasks.named 不等待 → 放进 afterEvaluate 再挂 finalizedBy。
afterEvaluate {
    tasks.matching {
        it.name in setOf(
            "assembleGithubDebug", "assemblePlaystoreDebug",
            "assembleGithubRelease", "assemblePlaystoreRelease"
        )
    }.configureEach { finalizedBy(injectIccoaDex) }
}
