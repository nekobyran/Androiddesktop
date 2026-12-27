plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.androiddesktop"
    compileSdk = 36

    buildFeatures {
        aidl = true
    }

    defaultConfig {
                applicationId = "io.github.androiddesktop"
        minSdk = 24
        targetSdk = 36
        versionCode = 193
        versionName = "0.8.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }


        testBuildType = providers.gradleProperty("androiddesktopTestBuildType").orElse("release").get()

    buildTypes {
        debug {
            // 默认 .dev；-PnekoAppIdSuffix=.qa2 可让验证包换一个全新包名，避开设备上残留的坏包记录。
            applicationIdSuffix = providers.gradleProperty("nekoAppIdSuffix").getOrElse(".dev")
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
            include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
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
