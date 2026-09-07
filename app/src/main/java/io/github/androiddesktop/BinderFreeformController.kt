package io.github.androiddesktop

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * Native Freeform task control through Shizuku's Binder proxy.
 *
 * This is deliberately separate from the Shell Task route: task discovery, windowing-mode changes,
 * resize and remove are IActivityTaskManager Binder transactions. Shell commands are not used here.
 */
class BinderFreeformController(context: Context) {
    data class Result(
        val success: Boolean,
        val taskId: Int? = null,
        val message: String,
    )

        private val appContext = context.applicationContext
    private val shizuku = ShizukuCoreBridge.get(appContext)

        fun launch(packageName: String, bounds: Rect): Result {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result(false, message = "Binder Freeform 需要 Android 10 或更高版本")
        }
        val safePackage = packageName.trim().takeIf(DesktopCoreNative::adbValidPackage)
            ?: return Result(false, message = "Binder Freeform：目标包名无效")
        val status = shizuku.status()
        if (!status.privileged) return Result(false, message = "Binder Freeform：${status.message}")

                val submitted = submitActivityTask(safePackage)
        if (!submitted.success) return Result(false, message = "Binder Freeform 启动 Activity 失败：${submitted.message}")


        var taskId: Int? = null
        val deadline = System.nanoTime() + 3_000_000_000L
        var lastError = ""
        while (taskId == null && System.nanoTime() < deadline) {
            val tasks = runCatching { getTasks() }.getOrElse {
                lastError = "${it.javaClass.simpleName}: ${it.message.orEmpty()}"
                emptyList()
            }
            taskId = tasks.firstOrNull { info ->
                info.baseIntent?.component?.packageName == safePackage ||
                    info.topActivity?.packageName == safePackage ||
                    info.baseActivity?.packageName == safePackage
            }?.taskId
            if (taskId == null) Thread.sleep(60L)
        }
        val activeTask = taskId
            ?: return Result(false, message = "Binder Freeform：3 秒内未从 IActivityTaskManager.getTasks 找到 $safePackage${lastError.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()}")

        val mode = setTaskWindowingMode(activeTask, WINDOWING_MODE_FREEFORM)
        if (!mode.success) return Result(false, activeTask, "Binder Freeform：taskId=$activeTask 设置 freeform 失败：${mode.message}")
        val resized = resize(activeTask, bounds)
        if (!resized.success) return Result(false, activeTask, "Binder Freeform：taskId=$activeTask resize 失败：${resized.message}")
        return Result(
            true,
            activeTask,
            "Binder Freeform · taskId=$activeTask · windowingMode=$WINDOWING_MODE_FREEFORM · bounds=${Rect(bounds)} · uid=${status.uid ?: "?"}",
        )
    }

            private fun submitActivityTask(packageName: String): Result {
        val intent = appContext.packageManager.getLaunchIntentForPackage(packageName)
            ?: return Result(false, message = "未找到可启动入口: $packageName")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            appContext.startActivity(intent)
            Result(true, message = "已提交普通新 Task；未使用 Android 系统分屏")
        }.getOrElse { error ->
            Result(false, message = "启动失败：${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
    }

    fun resize(taskId: Int, bounds: Rect): Result = transact(
        method = "resizeTask",
        writeRequest = { data ->
            data.writeInt(taskId)
            writeRect(data, bounds)
            data.writeInt(RESIZE_MODE_USER_FORCED)
        },
        readReply = { reply ->
            reply.readException()
            val accepted = if (reply.dataAvail() >= Int.SIZE_BYTES) reply.readInt() != 0 else true
            Result(accepted, taskId, "IActivityTaskManager.resizeTask taskId=$taskId bounds=${Rect(bounds)} accepted=$accepted")
        },
    )

    fun remove(taskId: Int): Result = transact(
        method = "removeTask",
        writeRequest = { data -> data.writeInt(taskId) },
        readReply = { reply ->
            reply.readException()
            val removed = if (reply.dataAvail() >= Int.SIZE_BYTES) reply.readInt() != 0 else true
            Result(removed, taskId, "IActivityTaskManager.removeTask taskId=$taskId removed=$removed")
        },
    )

    private fun setTaskWindowingMode(taskId: Int, mode: Int): Result = transact(
        method = "setTaskWindowingMode",
        writeRequest = { data ->
            data.writeInt(taskId)
            data.writeInt(mode)
            data.writeBoolean(true)
        },
        readReply = { reply ->
            reply.readException()
            val accepted = if (reply.dataAvail() >= Int.SIZE_BYTES) reply.readInt() != 0 else true
            Result(accepted, taskId, "IActivityTaskManager.setTaskWindowingMode taskId=$taskId mode=$mode accepted=$accepted")
        },
    )

    private fun getTasks(): List<ActivityManager.RunningTaskInfo> = transactValue(
        method = "getTasks",
        writeRequest = { data ->
            data.writeInt(MAX_TASKS)
            data.writeBoolean(false) // filterOnlyVisibleRecents
            data.writeBoolean(false) // keepIntentExtra
            data.writeInt(INVALID_DISPLAY)
        },
        readReply = { reply ->
            reply.readException()
            reply.createTypedArrayList(ActivityManager.RunningTaskInfo.CREATOR).orEmpty()
        },
    )

    private fun <T> transactValue(
        method: String,
        writeRequest: (Parcel) -> Unit,
        readReply: (Parcel) -> T,
    ): T {
        val binder = privilegedActivityTaskBinder()
        val code = transactionCode(method)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(I_ACTIVITY_TASK_MANAGER)
            writeRequest(data)
            if (!binder.transact(code, data, reply, 0)) {
                throw RemoteException("IActivityTaskManager.$method transact returned false")
            }
            return readReply(reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun transact(
        method: String,
        writeRequest: (Parcel) -> Unit,
        readReply: (Parcel) -> Result,
    ): Result = runCatching {
        transactValue(method, writeRequest, readReply)
    }.getOrElse { error ->
        Result(false, message = "IActivityTaskManager.$method Binder 失败：${error.javaClass.simpleName}: ${error.message.orEmpty()}")
    }


    private fun privilegedActivityTaskBinder(): IBinder {
        val raw = SystemServiceHelper.getSystemService(ACTIVITY_TASK_SERVICE)
            ?: throw IllegalStateException("ServiceManager 未返回 activity_task binder")
        return ShizukuBinderWrapper(raw)
    }

    private fun transactionCode(method: String): Int =
        SystemServiceHelper.getTransactionCode(I_ACTIVITY_TASK_MANAGER_STUB, method)
            ?: error("当前 Android 缺少 IActivityTaskManager.TRANSACTION_$method")

    private fun writeRect(parcel: Parcel, bounds: Rect) {
        parcel.writeInt(1)
        bounds.writeToParcel(parcel, 0)
    }

    private companion object {
        const val ACTIVITY_TASK_SERVICE = "activity_task"
        const val I_ACTIVITY_TASK_MANAGER = "android.app.IActivityTaskManager"
        const val I_ACTIVITY_TASK_MANAGER_STUB = "android.app.IActivityTaskManager\$Stub"
        const val WINDOWING_MODE_FREEFORM = 5
        const val RESIZE_MODE_USER_FORCED = 3
                const val MAX_TASKS = 96
        const val INVALID_DISPLAY = -1

    }
}
