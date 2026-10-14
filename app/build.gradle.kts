plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val prepareLibreOfficeEngine = tasks.register<Exec>("prepareLibreOfficeEngine") {
    workingDir(rootDir)
    inputs.file(rootProject.file("command/Prepare-LibreOffice.ps1"))
    inputs.property("libreOfficeVersion", "26.2.6.3")
    outputs.dir(layout.buildDirectory.dir("generated/libreOfficeAssets"))
    outputs.dir(layout.buildDirectory.dir("generated/libreOfficeJniLibs"))
    commandLine("pwsh", "-NoProfile", "-File", rootProject.file("command/Prepare-LibreOffice.ps1").absolutePath, "-Download")
}

val buildOfficeInterop = tasks.register<Exec>("buildOfficeInterop") {
    workingDir(rootDir)
    inputs.file(rootProject.file("command/Build-OfficeInterop.ps1"))
    inputs.dir(file("src/main/cpp"))
    outputs.dir(layout.buildDirectory.dir("generated/officeInteropJniLibs"))
    commandLine("pwsh", "-NoProfile", "-File", rootProject.file("command/Build-OfficeInterop.ps1").absolutePath)
}

// AGP resolves jniLibs source directories before it infers provider dependencies.
// Every variant must produce these libraries before native merging and packaging.
tasks.named("preBuild").configure {
    dependsOn(prepareLibreOfficeEngine, buildOfficeInterop)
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
        versionCode = 37
        versionName = "0.3.34"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }


        testBuildType = providers.gradleProperty("androiddesktopTestBuildType").orElse("release").get()

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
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

        sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("generated/rustJniLibs"))
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("generated/remotePairingJniLibs"))
    sourceSets.getByName("main").jniLibs.srcDir(prepareLibreOfficeEngine.map { layout.buildDirectory.dir("generated/libreOfficeJniLibs").get().asFile })
    sourceSets.getByName("main").assets.srcDir(prepareLibreOfficeEngine.map { layout.buildDirectory.dir("generated/libreOfficeAssets").get().asFile })
    sourceSets.getByName("main").jniLibs.srcDir(buildOfficeInterop.map { layout.buildDirectory.dir("generated/officeInteropJniLibs").get().asFile })

}

dependencies {
    val media3Version = "1.9.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    val shizukuVersion = "13.1.5"
    implementation("dev.rikka.shizuku:api:$shizukuVersion")
    implementation("dev.rikka.shizuku:provider:$shizukuVersion")
                implementation("androidx.core:core:1.16.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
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
