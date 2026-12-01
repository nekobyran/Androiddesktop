package io.github.androiddesktop.ide

import android.content.Context
import java.io.File

/** Ubuntu SDK: Google command-line tools plus AOSP-based ARM64 native build tools. */
internal object IdeToolchains {
    private const val sdk = "/asw/ide-sdks/android"
    private const val tools = "$sdk/build-tools/36.0.0"
    private const val gradleDownloadTimeoutMs = 60_000
    private const val flutterLauncherPath = "ide-sdks/gradle-wrapper-8.14.3.jar"
    private val legacyAndroidWrapperProperties = """
        distributionBase=GRADLE_USER_HOME
        distributionPath=wrapper/dists
        distributionUrl=https\://services.gradle.org/distributions/gradle-8.14.3-bin.zip
        zipStoreBase=GRADLE_USER_HOME
        zipStorePath=wrapper/dists
    """.trimIndent() + "\n"
    private val androidWrapperProperties = legacyAndroidWrapperProperties + "networkTimeout=$gradleDownloadTimeoutMs\n"
    private val androidWrapperLauncher = """
        #!/bin/sh
        exec java -classpath "${'$'}(dirname "${'$'}0")/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain "${'$'}@"
    """.trimIndent() + "\n"

    @Synchronized
    fun ensureAndroidWrapper(context: Context, dir: File) {
        val wrapperDir = File(dir, "gradle/wrapper")
        val wrapper = File(wrapperDir, "gradle-wrapper.jar")
        val propertiesFile = File(wrapperDir, "gradle-wrapper.properties")
        val properties = propertiesFile.takeIf { it.isFile }?.readText()
        val launcher = File(dir, "gradlew")
        val isIdeTemplate = (properties == legacyAndroidWrapperProperties || properties == androidWrapperProperties) &&
            launcher.isFile && launcher.readLines().map { it.trim() } == androidWrapperLauncher.trimEnd().lines()
        val existingWrapper = wrapper.exists()
        if (existingWrapper && (!isIdeTemplate || !isLegacyWrapper(context, wrapper))) return
        if (isIdeTemplate && properties == legacyAndroidWrapperProperties) {
            replaceWrapperFile(propertiesFile) { it.writeText(androidWrapperProperties) }
        }
        copyWrapperAsset(context, wrapper, overwrite = existingWrapper)
    }

    @Synchronized
    fun ensureFlutterWrapperAsset(context: Context, aswDir: File) {
        val launcher = File(aswDir, flutterLauncherPath)
        if (!launcher.isFile) copyWrapperAsset(context, launcher, overwrite = false)
    }

    private fun copyWrapperAsset(context: Context, file: File, overwrite: Boolean) {
        replaceWrapperFile(file, overwrite) { target ->
            context.assets.open("ide/gradle-wrapper.jar").use { input ->
                target.outputStream().use(input::copyTo)
            }
        }
    }

    private fun isLegacyWrapper(context: Context, wrapper: File): Boolean {
        if (!wrapper.isFile) return false
        val legacy = context.assets.open("ide/legacy-gradle-wrapper.jar").use { it.readBytes() }
        return wrapper.length() == legacy.size.toLong() && wrapper.readBytes().contentEquals(legacy)
    }

    private fun replaceWrapperFile(file: File, overwrite: Boolean = true, write: (File) -> Unit) {
        val parent = requireNotNull(file.parentFile).apply { mkdirs() }
        val temporary = File.createTempFile(".${file.name}-", ".tmp", parent)
        try {
            write(temporary)
            if (overwrite || !file.exists()) {
                check(temporary.renameTo(file)) { "无法保存 ${file.name}" }
            }
        } finally {
            temporary.delete()
        }
    }

    fun createTemplate(dir: File, kind: String, name: String, packageName: String) {
        val flutterName = name.lowercase().replace(Regex("[^a-z0-9_]"), "_").let { if (it.first() !in 'a'..'z') "app_$it" else it }
        fun put(path: String, content: String) {
            File(dir, path).apply { parentFile?.mkdirs(); writeText(content.trimIndent() + "\n") }
        }
        if (kind == "android") {
            put("settings.gradle.kts", """
                pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
                dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
                rootProject.name = "$name"
                include(":app")
            """)
            put("build.gradle.kts", """plugins { id("com.android.application") version "8.13.2" apply false; id("org.jetbrains.kotlin.android") version "2.1.21" apply false }""")
            put("app/build.gradle.kts", """
                plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
                android {
                    namespace = "$packageName"
                    compileSdk = 36
                    buildToolsVersion = "36.0.0"
                    defaultConfig { applicationId = "$packageName"; minSdk = 24; targetSdk = 36; versionCode = 1; versionName = "1.0" }
                }
            """)
            put("app/src/main/AndroidManifest.xml", """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application android:label="$name" android:theme="@android:style/Theme.Material.Light.NoActionBar">
                        <activity android:name=".MainActivity" android:exported="true">
                            <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
                        </activity>
                    </application>
                </manifest>
            """)
            put("app/src/main/java/${packageName.replace('.', '/')}/MainActivity.kt", """
                package $packageName

                import android.app.Activity
                import android.os.Bundle
                import android.widget.TextView

                class MainActivity : Activity() {
                    override fun onCreate(state: Bundle?) {
                        super.onCreate(state)
                        setContentView(TextView(this).apply { text = "Hello from Android!" })
                    }
                }
            """)
            put("gradle/wrapper/gradle-wrapper.properties", androidWrapperProperties.trimEnd())
            put("gradlew", androidWrapperLauncher.trimEnd())
        } else {
            put("pubspec.yaml", """
                name: $flutterName
                description: A Flutter app created in the IDE.
                publish_to: none
                version: 1.0.0+1
                environment:
                  sdk: '>=3.0.0 <4.0.0'
                dependencies:
                  flutter:
                    sdk: flutter
                flutter:
                  uses-material-design: true
            """)
            put("lib/main.dart", """
                import 'package:flutter/material.dart';
                void main() => runApp(const MaterialApp(home: Scaffold(body: Center(child: Text('Hello from Flutter!')))));
            """)
        }
    }

    val doctor = """
        echo "Ubuntu architecture: ${'$'}(dpkg --print-architecture)"
        cat /etc/os-release | head -3
        for x in java javac git curl sdkmanager flutter dart; do
            if command -v "${'$'}x" >/dev/null 2>&1; then printf '%s: ' "${'$'}x"; command -v "${'$'}x"; else echo "${'$'}x: 未安装"; fi
        done
        [ ! -f "$sdk/platforms/android-36/android.jar" ] || echo 'Android platform 36: 已安装'
        if [ -x "$tools/aapt2" ]; then "$tools/aapt2" version || echo 'AAPT2 无法在此架构运行'; else echo 'Android build-tools 36.0.0: 未安装'; fi
        echo 'Flutter 版本和可用目标请运行 ide ubuntu . flutter doctor -v'
    """.trimIndent()

    val acceptLicenses = """
        set -e
        command -v sdkmanager >/dev/null || { echo '请先安装 Ubuntu Android 命令行工具'; exit 1; }
        yes | sdkmanager --sdk_root="$sdk" --licenses
    """.trimIndent()

    val installPlatform = """
        set -e
        command -v sdkmanager >/dev/null || { echo '请先安装 Ubuntu Android 命令行工具'; exit 1; }
        sdkmanager --sdk_root="$sdk" 'platforms;android-36' 'build-tools;36.0.0'
        case "${'$'}(dpkg --print-architecture)" in
          arm64)
            echo '下载 Commit451/android-arm-build-tools 基于 AOSP 的 Linux ARM64 36.0.0 工具'
            for x in aapt2 aidl zipalign split-select; do
                curl -fL "https://github.com/Commit451/android-arm-build-tools/releases/download/platform-tools-36.0.0/${'$'}x" -o "$tools/${'$'}x.download"
                chmod 755 "$tools/${'$'}x.download"
                mv "$tools/${'$'}x.download" "$tools/${'$'}x"
            done ;;
          amd64) echo '使用 Google Linux x86_64 构建工具' ;;
          *) echo '当前宿主架构不支持此构建工具'; exit 1 ;;
        esac
        "$tools/aapt2" version
        echo '平台和 AAPT2 已安装；首次构建仍需下载 Gradle 与 Maven 依赖。'
    """.trimIndent()

    // Matches the stock Android Wrapper properties emitted by Flutter 3.50.0.
    private val flutterWrapperTimeoutPolicy = """
        wrapper_properties=android/gradle/wrapper/gradle-wrapper.properties
        if [ -f "${'$'}wrapper_properties" ]; then
            distribution_line="${'$'}(sed -n '/^distributionUrl=/p' "${'$'}wrapper_properties")"
            case "${'$'}distribution_line" in
                'distributionUrl=https\://services.gradle.org/distributions/gradle-'[0-9]*'-all.zip')
                    stock_properties="${'$'}(printf '%s\n' \
                        'distributionBase=GRADLE_USER_HOME' 'distributionPath=wrapper/dists' \
                        'zipStoreBase=GRADLE_USER_HOME' 'zipStorePath=wrapper/dists' "${'$'}distribution_line")"
                    timeout_property='networkTimeout=$gradleDownloadTimeoutMs'
                    if printf '%s\n' "${'$'}stock_properties" | cmp -s - "${'$'}wrapper_properties"; then
                        (
                            updated_properties="${'$'}(mktemp "${'$'}wrapper_properties.XXXXXX")"
                            trap 'rm -f -- "${'$'}updated_properties"' 0
                            printf '%s\n' "${'$'}stock_properties" "${'$'}timeout_property" > "${'$'}updated_properties"
                            mv -- "${'$'}updated_properties" "${'$'}wrapper_properties"
                        )
                    fi
                    if printf '%s\n' "${'$'}stock_properties" "${'$'}timeout_property" | cmp -s - "${'$'}wrapper_properties"; then
                        wrapper_jar=android/gradle/wrapper/gradle-wrapper.jar
                        flutter_stock_jar=/asw/ide-sdks/flutter/bin/cache/artifacts/gradle_wrapper/gradle/wrapper/gradle-wrapper.jar
                        if [ ! -e "${'$'}wrapper_jar" ] || {
                            cmp -s "${'$'}flutter_stock_jar" "${'$'}wrapper_jar" &&
                                ! unzip -p "${'$'}flutter_stock_jar" org/gradle/wrapper/WrapperExecutor.class | grep -aFq networkTimeout
                        }; then
                            (
                                updated_jar="${'$'}(mktemp "${'$'}wrapper_jar.XXXXXX")"
                                trap 'rm -f -- "${'$'}updated_jar"' 0
                                cp -- /asw/$flutterLauncherPath "${'$'}updated_jar"
                                mv -- "${'$'}updated_jar" "${'$'}wrapper_jar"
                            )
                        fi
                    fi
                    ;;
            esac
        fi
    """.trimIndent()

    fun buildCommand(target: String, kotlinSources: String = "Main.kt"): String {
        if (target == "java") return "set -e; javac Main.java; java Main"
        if (target == "kotlin") return "set -e; kotlinc $kotlinSources -include-runtime -d ide-app.jar; java -jar ide-app.jar"
        val setup = """
            set -e
            case "${'$'}(dpkg --print-architecture)" in
              arm64) export GRADLE_OPTS="${'$'}{GRADLE_OPTS:-} -Dorg.gradle.project.android.aapt2FromMavenOverride=$tools/aapt2" ;;
              amd64) ;;
              *) echo '不支持的 Ubuntu 宿主架构'; exit 1 ;;
            esac
        """.trimIndent()
        return when (target) {
            "android" -> setup + "\n" + """
                test -f app/build.gradle.kts || { echo '当前目录不是 IDE Android 模板'; exit 1; }
                test -x "$tools/aapt2" && "$tools/aapt2" version || { echo '请先安装 Ubuntu Android 平台'; exit 1; }
                sh ./gradlew --no-daemon :app:assembleDebug
                echo 'APK: app/build/outputs/apk/debug/app-debug.apk'
            """.trimIndent()
            "flutter-web", "flutter-apk" -> setup + "\n" + """
                test -f pubspec.yaml || { echo '当前目录缺少 pubspec.yaml'; exit 1; }
                command -v flutter >/dev/null || { echo '请先安装 Ubuntu Flutter'; exit 1; }
            """.trimIndent() + "\n" + if (target == "flutter-web") {
                """test -f web/index.html || flutter create --platforms=web --project-name "${'$'}(sed -n 's/^name: *//p' pubspec.yaml | head -1)" .
flutter build web --no-web-resources-cdn"""
            } else {
                """
                    test -f android/settings.gradle || test -f android/settings.gradle.kts || flutter create --platforms=android --project-name "${'$'}(sed -n 's/^name: *//p' pubspec.yaml | head -1)" .
                    $flutterWrapperTimeoutPolicy
                    test -x $tools/aapt2 && $tools/aapt2 version || { echo '请先安装 Ubuntu Android 平台'; exit 1; }
                    export GRADLE_OPTS="${'$'}{GRADLE_OPTS:-} -Dorg.gradle.daemon=false -Dorg.gradle.project.kotlin.compiler.execution.strategy=in-process"
                    flutter build apk --debug
                """.trimIndent()
            }
            else -> error("构建目标支持 java、kotlin、android、flutter-web、flutter-apk")
        }
    }
}
