package io.github.androiddesktop

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import java.util.UUID

/** The composer only receives text. Android owns audio capture and recognition. */
internal class HegimiVoiceInput(
    private val activity: ComponentActivity,
    private val emit: (JSONObject) -> Unit,
    private val canListen: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val registry = activity.activityResultRegistry
    private val key = "hegimi-voice-" + UUID.randomUUID()
    private var session: String? = null
    private var recognizer: SpeechRecognizer? = null
    private var waitingForSystem = false
    private val timeout = Runnable { keyboard() }

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, "说出要输入的内容")

    private val systemInput = registry.register(key, ActivityResultContracts.StartActivityForResult()) { result ->
        waitingForSystem = false
        if (session == null) return@register
        if (result.resultCode == Activity.RESULT_OK) {
            accept(result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
        } else cancel()
    }

    private val permission = registry.register("$key-microphone", ActivityResultContracts.RequestPermission()) { granted ->
        waitingForSystem = false
        if (session == null) return@register
        when {
            !canListen() -> cancel()
            granted -> listen()
            else -> finish(error = "未获麦克风权限，可以使用输入法语音输入。", keyboard = true)
        }
    }

    fun toggle(id: String) {
        if (waitingForSystem) return
        if (recognizer != null) {
            report("finishing")
            recognizer?.stopListening()
            deadline(5000)
            return
        }
        session = id
        val request = intent()
        waitingForSystem = true
        report("system")
        try {
            systemInput.launch(request)
            return
        } catch (_: ActivityNotFoundException) {
            waitingForSystem = false
        } catch (_: SecurityException) {
            waitingForSystem = false
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            keyboard()
        } else if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) {
            listen()
        } else {
            waitingForSystem = true
            report("permission")
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun listen() {
        try {
            val service = SpeechRecognizer.createSpeechRecognizer(activity)
            recognizer = service
            service.setRecognitionListener(Listener(service))
            report("preparing")
            deadline(6000)
            service.startListening(intent())
        } catch (_: SecurityException) {
            finish(error = "系统未允许语音识别，请使用输入法麦克风。", keyboard = true)
        } catch (_: UnsupportedOperationException) {
            keyboard()
        }
    }

    private fun deadline(ms: Long) {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, ms)
    }

    private inner class Listener(private val owner: SpeechRecognizer) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (owner !== recognizer) return
            report("listening")
            deadline(60000)
        }

        override fun onEndOfSpeech() {
            if (owner !== recognizer) return
            report("finishing")
            deadline(8000)
        }

        override fun onResults(results: Bundle?) {
            if (owner === recognizer) accept(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        }

        override fun onError(error: Int) {
            if (owner !== recognizer) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    finish(error = "没听清，请再试一次。")
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> finish(error = "系统语音识别正忙，请稍后再试。")
                else -> keyboard()
            }
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun accept(results: List<String>?) {
        val text = results?.firstOrNull()?.trim().orEmpty()
        if (text.isEmpty()) finish(error = "没听清，请再试一次。") else finish(text = text)
    }

    private fun report(state: String, text: String = "", error: String = "", keyboard: Boolean = false) {
        emit(JSONObject().put("event", "composer-voice").put("sessionId", session)
            .put("state", state).put("text", text).put("error", error).put("keyboard", keyboard))
    }

    private fun keyboard() {
        if (canListen()) finish(error = "系统语音识别不可用，请点输入法的麦克风。", keyboard = true)
        else cancel()
    }

    private fun finish(text: String = "", error: String = "", keyboard: Boolean = false) {
        if (session == null) return
        main.removeCallbacks(timeout)
        val service = recognizer
        recognizer = null
        service?.destroy()
        report("idle", text, error, keyboard)
        session = null
    }

    fun retain(id: String) {
        if (session != id) cancel()
    }

    fun hide() {
        if (recognizer != null) cancel()
    }

    fun cancel() {
        recognizer?.cancel()
        finish()
    }

    fun dispose() {
        cancel()
        systemInput.unregister()
        permission.unregister()
    }
}
