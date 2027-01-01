package io.github.androiddesktop

import android.content.Context
import android.graphics.Rect
import android.util.Log


import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

class PrivilegedCoreClient(context: Context) {
    data class Result(val success: Boolean, val response: String)

    data class TrustedDisplayInfo(
        val displayId: Int,
        val streamName: String,
        val width: Int,
        val height: Int,
        val densityDpi: Int,
                val fps: Int,
        val codec: String,
        val trusted: Boolean,
        val mirror: Boolean = false,
        val instanceNanos: Long = 0L,
        val inputSourceDisplayId: Int = displayId,
        val sourceWidth: Int = 0,
        val sourceHeight: Int = 0,
        val sourceRotation: Int = 0,
    )

    data class TrustedDisplayCreateResult(
        val success: Boolean,
        val info: TrustedDisplayInfo?,
        val response: String,
    )

    private val application = context.applicationContext
    private val authToken = CoreAuthTokenStore(context.applicationContext).ensureToken()

    fun connectBondedBluetooth(address: String): Result {
        if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(address)) return Result(false, "蓝牙设备地址无效")
        val result = request("bluetooth-connect|$address", readTimeoutMs = 8_000)
        return when {
            result.response == "OK bluetooth-connect" -> Result(true, "系统已受理连接请求")
            result.response.startsWith("ERR bluetooth-connect ") -> Result(false, result.response.removePrefix("ERR bluetooth-connect "))
            result.response.startsWith("SocketTimeoutException") -> Result(false, "CORE 未在时限内返回结果，连接状态请以系统反馈为准")
            else -> Result(false, "已授权的 CORE 未连接或版本不支持蓝牙连接")
        }
    }

    fun disconnectBondedBluetooth(address: String): Result = bondedDeviceOperation(
        address = address,
        operation = "bluetooth-disconnect",
        acceptedMessage = "系统已受理断开请求",
        timeoutMessage = "CORE 未在时限内返回结果，断开状态请以系统反馈为准",
        unavailableMessage = "已授权的 CORE 未连接或版本不支持蓝牙断开",
    )

    fun forgetBondedBluetooth(address: String): Result = bondedDeviceOperation(
        address = address,
        operation = "bluetooth-forget",
        acceptedMessage = "系统已受理取消配对请求",
        timeoutMessage = "CORE 未在时限内返回结果，配对状态请以系统反馈为准",
        unavailableMessage = "已授权的 CORE 未连接或版本不支持取消配对",
    )

    private fun bondedDeviceOperation(
        address: String,
        operation: String,
        acceptedMessage: String,
        timeoutMessage: String,
        unavailableMessage: String,
    ): Result {
        if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(address)) {
            return Result(false, "蓝牙设备地址无效")
        }
        val result = request("$operation|$address", readTimeoutMs = 8_000)
        return when {
            result.response == "OK $operation" -> Result(true, acceptedMessage)
            result.response.startsWith("ERR $operation ") ->
                Result(false, result.response.removePrefix("ERR $operation "))
            result.response.startsWith("SocketTimeoutException") -> Result(false, timeoutMessage)
            else -> Result(false, unavailableMessage)
        }
    }

    fun connectedBondedBluetooth(): Set<String>? {
        val response = request("bluetooth-connected", readTimeoutMs = 8_000).response
        if (response == "OK bluetooth-connected") return emptySet()
        if (response.startsWith("OK bluetooth-connected ")) {
            val addresses = linkedSetOf<String>()
            val tokens = response.removePrefix("OK bluetooth-connected ").split(',')
            for (token in tokens) {
                if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(token) || !addresses.add(token)) {
                    Log.w(BLUETOOTH_TAG, "connectedBondedBluetooth 不可用：CORE 返回了无效地址列表")
                    return null
                }
            }
            return addresses
        }
        val reason = when {
            response.startsWith("ERR bluetooth-connected ") ->
                response.removePrefix("ERR bluetooth-connected ").take(120)
            response.startsWith("SocketTimeoutException") -> "查询超时"
            response == "empty response" -> "CORE 无响应"
            else -> "CORE 未连接、版本不支持或返回格式无效"
        }
        Log.w(BLUETOOTH_TAG, "connectedBondedBluetooth 不可用：$reason")
        return null
    }

    internal fun startStage(): Result = request("stage-start")

    fun ping(timeoutMs: Int = 1_500): Result =
        pingResult(request("ping", readTimeoutMs = pingTimeout(timeoutMs)))

    fun createTrustedDisplay(width: Int, height: Int, densityDpi: Int, fps: Int, remote: Boolean = false, localSurface: Boolean = false): TrustedDisplayCreateResult {
        require(width in 160..4096) { "invalid trusted display width=$width" }
        require(height in 160..4096) { "invalid trusted display height=$height" }
        require(densityDpi in 80..1000) { "invalid trusted display density=$densityDpi" }
        require(fps in 15..120) { "invalid trusted display fps=$fps" }
        val reclaim = reclaimOrphanSessionsOnce()
        if (!reclaim.success) {
            return TrustedDisplayCreateResult(false, null, "trusted display orphan reclaim failed: ${reclaim.response}")
        }
        if (localSurface && !remote) {
            val service = ShizukuCoreBridge.get(application).surfaceService
            if (service != null) {
                val reply = try {
                    service.createSurfaceDisplay(authToken, width, height, densityDpi, fps)
                } catch (e: android.os.RemoteException) {
                    android.util.Log.w("AndroiddesktopRender", "Surface service unavailable", e)
                    null
                }
                if (reply != null && reply.startsWith("OK ")) return parseTrustedDisplay(reply)
                if (reply != null && reply != "unavailable") {
                    android.util.Log.w("AndroiddesktopRender", "Using AVC after $reply")
                }
            }
        }
        val command = "display-create|$width|$height|$densityDpi|$fps" + if (remote) "|remote" else ""
        val raw = request(
            command,
            readTimeoutMs = 10_000,
        )
        if (!raw.success) return TrustedDisplayCreateResult(false, null, raw.response)
        return parseTrustedDisplay(raw.response)
    }

    fun createMirrorDisplay(width: Int, height: Int, fps: Int): TrustedDisplayCreateResult {
        require(width in 320..4096) { "invalid mirror width=$width" }
        require(height in 320..4096) { "invalid mirror height=$height" }
        require(fps in 15..120) { "invalid mirror fps=$fps" }
        val reclaim = reclaimOrphanSessionsOnce()
        if (!reclaim.success) {
            return TrustedDisplayCreateResult(false, null, "mirror orphan reclaim failed: ${reclaim.response}")
        }
        val raw = request("display-mirror|$width|$height|$fps", readTimeoutMs = 10_000)
        if (!raw.success) return TrustedDisplayCreateResult(false, null, raw.response)
        return parseMirrorDisplay(raw.response)
    }

    fun resizeTrustedDisplay(
        displayId: Int,
        packageName: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        fps: Int,
        live: Boolean = false,
    ): TrustedDisplayCreateResult {
        require(displayId >= 0) { "invalid displayId=$displayId" }
        require(width in 160..4096) { "invalid trusted display width=$width" }
        require(height in 160..4096) { "invalid trusted display height=$height" }
        require(densityDpi in 80..1000) { "invalid trusted display density=$densityDpi" }
        require(fps in 15..120) { "invalid trusted display fps=$fps" }
        val raw = request(
            "${if (live) "display-resize-live" else "display-resize"}|$displayId|${sanitizePackage(packageName)}|$width|$height|$densityDpi|$fps",
            readTimeoutMs = 12_000,
        )
        if (!raw.success) return TrustedDisplayCreateResult(false, null, raw.response)
        return parseTrustedDisplay(raw.response)
    }

    fun bindSurface(id: Int, surface: android.view.Surface): Boolean =
        ShizukuCoreBridge.get(application).surfaceService?.bindDisplaySurface(authToken, id, surface) == true

    fun openDisplayStream(streamName: String, readTimeoutMs: Int): CoreLocalTransport.Connection =
        CoreLocalTransport.connectStream(streamName, authToken, readTimeoutMs)

    fun setDisplayIdleOutput(displayId: Int, idle: Boolean): Result =
        request("display-idle-output|$displayId|$idle", readTimeoutMs = 2_000)

    fun setDisplayVisible(displayId: Int, visible: Boolean, releaseDelayMs: Long = 8_000L): Result =
        request("display-visibility|$displayId|$visible|${releaseDelayMs.coerceAtLeast(0L)}", readTimeoutMs = 8_000)

    fun setDisplayFrameLimit(displayId: Int, fps: Int, workerCpuPercent: Int = 100): Result =
        request("display-frame-limit|$displayId|$fps|$workerCpuPercent", readTimeoutMs = 8_000)

    fun displayStats(displayId: Int): Result = request("display-stats|$displayId", readTimeoutMs = 3_500)

    fun displayAccessibility(displayId: Int): Result =
        request("display-accessibility|$displayId", readTimeoutMs = 20_000)

    data class DisplayCapture(val bitmap: android.graphics.Bitmap?, val response: String)

    fun captureDisplay(displayId: Int): DisplayCapture {
        val result = request("display-capture|$displayId", readTimeoutMs = 12_000)
        if (!result.success) return DisplayCapture(null, result.response)
        return runCatching {
            val encoded = result.response.substringAfter(" png=", "")
            require(encoded.isNotEmpty()) { "core returned no image" }
            val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
            val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            DisplayCapture(bitmap, "displayId=$displayId source=live")
        }.getOrElse { DisplayCapture(null, "capture decode failed: ${it.message}") }
    }

    fun setWorkspaceVisible(visible: Boolean, fontScale: Float): Result =
        request("workspace-visibility|$visible|$fontScale", readTimeoutMs = 3_000)

    fun setDisplayProfile(displayId: Int, densityDpi: Int, fontScale: Float): Result =
        request("display-profile|$displayId|$densityDpi|$fontScale", readTimeoutMs = 8_000)

    fun taskConfiguration(displayId: Int, packageName: String, userId: Int): Result =
        request("task-configuration|$displayId|${sanitizePackage(packageName)}|$userId", readTimeoutMs = 3_000)

    fun releaseTrustedDisplay(displayId: Int): Result {

        require(displayId >= 0) { "invalid displayId=$displayId" }
        // The shell core now waits for the display's tasks to drain before releasing the
        // VirtualDisplay so the framework does not keep a stale InputMethodManager client bound to
        // the recycled display id. The read window therefore has to cover the core's teardown wait.
        return request("display-release|$displayId", readTimeoutMs = 8_000)
    }

    fun launch(displayId: Int, packageName: String, userId: Int = android.os.Process.myUid() / 100_000): Result =
        request(
            "launch|$displayId|${sanitizePackage(packageName)}|$userId",
            readTimeoutMs = 10_000,
        )

    /**
     * Starts a new task on an existing trusted, non-mirror display whose focus-isolation flags are
     * verified by the core. Rejects physical-display collisions instead of moving an existing task.
     */
    fun launchBackground(displayId: Int, packageName: String, userId: Int): Result {
        require(displayId > 0) { "invalid background displayId=$displayId" }
        require(userId >= 0) { "invalid userId=$userId" }
        return request(
            "launch-background|$displayId|${sanitizePackage(packageName)}|$userId",
            readTimeoutMs = 10_000,
        )
    }

    fun launchRemoteDesktop(displayId: Int, hostPackage: String, userId: Int = android.os.Process.myUid() / 100_000): Result =
        request("remote-desktop-launch|$displayId|${sanitizePackage(hostPackage)}|$userId", readTimeoutMs = 10_000)

    fun launchFileOnDisplay(displayId: Int, packageName: String, userId: Int, intent: android.content.Intent): Result =
        launchContentOnDisplay("file-launch", displayId, packageName, userId, intent, requireNotNull(intent.clipData?.getItemAt(0)?.uri))

    internal fun launchBrowserOnDisplay(displayId: Int, packageName: String, userId: Int, intent: android.content.Intent): Result =
        launchContentOnDisplay("browser-launch", displayId, packageName, userId, intent, requireNotNull(intent.data))

    private fun launchContentOnDisplay(
        command: String, displayId: Int, packageName: String, userId: Int,
        intent: android.content.Intent, uri: android.net.Uri,
    ): Result {
        val component = requireNotNull(intent.component)
        val json = org.json.JSONObject()
            .put("displayId", displayId).put("userId", userId)
            .put("sourceUserId", android.os.Process.myUid() / 100_000)
            .put("package", sanitizePackage(packageName)).put("component", component.flattenToString())
            .put("action", intent.action).put("mime", intent.type).put("uri", uri.toString())
        val encoded = android.util.Base64.encodeToString(json.toString().toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
        return request("$command|$encoded", readTimeoutMs = 10_000)
    }

    data class CloneCreateResult(val userId: Int?, val response: String)

    fun createClone(packageName: String, label: String): CloneCreateResult {
        val encoded = encodeCloneLabel(label)
        val parent = android.os.Process.myUid() / 100_000
        val raw = request("clone-create|${sanitizePackage(packageName)}|$encoded|$parent", readTimeoutMs = 190_000)
        val userId = if (raw.success) raw.response.substringAfter("userId=", "").substringBefore(' ').toIntOrNull() else null
        return CloneCreateResult(userId, raw.response)
    }

    fun cloneCatalog(): Result = request("clone-list|${android.os.Process.myUid() / 100_000}", readTimeoutMs = 8_000)

    fun renameClone(packageName: String, userId: Int, label: String): Result = request(
        "clone-rename|${android.os.Process.myUid() / 100_000}|$userId|${sanitizePackage(packageName)}|${encodeCloneLabel(label)}",
        readTimeoutMs = 8_000,
    )

    private fun encodeCloneLabel(label: String): String = android.util.Base64.encodeToString(
        label.toByteArray(Charsets.UTF_8), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP,
    )

    fun restoreTaskToMainDisplay(displayId: Int, packageName: String, userId: Int = android.os.Process.myUid() / 100_000): Result =
        request(
            "task-move|$displayId|0|${sanitizePackage(packageName)}|$userId",
            readTimeoutMs = 10_000,
        )

            fun systemWindowLaunch(packageName: String, bounds: Rect): Result {
        val safePackage = sanitizePackage(packageName)
        require(bounds.width() > 0 && bounds.height() > 0) { "invalid bounds=$bounds" }
        return request(
            "system-window-launch|$safePackage|${bounds.left.coerceAtLeast(0)}|${bounds.top.coerceAtLeast(0)}|${bounds.right.coerceAtLeast(1)}|${bounds.bottom.coerceAtLeast(1)}",
            readTimeoutMs = 10_000,
        )
    }

    internal fun taskCpuSample(displayId: Int, packageName: String, userId: Int): TaskCpuSample? {
        val result = request("task-cpu|$displayId|" + sanitizePackage(packageName) + "|$userId", readTimeoutMs = 2000)
        if (!result.success) {
            android.util.Log.w("AndroiddesktopRender", "Task CPU unavailable on display $displayId: " + result.response)
            return null
        }
        val fields = result.response.split(' ')
        return TaskCpuSample(fields[1].toLong(), fields[2].toLong(), fields[3].toLong())
    }

    internal fun restoreTask(displayId: Int, packageName: String, userId: Int): Result =
        request("restore-task|$displayId|${sanitizePackage(packageName)}|$userId", readTimeoutMs = 8_000)

    fun taskStatus(displayId: Int, packageName: String, userId: Int = android.os.Process.myUid() / 100_000): Result =
        request(
            "task-status|$displayId|${sanitizePackage(packageName)}|$userId",
            readTimeoutMs = 2_000,
        )

    fun tap(displayId: Int, x: Int, y: Int): Result =
        request("tap|$displayId|${x.coerceAtLeast(0)}|${y.coerceAtLeast(0)}", readTimeoutMs = 8_000)

    fun touch(
        displayId: Int,
        action: Int,
        x: Int,
        y: Int,
        downTimeMs: Long,
        eventTimeMs: Long,
        keepFocus: Boolean = false,
        localSurface: Boolean = false,
    ): Result {
        // A local output already has a Binder connection to its owner. Keep
        // delivery synchronous on the input lane, never on the view thread.
        if (localSurface) {
            val service = ShizukuCoreBridge.get(application).surfaceService
            if (service != null) {
                return try {
                    val response = service.touchSurface(authToken, displayId, action, x, y, downTimeMs, eventTimeMs, keepFocus)
                    Result(response.startsWith("OK"), response)
                } catch (error: android.os.RemoteException) {
                    // An uncertain delivery cannot be replayed as a second tap.
                    Result(false, "touch service: ${error.message}")
                }
            }
        }
        return requestInput(displayId,
            "touch|$displayId|$action|${x.coerceAtLeast(0)}|${y.coerceAtLeast(0)}|${downTimeMs.coerceAtLeast(0L)}|${eventTimeMs.coerceAtLeast(downTimeMs)}" +
                if (keepFocus) "|keep-focus" else "",
            readTimeoutMs = 1_200,
        )
    }

    internal fun keymapTouch(
        displayId: Int, action: Int, downTime: Long, eventTime: Long, points: String,
    ): Result = requestInput(displayId, "keymap-touch|$displayId|$action|$downTime|$eventTime|$points")

    fun key(displayId: Int, keyCode: Int): Result =
        requestInput(displayId, "key|$displayId|${keyCode.coerceAtLeast(0)}")

    fun keyEvent(
        displayId: Int,
        action: Int,
        keyCode: Int,
        downTimeMs: Long,
        eventTimeMs: Long,
        metaState: Int,
        repeatCount: Int,
    ): Result = requestInput(displayId,
        "key-event|$displayId|$action|${keyCode.coerceAtLeast(0)}|${downTimeMs.coerceAtLeast(0L)}|${eventTimeMs.coerceAtLeast(downTimeMs)}|$metaState|${repeatCount.coerceAtLeast(0)}",
        readTimeoutMs = 1_200,
    )

    fun pointer(
        displayId: Int,
        action: String,
        x: Int,
        y: Int,
        buttons: Int,
        actionButton: Int,
        metaState: Int = 0,
    ): Result {
        require(action in setOf("DOWN", "UP", "MOVE", "CANCEL", "HOVER_ENTER", "HOVER_MOVE", "HOVER_EXIT")) {
            "invalid pointer action=$action"
        }
        require(x >= 0 && y >= 0 && buttons >= 0 && actionButton >= 0 && metaState >= 0) {
            "invalid pointer state"
        }
        return requestInput(displayId,
            "pointer|$displayId|$action|$x|$y|$buttons|$actionButton|$metaState",
            readTimeoutMs = 1_200,
        )
    }

    fun scroll(
        displayId: Int,
        x: Int,
        y: Int,
        hScroll: Float,
        vScroll: Float,
        buttons: Int,
        metaState: Int = 0,
    ): Result {
        require(x >= 0 && y >= 0 && hScroll.isFinite() && vScroll.isFinite() && buttons >= 0 && metaState >= 0) {
            "invalid scroll state"
        }
        return requestInput(displayId,
            "scroll|$displayId|$x|$y|$hScroll|$vScroll|$buttons|$metaState",
            readTimeoutMs = 1_200,
        )
    }

    fun keyboard(
        displayId: Int,
        action: Int,
        keyCode: Int,
        metaState: Int = 0,
        repeatCount: Int = 0,
    ): Result {
        require(action == android.view.KeyEvent.ACTION_DOWN || action == android.view.KeyEvent.ACTION_UP)
        require(keyCode >= 0 && metaState >= 0 && repeatCount >= 0) { "invalid keyboard state" }
        return requestInput(displayId,
            "keyboard|$displayId|$action|$keyCode|$metaState|$repeatCount",
            readTimeoutMs = 1_200,
        )
    }

    fun releaseInput(displayId: Int): Result =
        requestInput(displayId, "release-input|$displayId", readTimeoutMs = 1_200)

    internal data class RetainedSurface(val pkg: String, val user: Int, val info: TrustedDisplayInfo)

    internal fun retainedSurfaces(): Map<Int, RetainedSurface>? {
        if (!ShizukuCoreBridge.get(application).reconnectSurfaceService()) return null
        val reply = request("display-retained", readTimeoutMs = 2_000)
        if (!reply.success) {
            android.util.Log.w("AndroiddesktopRecovery", "Cannot query retained surfaces: ${reply.response}")
            return null
        }
        return reply.response.split('|').drop(1).associate { record ->
            val parts = record.split(' ', limit = 3)
            val info = checkNotNull(parseTrustedDisplay(parts[2]).info)
            info.displayId to RetainedSurface(parts[0], parts[1].toInt(), info)
        }
    }

    private fun reclaimOrphanSessionsOnce(): Result = synchronized(PROCESS_SESSION_LOCK) {
        if (orphanSessionsReclaimed) return@synchronized Result(true, "OK display orphan reclaim already completed")
        val keep = pendingSurfaceKeys
        val command = if (keep.isEmpty()) "display-release-all" else "display-release-unclaimed|$keep"
        val reclaim = request(command, readTimeoutMs = 10_000)
        if (reclaim.success) orphanSessionsReclaimed = true
        reclaim
    }

    private fun parseTrustedDisplay(response: String): TrustedDisplayCreateResult {
        val prefix = when {
            response.startsWith("OK trustedDisplay ") -> "OK trustedDisplay "
            response.startsWith("OK display ") -> "OK display "
            else -> return TrustedDisplayCreateResult(false, null, "malformed trusted display response: $response")
        }
        val fields = response.removePrefix(prefix)
            .split(' ')
            .filter { it.isNotBlank() }
            .associate { token ->
                val separator = token.indexOf('=')
                require(separator > 0 && separator < token.lastIndex) { "invalid field=$token" }
                token.substring(0, separator) to token.substring(separator + 1)
            }
        return runCatching {
                        val trusted = when (fields["trusted"]) {
                "true" -> true
                "false" -> false
                else -> error("trusted flag missing")
            }
            val codec = fields.getValue("codec")

            check(codec == "avc" || codec == "surface") { "unsupported codec=$codec" }
            val info = TrustedDisplayInfo(
                displayId = fields.getValue("displayId").toInt(),
                streamName = fields.getValue("streamName"),
                width = fields.getValue("width").toInt(),
                height = fields.getValue("height").toInt(),
                densityDpi = fields.getValue("density").toInt(),
                                fps = fields.getValue("fps").toInt(),
                codec = codec,
                trusted = trusted,
                instanceNanos = fields["instance"]?.toLong() ?: 0L,
            )
            check(info.displayId >= 0) { "displayId=${info.displayId}" }
            check(if (codec == "surface") info.streamName == "surface_${info.displayId}" else info.streamName.startsWith("adesktop_stream_")) { "invalid display endpoint" }
            check(info.width in 160..4096 && info.height in 160..4096) { "size=${info.width}x${info.height}" }
            check(info.densityDpi in 80..1000) { "density=${info.densityDpi}" }
            check(info.fps in 15..120) { "fps=${info.fps}" }
            TrustedDisplayCreateResult(true, info, response)
        }.getOrElse { error ->
            TrustedDisplayCreateResult(
                false,
                null,
                "malformed trusted display response: ${error.message.orEmpty()} · $response",
            )
        }
    }

    private fun parseMirrorDisplay(response: String): TrustedDisplayCreateResult {
        val prefix = "OK displayMirror "
        if (!response.startsWith(prefix)) {
            return TrustedDisplayCreateResult(false, null, "malformed mirror response: $response")
        }
        val fields = response.removePrefix(prefix)
            .split(' ')
            .filter { it.isNotBlank() }
            .associate { token ->
                val separator = token.indexOf('=')
                require(separator > 0 && separator < token.lastIndex) { "invalid field=$token" }
                token.substring(0, separator) to token.substring(separator + 1)
            }
        return runCatching {
            check(fields.getValue("codec") == "avc") { "unsupported codec=${fields["codec"]}" }
            check(fields.getValue("trusted") == "false") { "mirror must not report trusted=true" }
            val inputSourceDisplayId = fields.getValue("inputSourceDisplayId").toInt()
            check(inputSourceDisplayId == 0) { "inputSourceDisplayId=$inputSourceDisplayId" }
            val info = TrustedDisplayInfo(
                displayId = fields.getValue("displayId").toInt(),
                streamName = fields.getValue("streamName"),
                width = fields.getValue("width").toInt(),
                height = fields.getValue("height").toInt(),
                densityDpi = 0,
                fps = fields.getValue("fps").toInt(),
                codec = "avc",
                trusted = false,
                mirror = true,
                inputSourceDisplayId = inputSourceDisplayId,
                sourceWidth = fields.getValue("sourceWidth").toInt(),
                sourceHeight = fields.getValue("sourceHeight").toInt(),
                sourceRotation = fields.getValue("sourceRotation").toInt(),
            )
            check(info.displayId > 0) { "displayId=${info.displayId}" }
            check(info.streamName.startsWith("adesktop_stream_")) { "invalid stream socket name" }
            check(info.width in 320..4096 && info.height in 320..4096) { "size=${info.width}x${info.height}" }
            check(info.fps in 15..120) { "fps=${info.fps}" }
            check(info.sourceWidth > 0 && info.sourceHeight > 0) {
                "source=${info.sourceWidth}x${info.sourceHeight}"
            }
            check(info.sourceRotation in 0..3) { "sourceRotation=${info.sourceRotation}" }
            TrustedDisplayCreateResult(true, info, response)
        }.getOrElse { error ->
            TrustedDisplayCreateResult(false, null, "malformed mirror response: ${error.message.orEmpty()} · $response")
        }
    }

    private data class InputChannel(
        val socket: CoreLocalTransport.Connection,
        val reader: BufferedReader,
        val writer: OutputStreamWriter,
    )

    private class InputLane {
        var connection: InputChannel? = null
        fun close() {
            val old = connection
            connection = null
            old?.socket?.close()
        }
    }

    private fun requestInput(
        displayId: Int,
        command: String,
        readTimeoutMs: Int = 1_200,
    ): Result {
        val lane = inputLanes[CoreIoDispatcher.inputLane(displayId)]
        return synchronized(lane) {
            try {
                val channel = lane.connection ?: CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, readTimeoutMs).let { socket ->
                    InputChannel(
                        socket = socket,
                        reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8)),
                        writer = OutputStreamWriter(socket.outputStream, Charsets.UTF_8),
                    ).also { lane.connection = it }
                }
                channel.socket.soTimeout = readTimeoutMs
                channel.writer.write(authToken)
                channel.writer.write('|'.code)
                channel.writer.write(command)
                channel.writer.write("\n")
                channel.writer.flush()
                val response = channel.reader.readLine()
                if (response == null) {
                    lane.close()
                    Result(false, "empty response")
                } else {
                    Result(response.startsWith("OK"), response)
                }
            } catch (error: Exception) {
                lane.close()
                Result(false, "${error.javaClass.simpleName}: ${error.message}")
            }
        }
    }

    private fun request(
        command: String,
        readTimeoutMs: Int = 3_500,
    ): Result = runCatching {
        val socket = takeControlSocket(readTimeoutMs)
        var reusable = false
        try {
            val response = exchange(socket, authToken, command)
            reusable = response?.success == true && socket.reusableControlRelay()
            response ?: Result(false, "empty response")
        } finally {
            if (reusable) parkControlRelay(socket) else socket.close()
        }
    }.getOrElse { Result(false, "${it.javaClass.simpleName}: ${it.message}") }

    private fun sanitizePackage(value: String): String {
        val normalized = value.trim()
        require(DesktopCoreNative.adbValidPackage(normalized)) { "invalid package: $value" }
        return normalized
    }

    companion object {
        // A wireless control connection starts a shell VM. Reuse one verified
        // relay between requests, never sharing an in-flight reader or replaying a command.
        private val idleControl = java.util.concurrent.atomic.AtomicReference<CoreLocalTransport.Connection?>()
        private val relayTimer by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
        private val expireControl = Runnable {
            idleControl.getAndSet(null)?.let { socket -> CoreIoDispatcher.execute { closeRelay(socket) } }
        }

        private fun closeRelay(socket: CoreLocalTransport.Connection) {
            try {
                socket.close()
            } catch (error: java.io.IOException) {
                Log.w("AndroiddesktopAdb", "Control relay close failed", error)
            }
        }

        private fun takeControlSocket(timeoutMs: Int): CoreLocalTransport.Connection {
            idleControl.getAndSet(null)?.let { socket ->
                if (socket.reusableControlRelay()) {
                    socket.soTimeout = timeoutMs
                    return socket
                }
                closeRelay(socket)
            }
            return CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, timeoutMs)
        }

        private fun parkControlRelay(socket: CoreLocalTransport.Connection) {
            if (!idleControl.compareAndSet(null, socket)) {
                closeRelay(socket)
                return
            }
            relayTimer.removeCallbacks(expireControl)
            relayTimer.postDelayed(expireControl, 30_000L)
        }

        private val PROCESS_SESSION_LOCK = Any()
        private val inputLanes = Array(CoreIoDispatcher.INPUT_LANE_COUNT) { InputLane() }
        private const val BLUETOOTH_TAG = "DesktopBluetooth"
        @Volatile private var orphanSessionsReclaimed = false
        @Volatile private var pendingSurfaceKeys = ""

        internal fun reserveSurfaces(keys: List<String>) {
            pendingSurfaceKeys = keys.joinToString(",")
        }

        private fun pingTimeout(timeoutMs: Int) = timeoutMs.coerceIn(250, 3_500)

        private fun pingResult(raw: Result): Result =
            if (raw.success && !isCurrentProtocolResponse(raw.response)) {
                Result(false, "stale core protocol · ${raw.response}")
            } else raw

        /** No credentials means not ready. Transport failures propagate to the status reader. */
        internal fun pingExisting(context: Context, timeoutMs: Int = 500): Boolean? {
            val token = CoreAuthTokenStore(context).existingToken() ?: return false
            // Reuse the registered broker. An app UID may not reach a shell socket directly.
            val socket = CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, pingTimeout(timeoutMs))
            val raw = socket.use { exchange(it, token, "ping") } ?: return null
            return pingResult(raw).success
        }

        private fun exchange(
            connection: CoreLocalTransport.Connection,
            authToken: String,
            command: String,
        ): Result? = connection.let { socket ->
            val writer = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
            writer.write(authToken)
            writer.write('|'.code)
            writer.write(command)
            writer.write("\n")
            writer.flush()
            val response = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8)).readLine().orEmpty()
            if (response.isEmpty()) null else Result(response.startsWith("OK"), response)
        }

        const val CORE_PROTOCOL_VERSION = 30

        fun isCurrentProtocolResponse(value: String): Boolean =
            value.startsWith("OK") && value.split(' ').contains("protocol=$CORE_PROTOCOL_VERSION")

    }

}
