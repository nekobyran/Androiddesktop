package io.github.androiddesktop.ide

import android.content.Context
import io.github.androiddesktop.AppMarketRepository
import io.github.androiddesktop.AswUbuntuRuntime
import io.github.androiddesktop.ShellCommandBus
import io.github.androiddesktop.ShellCommandResult
import java.io.File

/** Project files are shared by ASL and ASW Ubuntu at /asw/ide-workspace. */
class IdeWorkspace(context: Context, private val bus: ShellCommandBus, private val openWeb: ((String, String) -> Unit)? = null) {
    private val appContext = context.applicationContext
    val root = File(bus.linuxEnvironment().aswDir(), "ide-workspace").canonicalFile.apply { mkdirs() }
    private val ubuntu by lazy { AswUbuntuRuntime(context.applicationContext, bus.linuxEnvironment()) }
    private val environment = "export ANDROID_HOME=/root/.local/share/neko-sdks/android ANDROID_SDK_ROOT=/root/.local/share/neko-sdks/android; export PATH=/root/.local/share/neko-sdks/kotlin-2.1.21/kotlinc/bin:/root/.local/share/neko-sdks/flutter/bin:/root/.local/share/neko-sdks/android/cmdline-tools/latest/bin:\$PATH; "

    private fun webEntry(project: String): Pair<String, File> {
        val dir = resolve(project)
        require(dir.isDirectory) { "工程目录不存在" }
        val builtEntry = File(dir, "build/web/index.html")
        val rootEntry = File(dir, "index.html")
        val entry = if (builtEntry.isFile) builtEntry else rootEntry
        require(entry.isFile) { if (File(dir, "pubspec.yaml").isFile) "请先构建 Flutter Web" else "工程根目录缺少 index.html" }
        return dir.name to entry
    }

    fun openWebProject(project: String, install: Boolean): String {
        val (name, entry) = webEntry(project)
        val opener = requireNotNull(openWeb) { "Web 应用窗口宿主未接线" }
        val app = if (install) AppMarketRepository(appContext).createUserWebApp(name, sourceDirectory = entry.parentFile) else null
        val actualEntry = app?.entry ?: entry.absolutePath
        opener(name, actualEntry)
        return if (install) "已安装并打开 Web 应用 $name" else "已打开 Web 应用 $name"
    }

    fun resolve(path: String): File {
        val file = File(root, path).canonicalFile
        require(file == root || file.path.startsWith(root.path + File.separator)) { "路径超出工作区" }
        return file
    }

    fun createProject(name: String, kind: String, packageName: String = "com.example.ideapp"): File {
        require(name.matches(Regex("[A-Za-z0-9_-]+"))) { "工程名只能包含字母、数字、下划线和连字符" }
        if (kind == "android" || kind == "kotlin") {
            require(packageName.matches(Regex("[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*)+"))) { "请输入有效包名，例如 com.example.app" }
            val reserved = setOf("class", "interface", "object", "package", "import", "fun", "val", "var", "public", "private", "static", "void", "new", "return", "if", "else", "for", "while", "true", "false", "null")
            require(packageName.split('.').none { it in reserved }) { "包名不能包含语言关键字" }
        }
        val dir = resolve(name)
        require(!dir.exists()) { "工程已存在" }
        require(kind in setOf("web", "java", "kotlin", "android", "flutter", "empty")) { "未知模板：$kind" }
        check(dir.mkdirs()) { "无法创建工程" }
        when (kind) {
            "web" -> File(dir, "index.html").writeText("<!doctype html>\n<html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\"><title>$name</title></head><body><h1>$name</h1><script src=\"main.js\"></script></body></html>\n")
            "java" -> File(dir, "Main.java").writeText("public class Main {\n    public static void main(String[] args) {\n        System.out.println(\"Hello, world!\");\n    }\n}\n")
            "kotlin" -> File(dir, "Main.kt").writeText("package $packageName\n\nfun main() {\n    println(\"Hello, world!\")\n}\n")
            "android", "flutter" -> IdeToolchains.createTemplate(dir, kind, name, packageName)
        }
        if (kind == "android") IdeToolchains.ensureAndroidWrapper(appContext, dir)
        if (kind == "web") File(dir, "main.js").writeText("console.log('Hello, world!');\n")
        return dir
    }

    fun kotlinSourceArguments(project: String): String {
        val dir = resolve(project)
        val rootPath = dir.canonicalPath
        val visited = mutableSetOf<String>()
        val sources = dir.walkTopDown()
            .onEnter {
                val path = it.canonicalPath
                (it == dir || (it.name !in setOf(".git", ".gradle", "build", "node_modules", ".dart_tool") &&
                    path.startsWith(rootPath + File.separator))) && visited.add(path)
            }
            .filter { it.isFile && it.extension == "kt" && it.canonicalPath.startsWith(rootPath + File.separator) }
            .map { quote("./" + it.relativeTo(dir).path.replace(File.separatorChar, '/')) }
            .toList()
        require(sources.isNotEmpty()) { "工程中没有 Kotlin 源文件" }
        return sources.joinToString(" ")
    }

    fun runDartAnalysis(project: String, command: String): ShellCommandResult {
        val shared = bus.linuxEnvironment().aswDir()
        return if (File(shared, "ubuntu/rootfs/.asw-base-complete").isFile && File(shared, "ide-sdks/flutter/bin/dart").isFile) {
            runUbuntu(project, command)
        } else {
            run(project, command)
        }
    }

    fun run(project: String, command: String, timeoutMs: Long = 600_000): ShellCommandResult {
        val dir = resolve(project)
        require(dir.isDirectory) { "工程目录不存在" }
        val relative = dir.relativeTo(root).path.replace(File.separatorChar, '/')
        val location = if (relative == ".") "/asw/ide-workspace" else "/asw/ide-workspace/$relative"
        return bus.linuxEnvironment().runCommand("$environment cd ${quote(location)} && $command", timeoutMs)
    }

    fun runUbuntu(project: String, command: String, timeoutMs: Long = 900_000): ShellCommandResult {
        if (!File(bus.linuxEnvironment().aswDir(), "ubuntu/rootfs/.asw-base-complete").isFile) {
            return ShellCommandResult(false, "Ubuntu 基础环境尚未就绪；运行 ide sdk install ubuntu-android 或 ide sdk install ubuntu-flutter 会先准备该环境。")
        }
        val dir = resolve(project)
        require(dir.isDirectory) { "工程目录不存在" }
        val relative = dir.relativeTo(root).path.replace(File.separatorChar, '/')
        val location = if (relative == ".") "/asw/ide-workspace" else "/asw/ide-workspace/$relative"
        return ubuntu.runCommand("$ubuntuEnvironment\ncd ${quote(location)} && $command", timeoutMs)
    }

    private fun installUbuntuSdk(command: String): ShellCommandResult = ubuntu.withSetupLock {
        val prepared = ubuntu.ensureBaseInstalled()
        if (!prepared.success) return@withSetupLock prepared
        runUbuntu(".", command, 1_800_000)
    }

    /** CLI adapter. Shell/Agent owners dispatch tokenized arguments here, never on the UI thread. */
    fun execute(args: List<String>): ShellCommandResult {
        return try {
            fun arg(index: Int): String = args.getOrNull(index) ?: error("缺少参数；输入 ide help 查看用法")
            val output = when (args.firstOrNull()) {
                null, "help" -> "ide web <工程> | install-web <工程> | build <工程> <java|kotlin|android|flutter-web|flutter-apk> | sdk doctor | sdk accept-licenses | sdk install ubuntu-platform | ide list | create <名称> <web|java|kotlin|android|flutter|empty> | tree <路径> | read <路径> | write <路径> <内容> | mkdir <路径> | run <工程> <命令> | ubuntu <工程> <命令> | sdk list | sdk ubuntu-list | sdk install <jdk|node|python|build|kotlin|android|flutter|ubuntu-android|ubuntu-flutter>\n共享工作区：/asw/ide-workspace；Android SDK 包由 sdkmanager 另行管理。"
                "list" -> root.listFiles().orEmpty().sortedBy { it.name }.joinToString("\n") { it.name + if (it.isDirectory) "/" else "" }
                "create" -> "已创建 ${createProject(arg(1), arg(2)).name}"
                "tree" -> resolve(arg(1)).walkTopDown().maxDepth(8).joinToString("\n") { it.relativeTo(root).path + if (it.isDirectory) "/" else "" }
                "read" -> resolve(arg(1)).readText()
                "write" -> { val f = resolve(arg(1)); arg(2); f.parentFile?.mkdirs(); f.writeText(args.drop(2).joinToString(" ")); "已保存 ${arg(1)}" }
                "mkdir" -> { val f = resolve(arg(1)); check(f.isDirectory || f.mkdirs()) { "无法创建目录" }; "已创建 ${arg(1)}" }
                "web", "install-web" -> openWebProject(arg(1), args[0] == "install-web")
                "run" -> return run(arg(1), args.drop(2).joinToString(" ").also { require(it.isNotBlank()) { "缺少命令" } })
                "ubuntu" -> return runUbuntu(arg(1), args.drop(2).joinToString(" ").also { require(it.isNotBlank()) { "缺少命令" } })
                "build" -> {
                    val project = arg(1)
                    val target = arg(2)
                    if (target == "java" || target == "kotlin") {
                        val sources = if (target == "kotlin") kotlinSourceArguments(project) else "Main.kt"
                        return run(project, IdeToolchains.buildCommand(target, sources), 900_000)
                    }
                    if (target == "android") {
                        val dir = resolve(project)
                        require(dir.isDirectory) { "工程目录不存在" }
                        IdeToolchains.ensureAndroidWrapper(appContext, dir)
                    }
                    if (target == "flutter-apk") {
                        IdeToolchains.ensureFlutterWrapperAsset(appContext, bus.linuxEnvironment().aswDir())
                        // 首次构建的 Gradle 任务还会下载并解包工程所需的 Android NDK。
                        return runUbuntu(project, IdeToolchains.buildCommand(target), 3_600_000)
                    }
                    return runUbuntu(project, IdeToolchains.buildCommand(target), 1_800_000)
                }
                "sdk" -> when (arg(1)) {
                    "list" -> return bus.linuxEnvironment().runCommand(environment + "for x in java javac kotlin kotlinc gradle flutter dart sdkmanager node npm python3 gcc; do if command -v \"\$x\" >/dev/null 2>&1; then printf '%s: ' \"\$x\"; command -v \"\$x\"; else echo \"\$x: 未安装\"; fi; done")
                    "ubuntu-list" -> return runUbuntu(".", "for x in java javac gradle flutter dart sdkmanager node npm python3 gcc; do if command -v \"\$x\" >/dev/null 2>&1; then printf '%s: ' \"\$x\"; command -v \"\$x\"; else echo \"\$x: 未安装\"; fi; done")
                    "doctor" -> return runUbuntu(".", IdeToolchains.doctor)
                    "accept-licenses" -> return runUbuntu(".", IdeToolchains.acceptLicenses, 900_000)
                    "install" -> {
                        if (arg(2) == "android") return synchronized(androidSdkInstallLock) {
                            bus.linuxEnvironment().runCommand(environment + installAndroidTools, 900_000)
                        }
                        val install = when (arg(2)) {
                            "jdk" -> "apk update && apk add openjdk17 && java -version && javac -version"
                            "node" -> "apk update && apk add nodejs npm && node --version && npm --version"
                            "python" -> "apk update && apk add python3 py3-pip && python3 --version"
                            "build" -> "apk update && apk add build-base git curl && gcc --version"
                            "kotlin" -> installKotlin
                            "flutter" -> installFlutter
                            "ubuntu-android" -> return installUbuntuSdk(installUbuntuAndroid)
                            "ubuntu-platform" -> return installUbuntuSdk(IdeToolchains.installPlatform)
                            "ubuntu-flutter" -> return installUbuntuSdk(installUbuntuFlutter)
                            else -> error("支持 jdk、node、python、build、kotlin、android、flutter、ubuntu-android、ubuntu-platform、ubuntu-flutter")
                        }
                        return bus.linuxEnvironment().runCommand(environment + install, 900_000)
                    }
                    else -> error("未知 sdk 操作")
                }
                else -> error("未知 ide 命令；输入 ide help")
            }
            ShellCommandResult(true, output)
        } catch (error: Exception) {
            ShellCommandResult(false, "IDE：${error.message ?: error.javaClass.simpleName}")
        }
    }

    companion object {
        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        /** ASL 共用锁：Alpine 安装器串行写各自的 base 归档，Ubuntu 走 withSetupLock。 */
        private val androidSdkInstallLock = Any()

        /**
         * commandlinetools-linux-13114758 固定总长 164760899，精确匹配才算完整。
         * 归档与 staging 都在调用方 base 下（同挂载），解包校验通过后才发布 latest。
         */
        private val installAndroidSdk = """
            neko_install_android_sdk() {
                base="${'$'}1"
                url="https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip"
                total=164760899
                archive="${'$'}base/commandlinetools-13114758.zip"
                staging="${'$'}base/.staging"
                sdkmanager="${'$'}base/cmdline-tools/latest/bin/sdkmanager"
                if [ -f "${'$'}sdkmanager" ]; then return 0; fi
                mkdir -p "${'$'}base/cmdline-tools"
                if [ ! -f "${'$'}archive" ] && [ -f /tmp/neko-android-tools.zip ]; then
                    mv /tmp/neko-android-tools.zip "${'$'}archive"
                fi
                tries=0
                while :; do
                    have="${'$'}(stat -c %s "${'$'}archive" 2>/dev/null || echo 0)"
                    if [ "${'$'}have" -gt "${'$'}total" ]; then rm -f "${'$'}archive"; have=0; fi
                    if [ "${'$'}have" -eq "${'$'}total" ]; then break; fi
                    tries="${'$'}((tries + 1))"
                    curl -fsS -L -C - --connect-timeout 30 -o "${'$'}archive" "${'$'}url" || true
                    have="${'$'}(stat -c %s "${'$'}archive" 2>/dev/null || echo 0)"
                    if [ "${'$'}have" -eq "${'$'}total" ]; then break; fi
                    if [ "${'$'}tries" -ge 3 ]; then
                        echo "Android SDK 下载未完成（${'$'}have/${'$'}total 字节），已保留 ${'$'}archive，可重复执行续传" >&2
                        return 1
                    fi
                    sleep 2
                done
                rm -rf "${'$'}staging"
                mkdir -p "${'$'}staging"
                if ! unzip -oq "${'$'}archive" -d "${'$'}staging"; then
                    rm -rf "${'$'}staging" "${'$'}archive"
                    echo "Android SDK 归档解包失败，已丢弃损坏归档" >&2
                    return 1
                fi
                if [ ! -f "${'$'}staging/cmdline-tools/bin/sdkmanager" ]; then
                    rm -rf "${'$'}staging" "${'$'}archive"
                    echo "Android SDK 归档缺少 sdkmanager 入口" >&2
                    return 1
                fi
                rm -rf "${'$'}base/cmdline-tools/latest"
                mv "${'$'}staging/cmdline-tools" "${'$'}base/cmdline-tools/latest"
                rm -rf "${'$'}staging"
                rm -f "${'$'}archive" /tmp/neko-android-tools.zip
            }
        """.trimIndent()

        private val installKotlin = """
            set -e
            apk update && apk add openjdk17 curl unzip bash
            base=/root/.local/share/neko-sdks/kotlin-2.1.21
            if [ ! -x "${'$'}base/kotlinc/bin/kotlinc" ]; then
                mkdir -p "${'$'}base"
                curl -fL https://github.com/JetBrains/kotlin/releases/download/v2.1.21/kotlin-compiler-2.1.21.zip -o /tmp/neko-kotlin.zip
                unzip -o /tmp/neko-kotlin.zip -d "${'$'}base"
            fi
            "${'$'}base/kotlinc/bin/kotlinc" -version
        """.trimIndent()

        private val installAndroidTools = """
            set -e
            apk update && apk add openjdk17 curl unzip bash
            base=/root/.local/share/neko-sdks/android
            $installAndroidSdk
            neko_install_android_sdk "${'$'}base"
            "${'$'}base/cmdline-tools/latest/bin/sdkmanager" --sdk_root="${'$'}base" --version
            echo '命令行工具已就绪。使用 sdkmanager --list 查看在线组件；安装组件及同意许可请在终端操作。原生 build-tools 需匹配设备架构。'
        """.trimIndent()

        private val installFlutter = """
            set -e
            apk update && apk add git bash curl unzip xz
            base=/root/.local/share/neko-sdks/flutter
            if [ ! -d "${'$'}base/.git" ]; then
                mkdir -p /root/.local/share/neko-sdks
                git clone --depth 1 --branch stable https://github.com/flutter/flutter.git "${'$'}base"
            fi
            "${'$'}base/bin/flutter" --version
            "${'$'}base/bin/flutter" doctor
        """.trimIndent()

        private val ubuntuEnvironment = """
            export FLUTTER_ALLOW_ROOT=true ANDROID_HOME=/asw/ide-sdks/android ANDROID_SDK_ROOT=/asw/ide-sdks/android
            export PATH=/asw/ide-sdks/flutter/bin:/asw/ide-sdks/android/cmdline-tools/latest/bin:${'$'}PATH
            # Flutter supports overriding the SDK host architecture when uname reports a different ABI.
            case "${'$'}(dpkg --print-architecture)" in
              amd64) export FLUTTER_HOST_ARCH=x64 ;;
              arm64) export FLUTTER_HOST_ARCH=arm64 ;;
            esac
        """.trimIndent()
        private val installUbuntuFlutter = """
            set -e
            export DEBIAN_FRONTEND=noninteractive
            apt-get update && apt-get install -y git curl unzip xz-utils zip libglu1-mesa
            base=/asw/ide-sdks/flutter
            if [ ! -d "${'$'}base/.git" ]; then
                mkdir -p /asw/ide-sdks
                git clone --depth 1 --branch stable https://github.com/flutter/flutter.git "${'$'}base"
            fi
            dart="${'$'}base/bin/cache/dart-sdk/bin/dart"
            if [ -f "${'$'}dart" ]; then
                # ELF e_machine: 62 is x86-64 and 183 is AArch64.
                dart_magic="${'$'}(od -An -tx1 -N4 "${'$'}dart" | tr -d '[:space:]')"
                dart_machine="${'$'}(od -An -tu2 -j18 -N2 "${'$'}dart" | tr -d '[:space:]')"
                case "${'$'}dart_magic:${'$'}{FLUTTER_HOST_ARCH:-}:${'$'}dart_machine" in
                  7f454c46:x64:183|7f454c46:arm64:62)
                    echo 'Dart SDK 缓存架构与 Ubuntu 不一致，重新下载对应版本。'
                    printf '\n' > "${'$'}base/bin/cache/engine-dart-sdk.stamp"
                    ;;
                esac
            fi
            # Dart SDK 下载被 curl 56 等中断时，上游会留下非空 dart-sdk-linux-*.zip；
            # 再次调用 --version 让 update_dart_sdk.sh 用 --continue-at - 续传。
            "${'$'}base/bin/flutter" --version || {
                status=${'$'}?
                set -- "${'$'}base"/bin/cache/dart-sdk-linux-*.zip
                [ -s "${'$'}1" ] || exit "${'$'}status"
                "${'$'}base/bin/flutter" --version
            }
            # doctor 会经 DeviceValidator 启动 adb fork-server，PRoot 跟踪该常驻
            # 子进程而不退出；完整诊断保留在 ide sdk doctor 与 ide ubuntu . flutter doctor -v。
        """.trimIndent()

        private val installUbuntuAndroid = """
            set -e
            export DEBIAN_FRONTEND=noninteractive
            apt-get update && apt-get install -y openjdk-17-jdk-headless curl unzip
            base=/asw/ide-sdks/android
            $installAndroidSdk
            neko_install_android_sdk "${'$'}base"
            "${'$'}base/cmdline-tools/latest/bin/sdkmanager" --sdk_root="${'$'}base" --version
            echo '使用 ide ubuntu . sdkmanager --list 查看组件；按许可要求安装平台及设备架构兼容的构建工具。'
        """.trimIndent()
    }
}
