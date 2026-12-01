package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.system.Os
import androidx.core.graphics.ColorUtils
import java.io.File

/**
 * Installs a compact Material 3 Wine visual style into the shared ASW prefix.
 *
 * The .msstyles is a resource-only PE with two colour variants. [prepare]
 * stages it in app-owned ASW storage and returns a shell fragment that applies the
 * matching HKCU/ThemeManager entry. The fragment also writes a marker only
 * after regedit and a registry readback both succeed, so a failed launch is
 * retried next time instead of being cached as applied.
 *
 * The returned command must be evaluated after wineboot has created the shared
 * prefix and with DISPLAY pointing at the session's Xvfb/VNC display.
 */
object AswMaterialTheme {
    private const val Version = "asw-m3-v3"
    private const val AssetPath = "asw/AswMaterial.msstyles"
    private const val RelativeDir = "material-theme"
    private const val GuestStagingDir = "/asw/material-theme"
    private const val GuestThemeDir = "/asw/prefix/drive_c/windows/Resources/Themes/AswMaterial"
    private const val GuestReg = "C:\\windows\\Resources\\Themes\\AswMaterial\\asw.reg"
    private const val Marker = "/asw/prefix/.asw-material-theme"

    /**
     * Stages the theme and returns a shell fragment suitable for the launch
     * script. `root` is the Android-side directory returned by
     * `LinuxEnvironment.aswDir()` (the guest sees it as /asw).
     */
    @Synchronized
    fun prepare(context: Context, root: File): String {
        val dark = ColorUtils.calculateLuminance(Material3Tokens.Surface) < 0.5
        val variant = if (dark) "AswDark" else "AswLight"
        val key = themeKey(dark)
        val dir = File(root, "$RelativeDir/$key").apply { mkdirs() }
        val guestStagingDir = "$GuestStagingDir/$key"
        installFiles(context, dir, variant, key)
        return "if [ \"\$(cat $Marker 2>/dev/null)\" != '$key' ] || " +
            "[ ! -f '$GuestThemeDir/AswMaterial.msstyles' ] || [ ! -f '$GuestThemeDir/asw.reg' ]; then " +
            "mkdir -p '$GuestThemeDir' && " +
            "cp '$guestStagingDir/AswMaterial.msstyles' '$GuestThemeDir/AswMaterial.msstyles' && " +
            "cp '$guestStagingDir/asw.reg' '$GuestThemeDir/asw.reg' && " +
            "WINEPREFIX=/asw/prefix wine regedit /S '$GuestReg' >/dev/null 2>&1 && " +
            "WINEPREFIX=/asw/prefix wine reg query " +
            "'HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\ThemeManager' /v DllName " +
            "2>/dev/null | grep -qi 'AswMaterial' && printf '%s' '$key' > $Marker; fi"
    }

    private fun installFiles(context: Context, dir: File, variant: String, key: String) {
        val theme = File(dir, "AswMaterial.msstyles")
        val reg = File(dir, "asw.reg")
        val state = File(dir, ".files-key")
        val current = runCatching { state.readText().trim() }.getOrNull()
        if (current == key && theme.isFile && reg.isFile) return

        writeAtomically(theme) { tmp ->
            context.assets.open(AssetPath).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
        }
        writeAtomically(reg) { tmp -> writeRegistry(tmp, variant) }
        runCatching { state.writeText(key) }
    }

    private fun writeAtomically(target: File, writer: (File) -> Unit) {
        val tmp = File(target.parentFile, target.name + ".new")
        runCatching { tmp.delete() }
        writer(tmp)
        try {
            Os.rename(tmp.absolutePath, target.absolutePath)
        } catch (error: Exception) {
            tmp.delete()
            throw error
        }
    }

    private fun writeRegistry(file: File, variant: String) {
        val text = buildString {
            append("Windows Registry Editor Version 5.00\r\n\r\n")
            append("[HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\ThemeManager]\r\n")
            append("\"ThemeActive\"=\"1\"\r\n")
            append("\"DllName\"=\"C:\\\\windows\\\\Resources\\\\Themes\\\\AswMaterial\\\\AswMaterial.msstyles\"\r\n")
            append("\"ColorName\"=\"$variant\"\r\n")
            append("\"SizeName\"=\"NormalSize\"\r\n")
            append("\"LoadedBefore\"=\"0\"\r\n\r\n")
            append("[HKEY_CURRENT_USER\\Control Panel\\Colors]\r\n")
            colors().forEach { (name, value) -> append("\"$name\"=\"$value\"\r\n") }
        }
        file.outputStream().use { output ->
            output.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            output.write(text.toByteArray(Charsets.UTF_16LE))
        }
    }

    private fun colors(): Map<String, String> {
        val surface = Material3Tokens.Surface
        val container = Material3Tokens.SurfaceContainer
        val high = Material3Tokens.SurfaceContainerHigh
        val highest = Material3Tokens.SurfaceContainerHighest
        val lowest = Material3Tokens.SurfaceContainerLowest
        val primary = Material3Tokens.Primary
        val onPrimary = Material3Tokens.OnPrimary
        val onSurface = Material3Tokens.OnSurface
        val onVariant = Material3Tokens.OnSurfaceVariant
        val outline = Material3Tokens.Outline
        val outlineVariant = Material3Tokens.OutlineVariant
        return linkedMapOf(
            "Scrollbar" to color(container),
            "Background" to color(surface),
            "ActiveTitle" to color(container),
            "InactiveTitle" to color(container),
            "Menu" to color(container),
            "Window" to color(lowest),
            "WindowFrame" to color(outline),
            "MenuText" to color(onSurface),
            "WindowText" to color(onSurface),
            "TitleText" to color(onSurface),
            "ActiveBorder" to color(container),
            "InactiveBorder" to color(container),
            "AppWorkSpace" to color(Material3Tokens.SurfaceContainerLow),
            "Hilight" to color(primary),
            "HilightText" to color(onPrimary),
            "ButtonFace" to color(high),
            "ButtonShadow" to color(outlineVariant),
            "GrayText" to color(outline),
            "ButtonText" to color(onSurface),
            "InactiveTitleText" to color(onVariant),
            "ButtonHilight" to color(lowest),
            "ButtonDkShadow" to color(outline),
            "ButtonLight" to color(highest),
            "InfoText" to color(onSurface),
            "InfoWindow" to color(high),
            "ButtonAlternateFace" to color(container),
            "HotTrackingColor" to color(primary),
            "GradientActiveTitle" to color(container),
            "GradientInactiveTitle" to color(container),
            "MenuHilight" to color(Material3Tokens.PrimaryContainer),
            "MenuBar" to color(container),
        )
    }

    private fun color(argb: Int): String =
        "${Color.red(argb)} ${Color.green(argb)} ${Color.blue(argb)}"

    private fun themeKey(dark: Boolean): String = buildString {
        append(Version)
        append(if (dark) "-dark-" else "-light-")
        listOf(
            Material3Tokens.Surface,
            Material3Tokens.SurfaceContainerLowest,
            Material3Tokens.SurfaceContainer,
            Material3Tokens.SurfaceContainerHigh,
            Material3Tokens.Primary,
            Material3Tokens.OnPrimary,
            Material3Tokens.OnSurface,
            Material3Tokens.OnSurfaceVariant,
            Material3Tokens.Outline,
        ).forEach { append(Integer.toHexString(it)); append('-') }
    }
}
