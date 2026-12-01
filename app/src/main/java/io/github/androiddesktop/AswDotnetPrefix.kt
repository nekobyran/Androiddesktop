package io.github.androiddesktop

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.util.UUID

/** Installs in a private copy so an MSI failure cannot remove an existing shared CLR. */
internal class AswDotnetPrefix(
    private val root: File,
    private val cache: File,
    private val ubuntu: AswUbuntuRuntime,
) {
    val active = File(root, "prefix")
    private val previous = File(root, ".dotnet-prefix-previous")

    fun recover() {
        if (!exists(active) && exists(previous)) Os.rename(previous.path, active.path)
    }

    fun stage(): File {
        val candidate = File(root, ".dotnet-prefix-install-${UUID.randomUUID()}")
        check(candidate.mkdir()) { "无法创建 .NET 安装目录" }
        try {
            val copy = ubuntu.runCommand(
                "cp -a --no-preserve=links --reflink=auto /asw/prefix/. '/asw/${candidate.name}/'",
                timeoutMs = 3_600_000,
                user = true,
            )
            check(copy.success) { "无法复制共享前缀：${copy.output.ifBlank { copy.exitCode.toString() }}" }
            return candidate
        } catch (error: Exception) {
            discard(candidate)
            throw error
        }
    }

    /** A missing active path and a previous path identify an interrupted promotion. */
    fun activate(candidate: File) {
        if (exists(previous)) moveToCache(previous)
        Os.rename(active.path, previous.path)
        try {
            Os.rename(candidate.path, active.path)
        } catch (error: ErrnoException) {
            runCatching { recover() }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
        discard(previous)
    }

    fun discard(directory: File) {
        runCatching {
            if (exists(directory)) moveToCache(directory)
        }.onFailure { Log.w(TAG, "无法移出本次 .NET 安装目录 ${directory.name}", it) }
    }

    fun hasNativeLoader(prefix: File = active): Boolean = listOf("system32", "syswow64").all { arch ->
        val loader = File(prefix, "drive_c/windows/$arch/mscoree.dll")
        runCatching {
            if (!OsConstants.S_ISREG(Os.lstat(loader.path).st_mode)) return@runCatching false
            val header = ByteArray(84)
            val length = loader.inputStream().use { it.read(header) }
            // Wine marks its built-in and placeholder binaries immediately after IMAGE_DOS_HEADER.
            val signature = String(header, 64, 20, Charsets.US_ASCII)
            length == header.size && String(header, 0, 2, Charsets.US_ASCII) == "MZ" &&
                !signature.startsWith("Wine builtin DLL") && !signature.startsWith("Wine placeholder DLL")
        }.getOrDefault(false)
    }

    /** The 4.0 MSI installs the native loader that the 4.8 MSI does not carry. */
    fun msiInstallScript(timedWine: String): String = """
        make_install_file_writable() {
          path="${'$'}1"
          [ -L "${'$'}path" ] || return 0
          source=${'$'}(readlink -f -- "${'$'}path") || return 1
          case "${'$'}source" in
            '${AswUbuntuRuntime.ProtonRoot}/files/lib/wine/'*) ;;
            *) echo ".NET 安装文件链接超出 Proton 目录：${'$'}path" >&2; return 1 ;;
          esac
          temp=${'$'}(mktemp "${'$'}{path%/*}/.neko-dotnet-XXXXXX") || return 1
          if ! cp -p -- "${'$'}source" "${'$'}temp" || ! chmod u+rw -- "${'$'}temp" ||
             ! mv -fT -- "${'$'}temp" "${'$'}path"; then
            rm -f -- "${'$'}temp"
            echo "无法为 .NET MSI 准备 ${'$'}path" >&2
            return 1
          fi
        }
        windows=/asw/prefix/drive_c/windows
        for arch in system32 syswow64; do
          for name in mscoree.dll dxva2.dll evr.dll uiautomationcore.dll; do
            make_install_file_writable "${'$'}windows/${'$'}arch/${'$'}name" || exit 1
          done
        done
        for arch in Framework Framework64; do
          for name in diasymreader.dll ngen.exe; do
            make_install_file_writable "${'$'}windows/Microsoft.NET/${'$'}arch/v4.0.30319/${'$'}name" || exit 1
          done
        done
        install_x64_msi() {
          WINEDLLOVERRIDES=fusion=b wine 'C:\windows\system32\msiexec.exe' /i "${'$'}1" EXTUI=1 /qn /norestart
          status=${'$'}?
          if [ "${'$'}status" != 0 ] && [ "${'$'}status" != 194 ]; then
            echo "Microsoft MSI 安装失败：${'$'}1（退出 ${'$'}status）" >&2
            return "${'$'}status"
          fi
        }
        payload=${'$'}(mktemp -d /asw/prefix/drive_c/neko-dotnet-XXXXXX) || exit 1
        windows_payload="C:\\${'$'}{payload##*/}"
        if ! wine /asw/downloads/dotNetFx40_Full_x86_x64.exe "/x:${'$'}windows_payload\\net40" /q ||
           [ ! -f "${'$'}payload/net40/netfx_Core_x64.msi" ] || [ ! -f "${'$'}payload/net40/netfx_Core.mzz" ]; then
          echo "无法展开 Microsoft .NET 4.0 x64 安装包" >&2
          exit 1
        fi
        if [ -f "${'$'}payload/net40/RGB9RAST_x64.msi" ]; then
          install_x64_msi "${'$'}windows_payload\\net40\\RGB9RAST_x64.msi" || exit "${'$'}?"
        fi
        install_x64_msi "${'$'}windows_payload\\net40\\netfx_Core_x64.msi" || exit "${'$'}?"
        for arch in Framework Framework64; do
          path="${'$'}windows/Microsoft.NET/${'$'}arch/v4.0.30319"
          if [ ! -f "${'$'}path/clr.dll" ]; then
            echo "Microsoft .NET 4.0 MSI 未安装 ${'$'}arch 的 CLR" >&2
            exit 1
          fi
          make_install_file_writable "${'$'}path/fusion.dll" || exit 1
        done
        $timedWine winecfg -v win7 >/dev/null || { echo "无法为 .NET 4.8 设置 Windows 7 模式" >&2; exit 1; }
        if ! wine /asw/downloads/ndp48-x86-x64-allos-enu.exe "/x:${'$'}windows_payload\\net48" /q ||
           [ ! -f "${'$'}payload/net48/netfx_Full_x64.msi" ] || [ ! -f "${'$'}payload/net48/netfx_Full.mzz" ]; then
          echo "无法展开 Microsoft .NET 4.8 x64 安装包" >&2
          exit 1
        fi
        install_x64_msi "${'$'}windows_payload\\net48\\netfx_Full_x64.msi" || exit "${'$'}?"
        wine reg add 'HKCU\Software\Wine\DllOverrides' /v mscoree /d native /f || exit "${'$'}?"
    """.trimIndent()

    private fun moveToCache(directory: File) {
        val retired = File(cache, "asw-dotnet")
        check(retired.isDirectory || retired.mkdirs()) { "无法创建 .NET 安装缓存目录" }
        Os.rename(directory.path, File(retired, UUID.randomUUID().toString()).path)
    }

    private fun exists(file: File): Boolean = try {
        Os.lstat(file.path)
        true
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) false else throw error
    }

    private companion object {
        const val TAG = "AswDotnetPrefix"
    }
}
