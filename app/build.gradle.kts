import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.androiddesktop"
    compileSdk = 36

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    defaultConfig {
        buildConfigField("String", "CORE_SOCKET", "\"adesktop_core_control\"")
                applicationId = "io.github.androiddesktop"
        minSdk = 24
        targetSdk = 36
        versionCode = rootProject.extra["desktopVersionCode"] as Int
        versionName = "1.4.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }


        testBuildType = providers.gradleProperty("androiddesktopTestBuildType").orElse("release").get()

    buildTypes {
        debug {
            val suffix = providers.gradleProperty("nekoAppIdSuffix").getOrElse(".dev")
            if (suffix == ".fitkeys") {
                buildConfigField("String", "CORE_SOCKET", "\"adesktop_core_control_fitkeys\"")
            }
            // 默认 .dev；-PnekoAppIdSuffix=.qa2 可让验证包换一个全新包名，避开设备上残留的坏包记录。
            applicationIdSuffix = suffix
            versionNameSuffix = "-dev"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    // Ship one APK per ABI instead of a universal APK that carries four native sets.
    splits {
        abi {
            isEnable = true
            reset()
            if (providers.gradleProperty("stageArm64Only").isPresent) {
                include("arm64-v8a")
            } else {
                include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            }
            isUniversalApk = false
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        // 需求 18：jniLibs 里的 libproot.so 是可执行文件，必须以传统方式解压到
        // nativeLibraryDir 才能被 chmod/执行（extractNativeLibs=false 时它只留在 APK 内）。
        jniLibs {
            useLegacyPackaging = true
            // proot 是可执行 ELF，不是真 .so；避免 AGP strip 把它改坏。
            keepDebugSymbols += "**/libproot.so"
        }
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/*.version",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/androidx/**",
                "kotlin-tooling-metadata.json",
                "DebugProbesKt.bin",
                // R8 removes BouncyCastle's Picnic/PQC and CertPathReviewer classes; these are
                // their data files and would otherwise ship as ~1.3 MB of dead weight per APK.
                "org/bouncycastle/pqc/**",
                "org/bouncycastle/x509/CertPathReviewerMessages*.properties",
            )
        }
    }

    // The host blocks JVM processes from writing under C:\Users\Administrator, so AGP cannot
    // create its default debug keystore there (dir.canWrite() reports false). Repoint the
    // built-in debug signing config at a keystore that already exists outside the repository.
    signingConfigs.getByName("debug") {
        storeFile = file("D:/vibecoding/cache/android-home/androiddesktop-debug.keystore")
        storePassword = "android"
        keyAlias = "AndroidDebugKey"
        keyPassword = "android"
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = true
    }

    for (variant in listOf("debug", "release")) {
        sourceSets.getByName(variant).jniLibs.apply {
            srcDir(layout.buildDirectory.dir("generated/$variant/rustJniLibs"))
            srcDir(layout.buildDirectory.dir("generated/$variant/remotePairingJniLibs"))
        }
    }
}

// Only the pinned Files / WinUI resources are parsed. The window still uses native Android views.
abstract class GenerateFileTabResources : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val templates: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        fun elements(name: String): List<Element> {
            val xml = parser.parse(templates.get().file(name).asFile).getElementsByTagName("*")
            return List(xml.length) { xml.item(it) as Element }
        }
        fun List<Element>.named(name: String) = single { it.getAttribute("x:Name") == name }
        val navigation = elements("NavigationToolbar.xaml")
        val nav = navigation.single { it.tagName == "Grid" && it.parentNode === navigation.first() }
        val navStyle = navigation.single { it.getAttribute("x:Key") == "AddressToolbarButtonStyle" }
        val setters = navStyle.getElementsByTagName("Setter")
        fun navDimension(name: String) = (0 until setters.length).map { setters.item(it) as Element }
            .single { it.getAttribute("Property") == name }.getAttribute("Value").toInt()
        val actions = navigation.filter { it.getAttribute("Style") == "{StaticResource AddressToolbarButtonStyle}" }
            .map { it.getAttribute("x:Name") }.filter { it in setOf("Back", "Forward", "Up", "Refresh") }
        val barHeight = nav.getAttribute("Height").toInt()
        val buttonWidth = navDimension("Width")
        val buttonHeight = navDimension("Height")
        val gap = nav.getAttribute("ColumnSpacing").toInt()
        val arrow = navigation.named("Back").getElementsByTagName("FontIcon").item(0) as Element
        val wide = navigation.named("Wide").getElementsByTagName("AdaptiveTrigger").item(0) as Element
        val navigationSizes = linkedMapOf(
            "wide" to wide.getAttribute("MinWindowWidth").toInt(),
            "height" to barHeight,
            "target" to buttonWidth + gap,
            "inset_x" to gap / 2,
            "inset_y" to (barHeight - buttonHeight) / 2,
            "padding" to nav.getAttribute("Padding").substringBefore(",").toInt(),
            // The Material arrow occupies 16 units inside its 24-unit viewport.
            "arrow" to arrow.getAttribute("FontSize").toInt() * 24 / 16,
        )
        val bar = elements("TabBar.xaml")
        val style = elements("TabBarStyles.xaml")
        val theme = elements("TabView_themeresources.xaml").associateBy { it.getAttribute("x:Key") }
        fun metric(name: String, component: Int = 0) =
            theme.getValue("TabViewItem$name").textContent.trim().split(",")[component]
        val add = bar.named("TabBarAddNewTabButton")
        val sizes = linkedMapOf(
            "radius" to "2",
            "control_radius" to "999",
            "top" to bar.named("HorizontalTabView").getAttribute("Margin").split(",")[1],
            "add" to add.getAttribute("Width"),
            "plus" to (add.getElementsByTagName("FontIcon").item(0) as Element).getAttribute("FontSize"),
            "height" to metric("MinHeight"),
            "min_width" to metric("MinWidth"),
            "max_width" to metric("MaxWidth"),
            "start" to metric("HeaderPadding"),
            "end" to metric("HeaderPadding", 2),
            "icon" to metric("HeaderIconSize"),
            "gap" to metric("HeaderIconMargin", 2),
            "close_width" to metric("HeaderCloseButtonWidth"),
            "close_height" to metric("HeaderCloseButtonHeight"),
            "close_gap" to metric("HeaderCloseMargin"),
            "close" to metric("HeaderCloseFontSize"),
            "separator" to style.named("TabSeparator").getAttribute("Width"),
            "separator_inset" to metric("SeparatorMargin", 1),
            "foot" to style.named("LeftRadiusRenderArc").getAttribute("Width"),
        )
        val xml = buildString {
            appendLine("<resources>")
            for ((name, size) in sizes) appendLine("""    <dimen name="files_tab_$name">${size}dp</dimen>""")
            for ((name, size) in navigationSizes) appendLine("""    <dimen name="files_nav_$name">${size}dp</dimen>""")
            appendLine("""    <string-array name="files_nav_order" translatable="false">""")
            for (name in actions) appendLine("        <item>$name</item>")
            appendLine("    </string-array>")
            appendLine("""    <dimen name="files_tab_label">${metric("HeaderFontSize")}sp</dimen>""")
            for (side in listOf("Left", "Right")) {
                val path = style.named("${side}RadiusRenderArc").getAttribute("Data")
                appendLine("""    <string name="files_tab_${side.lowercase()}_arc" translatable="false">$path</string>""")
            }
            appendLine("</resources>")
        }
        val directory = outputDirectory.dir("values").get().asFile
        directory.mkdirs()
        directory.resolve("files_tab.xml").writeText(xml)
    }
}

abstract class GenerateIdeWrapperAsset : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val wrapper: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val legacyWrapper: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun copyWrapper() {
        wrapper.get().asFile.copyTo(
            outputDirectory.file("ide/gradle-wrapper.jar").get().asFile,
            overwrite = true,
        )
        legacyWrapper.get().asFile.copyTo(
            outputDirectory.file("ide/legacy-gradle-wrapper.jar").get().asFile,
            overwrite = true,
        )
    }
}

// Extract only layout constants from the pinned upstream components. Never execute TSX.
abstract class GenerateAgentLayout : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val input = source.get().asFile
        val definitions = listOf("sidebar.tsx", "use-mobile.ts").flatMap { input.resolve(it).readLines() }
        val names = listOf("SIDEBAR_WIDTH", "SIDEBAR_WIDTH_MOBILE", "SIDEBAR_WIDTH_ICON",
            "SIDEBAR_KEYBOARD_SHORTCUT", "MOBILE_BREAKPOINT")
        val module = names.joinToString(System.lineSeparator()) { name ->
            val value = definitions.single { it.startsWith("const $name = ") }.substringAfter(" = ")
            check(Regex("""("[0-9]+rem"|"[a-z]"|[0-9]+)""").matches(value))
            "export const $name = $value;"
        }
        val output = outputDirectory.get().asFile.resolve("neko-agent")
        output.mkdirs()
        output.resolve("official-layout-metrics.js").writeText(module)
    }
}

// Chromium WebUI uses GRIT platform conditions before wrapping CSS in Lit modules.
// Our WebView loads the Android branches directly into shadow roots.
abstract class GenerateBrowserAssets : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val styles: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val newTabLayout: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val icons: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val output = outputDirectory.dir("neko-web-app").get().asFile
        output.mkdirs()
        // Only import the dimensions. The upstream CSS targets a Lit shadow root.
        val layout = newTabLayout.get().asFile
        val cssSource = layout.resolve("app.css").readLines().map(String::trim)
        val widths = cssSource.filter { it.startsWith("--ntp-search-box-width:") }
        val breakpoints = cssSource.filter { it.startsWith("@container rhsWrapper (min-width:") }
        val height = cssSource.first { it.startsWith("--cr-searchbox-height:") }
        val dimensions = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(layout.resolve("dimens.xml")).getElementsByTagName("dimen")
        val phoneHeight = (0 until dimensions.length).map { dimensions.item(it) as Element }
            .single { it.getAttribute("name") == "ntp_search_box_height" }.textContent.removeSuffix("dp").toInt()
        val sheet = buildString {
            appendLine(".browser { $height ${widths.first()} }")
            widths.drop(1).forEachIndexed { i, rule ->
                val query = breakpoints[i].substringAfter("rhsWrapper ").substringBefore(" {")
                appendLine("@media $query { .browser { $rule } }")
            }
            appendLine(".browser.phone { --cr-searchbox-height: ${phoneHeight}px; }")
        }
        output.resolve("browser-metrics.css").writeText(sheet)
        val platform = Regex("""(?ms)^<if expr="([^"]+)">\n(.*?)^</if>\n?""")
        styles.get().asFile.listFiles { file -> file.extension == "css" }!!.forEach { file ->
            val css = platform.replace(file.readText()) { match ->
                when (val expression = match.groupValues[1]) {
                    "is_android" -> match.groupValues[2]
                    "not is_android", "is_macosx" -> ""
                    else -> error("Unsupported Chromium condition $expression")
                }
            }
            check("<if " !in css && "</if>" !in css)
            output.resolve(file.name).writeText(css)
        }
        val pathData = Regex("""android:pathData="([^"]+)"\s*""")
        for (icon in icons) {
            val shape = pathData.findAll(icon.readText()).joinToString("") {
                """<path d="${it.groupValues[1]}"/>"""
            }
            check(shape.isNotEmpty()) { icon.name }
            output.resolve(icon.nameWithoutExtension + ".svg").writeText(
                """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">$shape</svg>"""
            )
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val version = variant.outputs.first().versionName
        tasks.matching { it.name == "preReleaseBuild" }.configureEach {
            inputs.property("releaseVersionName", version)
            doFirst {
                require(version.get().matches(Regex("[0-9][.][0-9][.][0-9]"))) {
                    "发布版本号必须是三段个位数字，0.0.9 后应使用 0.1.0"
                }
            }
        }
    }

    onVariants { variant ->
        val variantName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val agentLayout = tasks.register<GenerateAgentLayout>("generate${variantName}AgentLayout") {
            source.set(layout.projectDirectory.dir("src/agentLayout"))
            outputDirectory.set(layout.buildDirectory.dir("generated/agentLayout/$variantName"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(agentLayout, GenerateAgentLayout::outputDirectory)
        val tabResources = tasks.register<GenerateFileTabResources>("generate${variantName}FileTabResources") {
            templates.set(layout.projectDirectory.dir("src/fileTabs"))
        }
        variant.sources.res?.addGeneratedSourceDirectory(tabResources, GenerateFileTabResources::outputDirectory)
        val browserAssets = tasks.register<GenerateBrowserAssets>("generate${variantName}BrowserAssets") {
            styles.set(layout.projectDirectory.dir("src/chromium"))
            newTabLayout.set(layout.projectDirectory.dir("src/chromiumLayout"))
            icons.from(fileTree("src/main/res/drawable") {
                include("ic_browser_*_24.xml", "ic_public_24.xml", "ic_download_24.xml",
                    "ic_search_24.xml", "ic_expand_more_24.xml", "ic_schedule_24.xml", "ic_book_24.xml",
                    "ic_send_24.xml", "ic_apps_24.xml", "ic_code_24.xml", "ic_language_24.xml",
                    "ic_open_24.xml", "ic_view_grid_24.xml", "ic_folder_24.xml", "ic_copy_24.xml",
                    "ic_desktop_24.xml", "ic_stop_24.xml", "ic_auto_awesome_24.xml", "ic_refresh_24.xml")
            })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(browserAssets, GenerateBrowserAssets::outputDirectory)
        val asset = tasks.register<GenerateIdeWrapperAsset>("generate${variantName}IdeWrapperAsset") {
            // Gradle v8.14.3, Apache-2.0. The launcher includes the upstream license.
            wrapper.set(layout.projectDirectory.file("ide/gradle-wrapper-8.14.3.jar"))
            legacyWrapper.set(rootProject.layout.projectDirectory.file("gradle/wrapper/gradle-wrapper.jar"))
        }
        // See android/gradle-recipes, addGeneratedSourceFolder (Apache-2.0).
        variant.sources.assets?.addGeneratedSourceDirectory(asset, GenerateIdeWrapperAsset::outputDirectory)
    }
}

dependencies {
    implementation(project(":stage"))
    compileOnly(project(":hidden-api-stubs"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation(files("libs/ainavol-embedded-agent-v1-api24.aar"))
    implementation(files("libs/ainavol-model-picker-v1-api24.aar"))
    implementation("com.github.junrar:junrar:8.1.2")
    val media3Version = "1.11.0"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")
    implementation("com.github.Ivorisnoob.smoothmotion-android:smoothmotion-media3:0.1.0")
    implementation("com.github.Ivorisnoob.smoothmotion-android:smoothmotion-ui:0.1.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    val shizukuVersion = "13.1.5"
    implementation("dev.rikka.shizuku:api:$shizukuVersion")
    implementation("dev.rikka.shizuku:provider:$shizukuVersion")
                implementation("androidx.core:core:1.16.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.dynamicanimation:dynamicanimation:1.1.0")
    // 液态玻璃（MIT）。Android View 体系实现，来源：
    // https://github.com/QWEA0/Liquid-Glass-Android
    // AAR 只带 arm64-v8a / armeabi-v7a 原生库；x86_64 模拟器回退到现有 BlurView。
    implementation("com.github.QWEA0:liquidglass:v2.0.11")
        implementation("com.google.android.material:material:1.13.0")
    implementation("com.github.Dimezis:BlurView:version-3.2.0")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1")
        implementation("org.conscrypt:conscrypt-android:2.5.3")

    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit-ktx:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")
}


val buildRustCoreDebug = tasks.register<Exec>("buildRustCoreDebug") {
    workingDir(rootDir)
    commandLine("pwsh", "-NoProfile", "-File", rootProject.file("command/Build-RustCore.ps1").absolutePath, "-Configuration", "debug")
}

val buildRustCoreRelease = tasks.register<Exec>("buildRustCoreRelease") {
    workingDir(rootDir)
    commandLine("pwsh", "-NoProfile", "-File", rootProject.file("command/Build-RustCore.ps1").absolutePath, "-Configuration", "release")
}

tasks.matching { it.name == "mergeDebugNativeLibs" }.configureEach { dependsOn(buildRustCoreDebug) }
tasks.matching { it.name == "mergeReleaseNativeLibs" }.configureEach { dependsOn(buildRustCoreRelease) }

val buildRemotePairingJniDebug = tasks.register<Exec>("buildRemotePairingJniDebug") {
    workingDir(rootDir)
    commandLine("pwsh", "-NoProfile", "-File", rootProject.file("command/Build-RemotePairingJni.ps1").absolutePath, "-Configuration", "debug")
}

val buildRemotePairingJniRelease = tasks.register<Exec>("buildRemotePairingJniRelease") {
    workingDir(rootDir)
    commandLine("pwsh", "-NoProfile", "-File", rootProject.file("command/Build-RemotePairingJni.ps1").absolutePath, "-Configuration", "release")
}

tasks.matching { it.name == "mergeDebugNativeLibs" }.configureEach { dependsOn(buildRemotePairingJniDebug) }
tasks.matching { it.name == "mergeReleaseNativeLibs" }.configureEach { dependsOn(buildRemotePairingJniRelease) }
