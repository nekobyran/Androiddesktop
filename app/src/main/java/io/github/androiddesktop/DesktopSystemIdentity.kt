package io.github.androiddesktop

import android.content.Context
import android.os.Build
import android.provider.Settings

/** Android exposes build information without shell commands or device identifiers. */
internal class DesktopSystemIdentity(context: Context) {
    val version = context.packageManager.getPackageInfo(context.packageName, 0)
        .versionName?.takeIf { it.isNotBlank() } ?: "未知版本"
    val device = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        ?.takeIf { it.isNotBlank() } ?: Build.MODEL
    val model = if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL
        else "${Build.MANUFACTURER} ${Build.MODEL}"
    val os = "Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}"
    val kernel = System.getProperty("os.version")?.takeIf { it.isNotBlank() } ?: "未提供"
    val firmware = Build.DISPLAY
    val patch = Build.VERSION.SECURITY_PATCH.takeIf { it.isNotBlank() } ?: "未提供"
    val architecture = Build.SUPPORTED_ABIS.firstOrNull() ?: "未提供"

    fun summary(windowMode: String) = listOf(
        "Androiddesktop $version", model, os, "内核 $kernel", "系统版本号 $firmware",
        "安全补丁 $patch", "设备架构 $architecture", "窗口管理 $windowMode",
    ).joinToString("\n")
}
