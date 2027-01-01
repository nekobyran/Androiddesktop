package io.github.androiddesktop.files

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import io.github.androiddesktop.DesktopFeedback
import java.io.File
import java.io.IOException

internal object FileShareTargets {
    private val restricted = Regex("/Android/(data|obb)(/|$)", RegexOption.IGNORE_CASE)

    internal fun build(activity: Activity, paths: List<String>, targetPackage: String? = null): Intent {
        require(paths.isNotEmpty()) { "请先选择要分享的文件" }
        val streams = ArrayList<Uri>(paths.size)
        val types = linkedSetOf<String>()
        for (path in paths) {
            val source = File(path)
            require(source.isAbsolute) { "只能分享本地文件" }
            require(!restricted.containsMatchIn(path)) { "Android/data 和 Android/obb 中的受限文件不能直接分享" }
            val file = source.canonicalFile
            require(!restricted.containsMatchIn(file.path)) { "不能分享指向 Android 受限目录的文件" }
            require(!file.isDirectory) { "不能直接分享文件夹，请先压缩成文件" }
            require(file.isFile && file.canRead()) { "所选文件不存在或没有读取权限，未分享任何文件" }
            try {
                streams.add(FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file))
            } catch (error: IllegalArgumentException) {
                throw IllegalArgumentException("所选文件超出可分享范围，请先复制到本机下载目录", error)
            }
            types.add(FileFormatRegistry.mimeType(file.name))
        }

        val family = types.map { it.substringBefore('/') }.distinct().singleOrNull()
        return Intent(if (streams.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = types.singleOrNull() ?: family?.let { "$it/*" } ?: "*/*"
            if (streams.size == 1) putExtra(Intent.EXTRA_STREAM, streams.first())
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams)
            clipData = ClipData("文件", types.toTypedArray(), ClipData.Item(streams.first())).apply {
                for (index in 1 until streams.size) addItem(ClipData.Item(streams[index]))
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (targetPackage != null) setPackage(targetPackage)
        }
    }

    fun send(activity: Activity, paths: List<String>, targetPackage: String? = null) {
        fun report(message: String) = DesktopFeedback.show(activity.window.decorView, message, longDuration = true)
        val share = try {
            build(activity, paths, targetPackage)
        } catch (_: IOException) {
            return report("无法访问所选文件，请检查文件路径和读取权限")
        } catch (_: SecurityException) {
            return report("没有权限分享所选文件")
        } catch (error: IllegalArgumentException) {
            return report(error.message ?: "所选文件超出可分享范围，请先复制到本机下载目录")
        }
        try {
            activity.startActivity(if (targetPackage == null) Intent.createChooser(share, "分享文件") else share)
        } catch (_: ActivityNotFoundException) {
            val target = when (targetPackage) {
                "com.tencent.mobileqq" -> "QQ"
                "com.tencent.mm" -> "微信"
                null -> return report("系统没有可用的分享应用")
                else -> "目标应用"
            }
            report("${target}未安装或不支持接收所选文件")
        } catch (_: SecurityException) {
            report("系统不允许向目标应用分享所选文件")
        }
    }
}
