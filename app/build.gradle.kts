plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// 版本号与远程地址均可由 CI 通过 -P 参数注入（见 .github/workflows/build.yml）
fun prop(name: String): String? = (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }

// v1.3.1：基础版本号只写在 gradle.properties 的 appVersionName（CI 也读它）。
// CI：versionCode = 10000 + 运行编号，versionName = appVersionName + "." + 运行编号（例如 1.4.0.57）。
// 本地默认 versionCode 193（v1.6.0），永远小于 CI 的 10000+N，所以本地包能被正式版在线更新覆盖（签名相同时）。
val appVersionCode = prop("versionCode")?.toIntOrNull() ?: 193
val appVersionName = prop("versionName") ?: prop("appVersionName") ?: error("gradle.properties 缺少 appVersionName")
// update.json 地址，多个用英文逗号分隔，按顺序作为镜像兜底（CI 自动注入 raw.githubusercontent + jsDelivr）
val updateUrls = prop("updateUrls") ?: ""

// ---- v1.5 应用名称：-PappName > config.json 的 appName > 默认「GH影视」（规则同 util/Branding.kt 与 scripts/branding.py） ----
val defaultAppName = "GH影视"
fun validateAppName(s: String): String? {
    val n = s.codePointCount(0, s.length)
    return when {
        s.isEmpty() -> "名称为空"
        n > 20 -> "名称最多 20 个字，现在 $n 个"
        s.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } -> "名称不能包含换行或控制字符"
        s.any { it in "<>\"\\`$&'" } -> "名称不能包含 < > \" \\ ` $ & '"
        s[0] == '@' || s[0] == '?' -> "名称不能以 @ 或 ? 开头"
        else -> null
    }
}
val appLabel: String = run {
    val fromProp = prop("appName")?.trim()?.takeIf { it.isNotEmpty() }
    val fromConfig = rootProject.file("config.json").takeIf { it.isFile }?.let { f ->
        runCatching { (groovy.json.JsonSlurper().parse(f, "UTF-8") as? Map<*, *>)?.get("appName") as? String }.getOrNull()
    }?.trim()?.takeIf { it.isNotEmpty() }
    val raw = fromProp ?: fromConfig ?: defaultAppName
    validateAppName(raw)?.let { error("应用名称「$raw」不合法：$it（在后台「应用外观」里修改，或改 config.json 的 appName）") }
    raw
}
// v1.5 自定义图标：CI 用 scripts/branding.py 生成到这个目录，作为 debug / release 的资源目录覆盖默认图标
val brandingRes = prop("vp.brandingRes")?.let { rootProject.file(it) }?.takeIf { it.isDirectory }

val keystoreFile = System.getenv("KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "com.vplayer.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.vplayer.app"
        minSdk = 24
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "UPDATE_URL", "\"$updateUrls\"")
        // v1.5 启动器 / 系统里显示的名称（编译时决定）
        resValue("string", "app_name", appLabel)
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = keystoreFile
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystoreFile != null) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    // 按 CPU 架构分包 + 通用包（universal）。v1.2 起带了 IJK 内核（FFmpeg），每个 ABI 约 5~6MB native 库，
    // 分包（arm64 约 8.4MB）比通用包（约 19.5MB）小很多，在线更新时 App 会自动下载匹配自己 CPU 的分包。
    // 本地调试想只出一个包：./gradlew assembleDebug -Pvp.abiSplit=false
    splits {
        abi {
            isEnable = prop("vp.abiSplit") != "false"
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    // CI 正式包跳过 lintVital（-Pvp.skipLintVital=true），本地默认仍然检查
    lint {
        checkReleaseBuilds = prop("vp.skipLintVital") != "true"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        // v1.5 截图测试（Robolectric 原生图形）需要打包后的资源
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // v1.5 界面截图（Robolectric）：-Pvp.shots=true 时才跑，输出到 vp.shotsDir
            it.systemProperty("vp.shots", prop("vp.shots") ?: "false")
            it.systemProperty("vp.shotsDir", prop("vp.shotsDir") ?: "")
            // v1.6 联网集成测试（只连公有领域图书馆）：-Pvp.live=true 时才跑，默认跳过
            it.systemProperty("vp.live", prop("vp.live") ?: "false")
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            it.maxHeapSize = "2g"
            // 模拟服务器地址（scripts/ 外部的 mock_maccms.py），未启动时相关测试自动跳过
            it.systemProperty("mock.base", System.getenv("MOCK_BASE") ?: "")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // v1.2：IJK 的 .so 压缩存放（安装时解压）。arm64 包约 8MB；不压缩约 16MB（安装后少占约 13MB 空间、首次加载略快）。
        // 用户主要通过 GitHub 在线更新，下载体积更重要，所以默认压缩；想要不压缩：-Pvp.compressNative=false
        jniLibs {
            useLegacyPackaging = prop("vp.compressNative") != "false"
        }
    }
}

if (brandingRes != null) {
    android.sourceSets.getByName("debug").res.srcDir(brandingRes)
    android.sourceSets.getByName("release").res.srcDir(brandingRes)
}

// ---- 构建时把仓库根目录的 config.json 打包进 assets（离线兜底；v1.4.1 起运行时还会从仓库同步最新配置） ----
val configAssetsDir = layout.buildDirectory.dir("generated/configAssets")
val copyAppConfig by tasks.registering(Copy::class) {
    from(rootProject.file("config.json"))
    into(configAssetsDir)
}
android.sourceSets.getByName("main").assets.srcDir(configAssetsDir)
tasks.named("preBuild") { dependsOn(copyAppConfig) }

ksp {
    arg("room.generateKotlin", "true")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    // 安装时按 src/main/baseline-prof.txt 预编译热点代码（手写规则，见该文件说明）
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    val media3 = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-database:$media3")
    // v1.3 后台播放（只放声音）的媒体通知 / 锁屏控制
    implementation("androidx.media3:media3-session:$media3")
    // v1.4：下载完成后合并 MP4（实验，默认关）
    implementation("androidx.media3:media3-transformer:$media3")
    // v1.5.2 软解兜底：Jellyfin 发布在 Maven Central 的 Media3 FFmpeg 解码扩展（预编译 .so，GPL-3.0，见 README「开源许可」）。
    // 1.5.0+1 对应 Media3 1.5.0（和本项目 1.5.1 同一小版本）。这个版本里 FFmpeg 只做音频（AC3 / E-AC3 / DTS / TrueHD / MP3 / FLAC…），
    // 视频软解走系统软件解码器（c2.android.* / OMX.google.*），再不行「自动」内核换 IJK（也是 FFmpeg 软解）。
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")

    // v1.2 备选内核 IJK（ijkplayer + FFmpeg）：GSYVideoPlayer 发布在 Maven Central 的构建，只取 Java 接口 + 3 个 ABI 的 .so
    // （每个 ABI 压缩后约 5.3~6.2MB；x86 32 位 / armv5 不带，这些设备会自动退回系统播放器内核）
    val gsy = "14.1.0"
    implementation("io.github.carguo:gsyijkjava:1.0.0")
    implementation("io.github.carguo:gsyvideoplayer-arm64:$gsy")
    implementation("io.github.carguo:gsyvideoplayer-armv7a:$gsy")
    implementation("io.github.carguo:gsyvideoplayer-x64:$gsy")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // v1.3 DNS 加速（DoH，默认关闭）：系统 DNS 失败时用阿里 / 腾讯 DoH 重试
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    implementation("androidx.room:room-paging:$room")
    ksp("androidx.room:room-compiler:$room")

    implementation("androidx.paging:paging-runtime-ktx:3.3.5")
    implementation("androidx.paging:paging-compose:3.3.5")

    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // v1.6 书架 / 「阅读」书源：jsoup（MIT，HTML 解析 + CSS 选择器）、Mozilla Rhino（MPL-2.0，书源里的 JS，和 Legado 一样用解释模式）
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.mozilla:rhino:1.7.15")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    testImplementation("junit:junit:4.13.2")
    // 本地 JVM 测试用的 XmlPullParser 实现（android.util.Xml 在本地测试中不可用）
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    // v1.5 JVM 界面截图（Robolectric 原生图形，支持 linux-arm64）；只在 -Pvp.shots=true 时运行
    testImplementation("org.robolectric:robolectric:4.18.1")
    // v1.5.2 换线计时测试（虚拟时钟）
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    // v1.6 书源测试的本地模拟站（只在测试里用，Apache-2.0，不进 APK）
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // v1.5.2 截图：Robolectric 里的假解码器（让 ExoPlayer 真的起播，播放诊断里有「起播」和解码器）
    testImplementation("androidx.media3:media3-test-utils-robolectric:$media3")
}
