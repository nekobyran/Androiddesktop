package io.github.androiddesktop

import android.net.Uri
import android.os.SystemClock
import android.text.Html
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.NativeOfficeEngine
import io.github.androiddesktop.office.OfficeWindowPanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.libreoffice.kit.Document
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class OfficeCommentsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun writerCommentsUseUtf8NativeCommandsAndSurviveReopen() {
        val source = File(folder("writer"), "comments.fodt").apply { writeText(writerFixture(), Charsets.UTF_8) }
        var exported: File? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            var session = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
            try {
                assertEquals(Document.DOCTYPE_TEXT, session.documentType)
                NativeOfficeEngine.command(session, ".uno:GoToEndOfDoc", "{}").await()
                addComment(session, WRITER_INITIAL)

                var comment = requireWriterComment(session, WRITER_INITIAL)
                val id = comment.getLong("id")
                assertTrue("Writer initial comment must preserve emoji", writerText(comment).contains(WRITER_INITIAL))

                editComment(session, id, WRITER_EDITED)
                comment = writerCommentById(session, id)
                assertTrue("Writer edit must replace the comment text", writerText(comment).contains(WRITER_EDITED))

                replyToWriter(session, id, WRITER_REPLY)
                val reply = writerReplies(session, id).single()
                val replyId = reply.getLong("id")
                assertTrue("Writer reply must be linked to its root", writerText(reply).contains(WRITER_REPLY))

                deleteComment(session, ".uno:DeleteComment", replyId)
                assertTrue("Writer reply must be removed", writerReplies(session, id).isEmpty())
                deleteComment(session, ".uno:DeleteComment", id)
                assertEquals("Writer root must be removed", 0, writerComments(session).length())

                addComment(session, WRITER_PERSISTED)
                val saved = NativeOfficeEngine.export(session, "odt", retain = true).await()
                exported = saved
                NativeOfficeEngine.close(session).await()
                session = NativeOfficeEngine.open(activity, Uri.fromFile(saved), "writer-comments.odt").await()
                assertEquals(Document.DOCTYPE_TEXT, session.documentType)
                requireWriterComment(session, WRITER_PERSISTED)
            } finally {
                NativeOfficeEngine.close(session).await()
                exported?.let { NativeOfficeEngine.discardExport(it).await() }
            }
        }
    }

    @Test
    fun writerCommentResolveCommandsToggleThreadAndPersist() {
        val source = File(folder("writer-resolve"), "comments.fodt").apply { writeText(writerFixture(), Charsets.UTF_8) }
        var exported: File? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            var session = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
            try {
                assertEquals(Document.DOCTYPE_TEXT, session.documentType)
                NativeOfficeEngine.command(session, ".uno:GoToEndOfDoc", "{}").await()
                addComment(session, WRITER_RESOLVE_ROOT)
                val rootId = requireWriterComment(session, WRITER_RESOLVE_ROOT).getLong("id")
                replyToWriter(session, rootId, WRITER_RESOLVE_REPLY)
                val replyId = writerReplies(session, rootId).single().getLong("id")

                assertFalse("Writer root starts unresolved", writerResolved(session, rootId))
                assertFalse("Writer reply starts unresolved", writerResolved(session, replyId))
                resolveWriterComment(session, ".uno:ResolveComment", rootId)
                assertTrue("ResolveComment resolves its root", writerResolved(session, rootId))
                assertFalse("ResolveComment leaves the reply unchanged", writerResolved(session, replyId))

                resolveWriterComment(session, ".uno:ResolveComment", rootId)
                assertFalse("Repeating ResolveComment reopens its root", writerResolved(session, rootId))
                assertFalse("Reopening the root leaves the reply unchanged", writerResolved(session, replyId))

                resolveWriterComment(session, ".uno:ResolveComment", replyId)
                assertFalse("Resolving only the reply leaves the root unchanged", writerResolved(session, rootId))
                assertTrue("ResolveComment resolves the selected reply", writerResolved(session, replyId))

                resolveWriterComment(session, ".uno:ResolveCommentThread", rootId)
                assertTrue("ResolveCommentThread resolves the root of a partially resolved thread", writerResolved(session, rootId))
                assertTrue("ResolveCommentThread resolves every reply", writerResolved(session, replyId))

                resolveWriterComment(session, ".uno:ResolveCommentThread", rootId)
                assertFalse("Repeating ResolveCommentThread reopens the root", writerResolved(session, rootId))
                assertFalse("Repeating ResolveCommentThread reopens every reply", writerResolved(session, replyId))

                resolveWriterComment(session, ".uno:ResolveCommentThread", rootId)
                val saved = NativeOfficeEngine.export(session, "odt", retain = true).await()
                exported = saved
                NativeOfficeEngine.close(session).await()
                session = NativeOfficeEngine.open(activity, Uri.fromFile(saved), "writer-resolved-comments.odt").await()

                assertEquals(Document.DOCTYPE_TEXT, session.documentType)
                val reopenedRoot = requireWriterComment(session, WRITER_RESOLVE_ROOT)
                val reopenedReply = requireWriterComment(session, WRITER_RESOLVE_REPLY)
                assertEquals("Writer reply must still be linked after reopen",
                    reopenedRoot.getLong("id"), reopenedReply.optLong("parentId", -1))
                assertTrue("Resolved root state must survive an ODT reopen", writerResolved(session, reopenedRoot.getLong("id")))
                assertTrue("Resolved reply state must survive an ODT reopen", writerResolved(session, reopenedReply.getLong("id")))
            } finally {
                NativeOfficeEngine.close(session).await()
                exported?.let { NativeOfficeEngine.discardExport(it).await() }
            }
        }
    }

    @Test
    fun impressCommentsUseUtf8NativeCommandsAndSurviveReopen() {
        val source = File(folder("impress"), "comments.fodp").apply { writeText(impressFixture(), Charsets.UTF_8) }
        var exported: File? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            var session = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
            try {
                assertEquals(Document.DOCTYPE_PRESENTATION, session.documentType)
                NativeOfficeEngine.withDocument(session) { it.setPart(0) }.await()
                addComment(session, IMPRESS_INITIAL)

                var comment = requireImpressComment(session, IMPRESS_INITIAL)
                val id = comment.getLong("id")
                assertTrue("Impress initial comment must preserve emoji", comment.optString("text").contains(IMPRESS_INITIAL))

                editComment(session, id, IMPRESS_EDITED)
                comment = impressCommentById(session, id)
                assertTrue("Impress edit must replace the comment text", comment.optString("text").contains(IMPRESS_EDITED))

                replyToImpress(session, id, IMPRESS_REPLY)
                comment = impressCommentById(session, id)
                assertTrue("Impress reply must modify the parent annotation", comment.optString("text").contains(IMPRESS_REPLY))

                deleteComment(session, ".uno:DeleteAnnotation", id)
                assertFalse("Impress annotation must be removed", impressComments(session).has("comment$id"))

                addComment(session, IMPRESS_PERSISTED)
                val saved = NativeOfficeEngine.export(session, "odp", retain = true).await()
                exported = saved
                NativeOfficeEngine.close(session).await()
                session = NativeOfficeEngine.open(activity, Uri.fromFile(saved), "impress-comments.odp").await()
                assertEquals(Document.DOCTYPE_PRESENTATION, session.documentType)
                requireImpressComment(session, IMPRESS_PERSISTED)
            } finally {
                NativeOfficeEngine.close(session).await()
                exported?.let { NativeOfficeEngine.discardExport(it).await() }
            }
        }
    }

    @Test
    fun writerCommentPanelEditsThroughRenderedForm() {
        val source = File(folder("writer-panel"), "comments.fodt").apply { writeText(writerFixture(), Charsets.UTF_8) }
        var prepared: File? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity { activity = it }
                val setup = NativeOfficeEngine.open(activity, Uri.fromFile(source), source.name).await()
                try {
                    assertEquals(Document.DOCTYPE_TEXT, setup.documentType)
                    NativeOfficeEngine.command(setup, ".uno:GoToEndOfDoc", "{}").await()
                    addComment(setup, WRITER_PANEL_INITIAL)
                    requireWriterComment(setup, WRITER_PANEL_INITIAL)
                    prepared = NativeOfficeEngine.export(setup, "odt", retain = true).await()
                } finally {
                    NativeOfficeEngine.close(setup).await()
                }

                val document = requireNotNull(prepared)
                lateinit var panel: OfficeWindowPanel
                scenario.onActivity {
                    activity.openOfficeDocument(Uri.fromFile(document), document.name)
                    panel = panels(activity).values.last()
                }

                awaitStage("comment document ready") {
                    js(panel.webView, "Boolean(window.OfficeUi && !document.querySelector('#show-comments').disabled)") == "true"
                }
                js(panel.webView, "document.querySelector('#tab-review').click()")
                js(panel.webView, "document.querySelector('#show-comments').click()")
                awaitStage("comment panel opened") {
                    js(panel.webView, "document.querySelector('#show-comments').getAttribute('aria-expanded')==='true'") == "true"
                }

                val initial = JSONObject.quote(WRITER_PANEL_INITIAL)
                awaitStage("native comment appears in the rendered list") {
                    js(panel.webView, """(()=>[...document.querySelectorAll('#comments-list .comment')]
                        .some(card=>card.querySelector('.comment-body')?.textContent?.includes($initial)))()""") == "true"
                }
                assertEquals("failure toast capture is installed", "true", js(panel.webView, """(()=>{
                    if(window.__commentFailureCapture) return true;
                    const toast=document.querySelector('#toast');
                    if(!toast) return false;
                    window.__commentFailureToasts=[];
                    const capture=()=>{
                        if(!toast.classList.contains('open') || toast.getAttribute('role')!=='alert') return;
                        const text=toast.textContent;
                        if(!window.__commentFailureToasts.includes(text)) window.__commentFailureToasts.push(text);
                    };
                    window.__commentFailureCapture=new MutationObserver(capture);
                    window.__commentFailureCapture.observe(toast,{attributes:true,childList:true,characterData:true,subtree:true});
                    return true;
                })()"""))
                val panelSession = sessionOf(panel)
                val nativeAcknowledgements = CopyOnWriteArrayList<String>()
                val panelSignal = panelSession.onSignal
                panelSession.onSignal = { number, payload ->
                    if (number == Document.CALLBACK_UNO_COMMAND_RESULT || number == Document.CALLBACK_COMMENT) {
                        nativeAcknowledgements.add("number=$number payload=$payload")
                    }
                    panelSignal?.invoke(number, payload)
                }
                val currentId = requireWriterComment(panelSession, WRITER_PANEL_INITIAL).getLong("id")
                assertEquals("rendered edit action opens its form", "true", js(panel.webView, """(()=>{
                    const card=[...document.querySelectorAll('#comments-list .comment')]
                        .find(card=>card.querySelector('.comment-body')?.textContent?.includes($initial));
                    const button=card && [...card.querySelectorAll('.comment-actions button')]
                        .find(button=>button.textContent==='编辑');
                    if(!button)return false;
                    button.click();
                    return true;
                })()"""))
                awaitStage("edit form contains the native comment text") {
                    js(panel.webView, """(()=>{
                        const card=[...document.querySelectorAll('#comments-list .comment')]
                            .find(card=>card.querySelector('.comment-body')?.textContent?.includes($initial));
                        const input=card?.querySelector('.comment-form textarea');
                        return Boolean(input && input.value.includes($initial) && !input.disabled);
                    })()""") == "true"
                }

                val edited = JSONObject.quote(WRITER_PANEL_EDITED)
                assertEquals("rendered edit form submits", "true", js(panel.webView, """(()=>{
                    const card=[...document.querySelectorAll('#comments-list .comment')]
                        .find(card=>card.querySelector('.comment-body')?.textContent?.includes($initial));
                    const input=card?.querySelector('.comment-form textarea');
                    if(!input)return false;
                    input.value=$edited;
                    input.dispatchEvent(new Event('input',{bubbles:true}));
                    input.form.requestSubmit();
                    return true;
                })()"""))
                awaitStage("rendered comment list receives the edited Unicode text") {
                    js(panel.webView, """(()=>[...document.querySelectorAll('#comments-list .comment')]
                        .some(card=>card.querySelector('.comment-body')?.textContent?.includes($edited)))()""") == "true"
                }
                awaitStage("Writer comment edit confirms through the native snapshot", diagnostics = {
                    "ACK=$nativeAcknowledgements DOM=" + js(panel.webView, """JSON.stringify({
                        busy:document.querySelector('#comments-list').getAttribute('aria-busy'),
                        forms:document.querySelectorAll('#comments-list .comment-form').length,
                        toast:document.querySelector('#toast')?.textContent,
                        buttons:[...document.querySelectorAll('#comments-list button')].map(b=>({text:b.textContent,disabled:b.disabled}))
                    })""")
                }) {
                    js(panel.webView, """(()=>{
                        const list=document.querySelector('#comments-list');
                        const card=list?.querySelector('.comment[data-id="$currentId"]');
                        if(!card || list.hasAttribute('aria-busy') || card.querySelector('.comment-form')) return false;
                        const actions=[...card.querySelectorAll('.comment-actions button')];
                        if(!actions.length || actions.some(button=>button.disabled || button.textContent==='正在提交…')) return false;
                        const toast=document.querySelector('#toast.open');
                        return !toast || (toast.getAttribute('role')!=='alert' && !/未确认|失败|无法|错误/.test(toast.textContent));
                    })()""") == "true"
                }
                awaitStage("comment edit marks the document dirty") {
                    js(panel.webView, "document.querySelector('#save-state').textContent.includes('未保存')") == "true"
                }

                val comment = writerCommentById(panelSession, currentId)
                assertEquals("native comment keeps its real id", currentId.toString(), comment.optString("id"))
                assertEquals("native comment HTML preserves multiline text and double spaces",
                    WRITER_PANEL_EDITED_HTML, comment.optString("html"))
                assertFalse("native comment drops its previous text",
                    comment.optString("html").contains(WRITER_PANEL_INITIAL))

                assertEquals("same-text edit action opens its form", "true", js(panel.webView, """(()=>{
                    const card=document.querySelector('#comments-list .comment[data-id="$currentId"]');
                    const button=card && [...card.querySelectorAll('.comment-actions button')]
                        .find(button=>button.textContent==='编辑');
                    if(!button)return false;
                    button.click();
                    return true;
                })()"""))
                awaitStage("same-text edit form contains the current text") {
                    js(panel.webView, """(()=>{
                        const card=document.querySelector('#comments-list .comment[data-id="$currentId"]');
                        const input=card?.querySelector('.comment-form textarea');
                        return Boolean(input && input.value===$edited && !input.disabled);
                    })()""") == "true"
                }
                assertEquals("same-text edit form submits", "true", js(panel.webView, """(()=>{
                    const card=document.querySelector('#comments-list .comment[data-id="$currentId"]');
                    const input=card?.querySelector('.comment-form textarea');
                    if(!input)return false;
                    input.value=$edited;
                    input.dispatchEvent(new Event('input',{bubbles:true}));
                    input.form.requestSubmit();
                    return true;
                })()"""))
                awaitStage("same-text edit completes without any failure toast", diagnostics = {
                    js(panel.webView, """JSON.stringify({
                        busy:document.querySelector('#comments-list').getAttribute('aria-busy'),
                        forms:document.querySelectorAll('#comments-list .comment-form').length,
                        toast:document.querySelector('#toast')?.textContent,
                        cards:[...document.querySelectorAll('#comments-list .comment')].map(card=>({
                            id:card.dataset.id,text:card.querySelector('.comment-body')?.textContent
                        }))
                    })""")
                }) {
                    js(panel.webView, """(()=>{
                        const list=document.querySelector('#comments-list');
                        const card=list?.querySelector('.comment[data-id="$currentId"]');
                        if(!card || list.hasAttribute('aria-busy') || card.querySelector('.comment-form')) return false;
                        if(card.querySelector('.comment-body')?.textContent!==$edited) return false;
                        const actions=[...card.querySelectorAll('.comment-actions button')];
                        if(!actions.length || actions.some(button=>button.disabled || button.textContent==='正在提交…')) return false;
                        const toast=document.querySelector('#toast.open');
                        return !toast || (toast.getAttribute('role')!=='alert' && !/未确认|失败|无法|错误/.test(toast.textContent));
                    })()""") == "true"
                }
                assertEquals("same-text edit leaves only the target comment card", "true",
                    js(panel.webView, """(()=>{
                        const cards=[...document.querySelectorAll('#comments-list .comment')];
                        return cards.length===1 && cards[0].dataset.id==="$currentId";
                    })()"""))
                assertEquals("same-text edit preserves the rendered text", JSONObject.quote(WRITER_PANEL_EDITED),
                    js(panel.webView, """document.querySelector('#comments-list .comment[data-id="$currentId"] .comment-body').textContent"""))
                val repeatedComment = writerCommentById(panelSession, currentId)
                assertEquals("same-text edit preserves the real native id",
                    currentId.toString(), repeatedComment.optString("id"))
                assertEquals("same-text edit preserves the native HTML exactly",
                    WRITER_PANEL_EDITED_HTML, repeatedComment.optString("html"))
                assertEquals("Writer edits surface no failure toast", "true",
                    js(panel.webView, "window.__commentFailureToasts.length===0"))
                NativeOfficeEngine.discardExport(document).await()
                prepared = null
            }
        } finally {
            prepared?.let { NativeOfficeEngine.discardExport(it).await() }
        }
    }

    private fun addComment(session: NativeOfficeEngine.Session, text: String) {
        NativeOfficeEngine.command(session, ".uno:InsertAnnotation", JSONObject()
            .put("Text", argument(text))
            .put("Author", argument("Native comments test"))
            .toString()).await()
    }

    private fun editComment(session: NativeOfficeEngine.Session, id: Long, text: String) {
        NativeOfficeEngine.command(session, ".uno:EditAnnotation", JSONObject()
            .put("Id", argument(id.toString()))
            .put("Text", argument(text))
            .toString()).await()
    }

    private fun replyToWriter(session: NativeOfficeEngine.Session, id: Long, text: String) {
        NativeOfficeEngine.command(session, ".uno:ReplyComment", JSONObject()
            .put("Id", argument(id.toString()))
            .put("Text", argument(text))
            .toString()).await()
    }

    private fun resolveWriterComment(session: NativeOfficeEngine.Session, command: String, id: Long) {
        NativeOfficeEngine.command(session, command, JSONObject()
            .put("Id", argument(id.toString()))
            .toString()).await()
    }

    private fun replyToImpress(session: NativeOfficeEngine.Session, id: Long, text: String) {
        NativeOfficeEngine.command(session, ".uno:ReplyToAnnotation", JSONObject()
            .put("Id", argument(id.toString()))
            .put("Text", argument(text))
            .toString()).await()
    }

    private fun deleteComment(session: NativeOfficeEngine.Session, command: String, id: Long) {
        NativeOfficeEngine.command(session, command, JSONObject()
            .put("Id", argument(id.toString()))
            .toString()).await()
    }

    private fun argument(value: String) = JSONObject().put("type", "string").put("value", value)

    private fun writerComments(session: NativeOfficeEngine.Session): JSONArray =
        JSONObject(NativeOfficeEngine.commandValues(session, ".uno:ViewAnnotations").await()).getJSONArray("comments")

    private fun writerText(comment: JSONObject): String =
        Html.fromHtml(comment.optString("html"), Html.FROM_HTML_MODE_LEGACY).toString()

    private fun writerCommentById(session: NativeOfficeEngine.Session, id: Long): JSONObject {
        val comments = writerComments(session)
        for (index in 0 until comments.length()) {
            val comment = comments.getJSONObject(index)
            if (comment.getLong("id") == id) return comment
        }
        throw AssertionError("Writer comment $id not found")
    }

    private fun requireWriterComment(session: NativeOfficeEngine.Session, text: String): JSONObject {
        val comments = writerComments(session)
        for (index in 0 until comments.length()) {
            val comment = comments.getJSONObject(index)
            if (writerText(comment).contains(text)) return comment
        }
        throw AssertionError("Writer comment containing '$text' not found")
    }

    private fun writerResolved(session: NativeOfficeEngine.Session, id: Long): Boolean =
        writerCommentById(session, id).optString("resolved", "false").toBoolean()

    private fun writerReplies(session: NativeOfficeEngine.Session, parentId: Long): List<JSONObject> {
        val comments = writerComments(session)
        return (0 until comments.length()).map { comments.getJSONObject(it) }
            .filter { it.optLong("parentId", -1) == parentId }
    }

    private fun impressComments(session: NativeOfficeEngine.Session): JSONObject =
        JSONObject(NativeOfficeEngine.commandValues(session, ".uno:ViewAnnotations").await())
            .getJSONObject("comments")

    private fun impressCommentById(session: NativeOfficeEngine.Session, id: Long): JSONObject {
        val comments = impressComments(session)
        val values = comments.keys()
        while (values.hasNext()) {
            val comment = comments.getJSONObject(values.next())
            if (comment.getLong("id") == id) return comment
        }
        throw AssertionError("Impress comment $id not found")
    }

    private fun requireImpressComment(session: NativeOfficeEngine.Session, text: String): JSONObject {
        val comments = impressComments(session)
        val values = comments.keys()
        while (values.hasNext()) {
            val comment = comments.getJSONObject(values.next())
            if (comment.optString("text").contains(text)) return comment
        }
        throw AssertionError("Impress comment containing '$text' not found")
    }

    private fun folder(name: String) = File(instrumentation.targetContext.filesDir, "office-comments-$name").apply { mkdirs() }
    private fun <T> CompletableFuture<T>.await(): T = get(90, TimeUnit.SECONDS)
    private fun js(view: WebView, code: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync { view.evaluateJavascript(code) { value -> result = value; latch.countDown() } }
        assertTrue("WebView JavaScript evaluation timed out", latch.await(5, TimeUnit.SECONDS))
        return result
    }
    private fun awaitStage(stage: String, diagnostics: () -> String = { "" }, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        fail("Timed out: $stage ${diagnostics()}")
    }
    @Suppress("UNCHECKED_CAST")
    private fun panels(activity: MainActivity): Map<Int, OfficeWindowPanel> =
        activity.javaClass.getDeclaredField("officePanels").apply { isAccessible = true }.get(activity) as Map<Int, OfficeWindowPanel>
    private fun sessionOf(panel: OfficeWindowPanel): NativeOfficeEngine.Session =
        panel.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(panel) as NativeOfficeEngine.Session

    private fun writerFixture() = """<?xml version="1.0" encoding="UTF-8"?>
<office:document
    xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    office:mimetype="application/vnd.oasis.opendocument.text"
    office:version="1.3">
  <office:body><office:text><text:p>Writer comments fixture</text:p></office:text></office:body>
</office:document>
"""

    private fun impressFixture() = """<?xml version="1.0" encoding="UTF-8"?>
<office:document
    xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
    xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
    xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
    xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
    office:mimetype="application/vnd.oasis.opendocument.presentation"
    office:version="1.3">
  <office:automatic-styles>
    <style:page-layout style:name="PM1">
      <style:page-layout-properties fo:page-width="28cm" fo:page-height="15.75cm" style:print-orientation="landscape"/>
    </style:page-layout>
  </office:automatic-styles>
  <office:master-styles><style:master-page style:name="Default" style:page-layout-name="PM1"/></office:master-styles>
  <office:body><office:presentation>
    <draw:page draw:name="Comment Slide" draw:master-page-name="Default">
      <draw:frame draw:name="Title" draw:layer="layout" svg:width="20cm" svg:height="3cm" svg:x="4cm" svg:y="3cm">
        <draw:text-box><text:p>Impress comments fixture</text:p></draw:text-box>
      </draw:frame>
    </draw:page>
  </office:presentation></office:body>
</office:document>
"""

    private companion object {
        const val WRITER_INITIAL = "Writer 初始 🐱"
        const val WRITER_EDITED = "Writer 编辑 🐈"
        const val WRITER_REPLY = "Writer 回复 🐾"
        const val WRITER_PERSISTED = "Writer 持久化 🐱"
        const val WRITER_PANEL_INITIAL = "Writer 面板初始 🐱"
        const val WRITER_PANEL_EDITED = "Writer 面板第一行 🐈\n第二行：正文  双空格 与 emoji 🐾"
        const val WRITER_PANEL_EDITED_HTML =
            "<div>Writer 面板第一行 🐈</div><div>第二行：正文  双空格 与 emoji 🐾</div>"
        const val WRITER_RESOLVE_ROOT = "Writer 解决态根批注 🐱"
        const val WRITER_RESOLVE_REPLY = "Writer 解决态回复 🐾"
        const val IMPRESS_INITIAL = "Impress 初始 🐱"
        const val IMPRESS_EDITED = "Impress 编辑 🐈"
        const val IMPRESS_REPLY = "Impress 回复 🐾"
        const val IMPRESS_PERSISTED = "Impress 持久化 🐱"
    }
}
