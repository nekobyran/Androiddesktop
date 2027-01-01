package io.github.androiddesktop

import java.io.IOException
import java.net.HttpURLConnection
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

/** Retries one provider exchange, never a conversation or its device actions. */
internal object HegimiRetry {
    const val LIMIT = 5
    private class Temporary(val seconds: Long?, status: Int) : IOException("模型服务暂时不可用（HTTP $status）")

    fun checkStatus(connection: HttpURLConnection, status: Int) {
        if (status == 408 || status == 429 || status in 500..599) {
            throw Temporary(connection.getHeaderField("Retry-After")?.toLongOrNull(), status)
        }
    }

    fun <T> request(emit: (AgentEngine.Step) -> Unit, exchange: ((AgentEngine.Step) -> Unit) -> T): T {
        var streamed = false
        var retries = 0
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            try {
                return exchange { step ->
                    if (step.role == "assistant_delta" && step.text.isNotEmpty()) streamed = true
                    emit(step)
                }
            } catch (failure: IOException) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val retryable = failure is Temporary || failure is ConnectException ||
                    failure is NoRouteToHostException || failure is UnknownHostException
                if (streamed || !retryable || retries == LIMIT) throw failure
                val delay = maxOf(1L shl retries, (failure as? Temporary)?.seconds ?: 0L)
                retries++
                emit(AgentEngine.Step("retry", "连接暂时失败，${delay} 秒后进行第 $retries/$LIMIT 次重试"))
                Thread.sleep(Math.multiplyExact(delay, 1000L))
            }
        }
    }
}
