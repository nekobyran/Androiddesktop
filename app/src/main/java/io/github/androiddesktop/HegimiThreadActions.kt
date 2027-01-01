package io.github.androiddesktop

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** One live conversation collection per desktop, with independent window selections. */
internal class HegimiWindowSessions private constructor() {
    companion object {
        private val groups = java.util.WeakHashMap<Context,HegimiWindowSessions>()
        fun forHost(context: Context) = groups.getOrPut(context) { HegimiWindowSessions() }
    }
    val sessions = CopyOnWriteArrayList<HegimiConversation>()
    private val views = mutableMapOf<NekoAgentPanel, () -> Unit>()
    fun attach(panel: NekoAgentPanel, update: () -> Unit) { views[panel] = update }
    private val deferred = mutableSetOf<NekoAgentPanel>()
    private val main = Handler(Looper.getMainLooper())

    fun deferClose(panel:NekoAgentPanel):Boolean {
        if (views.keys.none { it!==panel && it !in deferred } || sessions.none { it.owner === panel }) {
            deferred.remove(panel)
            return false
        }
        deferred.add(panel)
        return true
    }

    fun notifyOthers(panel: NekoAgentPanel) {
        deferred.filter { owner -> sessions.none { it.owner===owner } || views.keys.all { it in deferred } }
            .forEach { owner -> main.post { owner.dispose() } }
        views.toMap().forEach { (other,update) -> if (other !== panel && other !in deferred) update() }
    }
    fun detach(panel: NekoAgentPanel) {
        deferred.remove(panel)
        views.remove(panel)
        if (views.isEmpty()) groups.remove(panel.context)
        else notifyOthers(panel)
    }
}

internal class HegimiThreadActions(
    private val context: Context,
    private val sessions: List<HegimiConversation>,
    private val projects: HegimiProjects,
    private val files: HegimiCodexFiles,
    private val emit: (JSONObject) -> Unit,
    private val notice: (String,Boolean) -> Unit,
    private val save: () -> Unit,
    private val start: (String) -> Unit,
    private val imageViews: NekoAgentImageViews,
    private val enabled: (String) -> Boolean,
    private val created: (HegimiConversation,HegimiConversation) -> Unit,
    private val window: (String) -> Unit,
    private val canReview: (String, Boolean) -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var speaker: TextToSpeech? = null
    private var speaking: String? = null
    @Volatile private var disposed = false

    private var copyingSession = false

    // Copy only existing host records. Plugins never supply roles, file paths or tool results.
    fun copySessionPrefix(request: JSONObject) {
        fun reject(reason: String) {
            emit(JSONObject().put("event", "session-copy-failed").put("message", reason))
        }
        val plugin = request.optString("pluginId")
        if (plugin != "official-session-tools" || !enabled(plugin)) {
            return reject("请先启用会话分支与摘录插件")
        }
        val source = sessions.firstOrNull { it.id==request.optString("sessionId") }
        val end = request.optInt("endExclusive")
        if (copyingSession) return reject("正在复制会话附件，请稍候")
        if (source == null || source.id != request.optString("sessionId") ||
            source.busy || end !in 1..source.messages.size) {
            return reject("会话正在运行或已改变，请重新选择消息")
        }
        val title = request.optString("title").trim().ifBlank { source.title }.take(80)
        val target = HegimiConversation(java.util.UUID.randomUUID().toString(), title, profileId = source.profileId, projectId = source.projectId)
        val prefix = source.messages.take(end)
        fun finish() {
            copyingSession = false
            if (disposed || sessions.none { it === source } || !enabled(plugin)) {
                imageViews.deleteSession(target.id)
                if (!disposed) reject("原会话已删除或插件已停用，未创建分支")
                return
            }
            created(source, target)
            emit(JSONObject().put("event", "session-copied").put("sessionId", target.id))
        }
        if (prefix.none { it.attachments.isNotEmpty() }) {
            target.messages.addAll(prefix)
            finish()
            return
        }
        copyingSession = true
        Thread({
            try {
                for (item in prefix) {
                    if (item.attachments.isEmpty()) target.messages.add(item)
                    else {
                        val images = imageViews.load(source.id, item.attachments)
                        target.messages.add(item.copy(attachments = imageViews.save(target.id, images)))
                    }
                }
                main.post { finish() }
            } catch (error: Exception) {
                imageViews.deleteSession(target.id)
                main.post {
                    copyingSession = false
                    reject("复制会话附件失败，原会话已保留。${error.message}")
                }
            }
        }, "hegimi-session-copy").apply { isDaemon = true }.start()
    }


    fun perform(request: JSONObject) {
        val id = request.optString("id")
        val session = sessions.firstOrNull { it.id == id } ?: return notice("对话已移除",true)
        val index = request.optInt("index",-1)
        try {
            when (request.getString("operation")) {
                "new" -> start(session.projectId)
                "window" -> window(id)
                "fork" -> {
                    val end = if (index < 0) session.messages.size else index+1
                    require(end>0) { "空对话还没有可分支的消息" }
                    copySessionPrefix(JSONObject().put("pluginId","official-session-tools").put("sessionId",id)
                        .put("endExclusive",end).put("title",session.title+" · 分支"))
                }
                "move" -> {
                    val project = request.getString("projectId")
                    val all = projects.list()
                    require((0 until all.length()).any { all.getJSONObject(it).getString("id")==project }) { "项目已不存在" }
                    require(session.parentSessionId==null) { "请移动主对话" }
                    val family = sessions.filter { it === session || it.parentSessionId == id }
                    require(family.none { it.busy || it.unfinished != null }) { "请先结束主对话和子代理的任务" }
                    family.forEach { it.projectId=project }
                    save()
                }
                "copy","share" -> {
                    val text = session.messages.asSequence().filter { it.role == "user" || it.role == "assistant" }
                        .joinToString("\n\n") { (if (it.role=="user") "用户\n" else "hegimi\n")+it.text }
                    require(text.isNotBlank()) { "没有可导出的对话正文" }
                    require(text.length <= 250000) { "内容过长，请使用会话摘录分段导出" }
                    if (request.optString("operation")=="copy") {
                        checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText(session.title,text))
                        notice("已复制对话正文",false)
                    } else {
                        val intent=Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT,session.title).putExtra(Intent.EXTRA_TEXT,text)
                        context.startActivity(Intent.createChooser(intent,"分享对话"))
                    }
                }
                "speak" -> {
                    val reply = session.messages.getOrNull(index)
                    require(reply?.role=="assistant") { "回复已改变，请重新选择" }
                    speak("$id.$index",checkNotNull(reply).text)
                }
                "review" -> review(session,request)
            }
        } catch (error: Exception) {
            notice(error.message ?: "无法操作会话",true)
        }
    }

    private fun review(session:HegimiConversation, request:JSONObject) {
        val undo = request.optBoolean("undo")
        check(canReview(session.id,undo) && (!undo || !session.busy)) { "请先结束运行并启用文件工具" }
        val ids=request.getJSONArray("editIds")
        val keys=(0 until ids.length()).map { ids.getString(it) }.distinct()
        require(keys.isNotEmpty()) { "没有可查看的文件变更" }
        val project=session.projectId
        executor.execute {
            val results=JSONArray()
            var failed:String?=null
            var restored=0
            for (key in if(undo) keys.asReversed() else keys) {
                val result = try {
                    check(!disposed && session in sessions && session.projectId==project && canReview(session.id,undo) &&
                        (!undo || !session.busy)) { "对话或授权发生变化" }
                    files.review(session.id,key,projects.roots(project)+projects.ideRoots(project),undo)
                } catch (error: Exception) {
                    JSONObject().put("ok",false).put("error",error.message ?: "无法读取变更")
                }
                results.put(result)
                if (!result.optBoolean("ok")) {
                    failed=result.optString("error","文件无法恢复")
                    if (undo) break
                } else restored++
            }
            val message=if(failed==null) "已撤销 $restored 项更改" else "已撤销 $restored 项。$failed"
            emit(JSONObject().put("event","thread-review").put("sessionId",session.id)
                .put("results",results).put("ok",failed==null).put("undo",undo).put("message",message))
        }
    }

    private fun stopSpeech() {
        speaking=null
        speaker?.stop()
        speaker?.shutdown()
        speaker=null
        if(!disposed) emit(JSONObject().put("event","thread-speech").put("key",""))
    }

    private fun speak(key:String, text:String) {
        val toggle = speaking == key
        stopSpeech()
        if(toggle)return
        speaking=key
        fun finish(error:Boolean) {
            if(speaking!=key)return
            stopSpeech()
            if(error)notice("无法朗读，请检查系统语音引擎和语言包",true)
        }
        speaker=TextToSpeech(context.applicationContext) { status ->
            main.post {
                if(disposed || speaking!=key)return@post
                val speech=speaker ?: return@post
                if(status!=TextToSpeech.SUCCESS)return@post finish(true)
                val parts=text.chunked(TextToSpeech.getMaxSpeechInputLength()-1)
                speech.setOnUtteranceProgressListener(object:UtteranceProgressListener() {
                    override fun onStart(utteranceId:String) = Unit
                    override fun onDone(utteranceId:String) {
                        if(utteranceId==parts.lastIndex.toString()) main.post { finish(false) }
                    }
                    @Deprecated("Android callback")
                    override fun onError(utteranceId:String) { main.post { finish(true) } }
                })
                if(parts.isEmpty()) return@post finish(true)
                for((i,part) in parts.withIndex()) {
                    if(speech.speak(part,TextToSpeech.QUEUE_ADD,null,i.toString())==TextToSpeech.ERROR)
                        return@post finish(true)
                }
                emit(JSONObject().put("event","thread-speech").put("key",key))
            }
        }
    }

    fun dispose() {
        disposed=true
        stopSpeech()
        executor.shutdownNow()
    }
}
