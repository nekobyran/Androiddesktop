package io.github.androiddesktop

/**
 * 需求 18：伪终端（pty）JNI 桥。
 *
 * 普通应用无法通过 `ProcessBuilder` 建立 pty（管道没有终端语义），因此
 * `top` / `vi` / `less` 这类全屏 TUI 必须走 `forkpty` + `execvp`（Rust core
 * `terminal_pty` 模块）。这里只做最薄的一层封装：打开、读写、改窗口大小、等退出。
 *
 * [nativeOpen] 的返回值把子进程 pid 与 master fd 打包在一个 Long 里：
 * 高 32 位 = pid，低 32 位 = master fd，-1 表示失败。
 */
object TerminalPty {

    /** 一次 pty 会话的内核句柄。 */
    class Handle internal constructor(val fd: Int, val pid: Int) {
        @Volatile
        private var closed = false

        /** 阻塞读，返回字节数；0 / 负数表示对端关闭。 */
        fun read(buffer: ByteArray): Int = if (closed) -1 else nativeRead(fd, buffer, buffer.size)

        fun write(bytes: ByteArray): Int =
            when {
                closed -> -1
                bytes.isEmpty() -> 0
                else -> nativeWrite(fd, bytes, bytes.size)
            }

        /** 同步行列数（TIOCSWINSZ），内核会给前台进程组发 SIGWINCH。 */
        fun resize(cols: Int, rows: Int): Boolean = nativeResize(fd, cols, rows)

        /** 前台进程组；与 [pid] 不同说明当前有子进程（TUI）持有终端。 */
        fun foregroundPgrp(): Int = nativeForegroundPgrp(fd)

        /** 幂等关闭：会话 close() 与读线程收尾都会调用，避免重复关闭复用后的 fd。 */
        fun close() {
            if (closed) return
            closed = true
            nativeClose(fd)
        }

        /** 阻塞等待子进程退出，返回 shell 风格退出码。 */
        fun waitExit(): Int = nativeWaitPid(pid)
    }

    /** 最近一次打开失败的原因，供终端首行提示。 */
    @Volatile
    var lastError: String? = null
        private set

    val available: Boolean

    init {
        available = runCatching { System.loadLibrary("androiddesktop_core") }
            .onFailure { lastError = it.message ?: "无法加载 libandroiddesktop_core.so" }
            .isSuccess
    }

    /**
     * 在 pty 上启动 [argv]，失败返回 null（原因写入 [lastError]）。
     * [env] 以 `KEY=VALUE` 注入子进程环境。
     */
    fun open(
        argv: List<String>,
        cwd: String,
        env: Map<String, String>,
        cols: Int,
        rows: Int,
    ): Handle? {
        if (!available || argv.isEmpty()) return null
        val packed = runCatching {
            nativeOpen(argv.toTypedArray(), cwd, env.map { "${it.key}=${it.value}" }.toTypedArray(), cols, rows)
        }.getOrElse {
            lastError = it.message ?: it.toString()
            return null
        }
        if (packed < 0) {
            if (lastError == null) lastError = "forkpty 返回失败"
            return null
        }
        return Handle(fd = (packed and 0xFFFF_FFFFL).toInt(), pid = (packed ushr 32).toInt())
    }

    private external fun nativeOpen(
        argv: Array<String>,
        cwd: String,
        env: Array<String>,
        cols: Int,
        rows: Int,
    ): Long

    private external fun nativeRead(fd: Int, buffer: ByteArray, len: Int): Int
    private external fun nativeWrite(fd: Int, buffer: ByteArray, len: Int): Int
    private external fun nativeResize(fd: Int, cols: Int, rows: Int): Boolean
    private external fun nativeWaitPid(pid: Int): Int
    private external fun nativeClose(fd: Int)
    private external fun nativeForegroundPgrp(fd: Int): Int
}
