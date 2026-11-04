package io.github.androiddesktop.media

import android.app.Activity
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.Charset
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Single-file editable text document. Source bytes are decoded strictly and saved from an
 * immutable snapshot on a background worker. The managed-window host owns Save As destination UI.
 */
class NativeTextEditorPanel(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    uri: Uri,
    title: String,
    private val onSaveAs: ((NativeTextEditorPanel, String) -> Unit)? = null,
) : BuiltinMediaPanel(activity) {
    private val backgroundWorker = Executors.newSingleThreadExecutor { action ->
        Thread(action, "androiddesktop-text-io").apply { isDaemon = true }
    }
    private var documentUri: Uri = uri
    private var documentTitle: String = title
    private var saveAsRequired = false
    private var pendingSaveAsAfter: (() -> Unit)? = null
    private var currentEncoding = TextEncoding.Utf8
    private var desiredEncoding: TextEncoding? = null
    private var disposed = false
    private var foreground = true
    private var loading = true
    private var hasLoadedDocument = false
    private var saving = false
    private var suppressChanges = false
    private var loadGeneration = 0
    private var revision = 0L
    private var savedRevision = 0L
    private val heading = TextView(activity).apply {
        text = title
        textSize = 17f
        setTextColor(Material3Tokens.OnSurface)
        setSingleLine(true)
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        setPadding(mediaDp(16), mediaDp(10), mediaDp(16), mediaDp(6))
    }
    private val status = statusLabel(activity)
    private val editor = TextInputEditText(activity).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        gravity = Gravity.TOP or Gravity.START
        textSize = 14f
        typeface = android.graphics.Typeface.MONOSPACE
        setTextColor(Material3Tokens.OnSurface)
        setHintTextColor(Material3Tokens.OnSurfaceVariant)
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        setPadding(mediaDp(18), mediaDp(14), mediaDp(18), mediaDp(14))
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = false
        isEnabled = false
    }
    private val searchInput = TextInputEditText(activity).apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
    }
    private val replaceInput = TextInputEditText(activity).apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
    }
    private val searchPanel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    private lateinit var saveButton: MaterialButton
    private lateinit var saveAsButton: MaterialButton
    private lateinit var encodingButton: MaterialButton
    private lateinit var findButton: MaterialButton
    private lateinit var replaceButton: MaterialButton
    var onDirtyChanged: ((Boolean) -> Unit)? = null
    var onSourceChanged: ((String) -> Unit)? = null

    override val hasUnsavedChanges: Boolean
        get() = revision != savedRevision

    init {
        setBackgroundColor(Material3Tokens.Surface)
        val layout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        addView(layout, LayoutParams(-1, -1))
        layout.addView(heading, LinearLayout.LayoutParams(-1, mediaDp(46)))

        val toolbar = toolStrip(activity)
        saveButton = materialAction(activity, activity.getString(R.string.media_text_save), android.R.drawable.ic_menu_save) {
            save()
        }
        toolbar.addView(saveButton)
        saveAsButton = materialAction(activity, activity.getString(R.string.media_text_save_as), android.R.drawable.ic_menu_save) {
            requestSaveAs()
        }
        toolbar.addView(saveAsButton)
        encodingButton = materialAction(activity, activity.getString(R.string.media_text_encoding), android.R.drawable.ic_menu_manage) {
            showEncodingMenu()
        }
        toolbar.addView(encodingButton)
        findButton = materialAction(activity, activity.getString(R.string.media_text_find), android.R.drawable.ic_menu_search) {
            searchPanel.visibility = if (searchPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (searchPanel.visibility == View.VISIBLE) searchInput.requestFocus()
        }
        toolbar.addView(findButton)
        replaceButton = materialAction(activity, activity.getString(R.string.media_text_replace), android.R.drawable.ic_menu_edit) {
            searchPanel.visibility = View.VISIBLE
            replaceInput.requestFocus()
        }
        toolbar.addView(replaceButton)
        val scroller = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar, LayoutParams(LayoutParams.WRAP_CONTENT, mediaDp(56)))
        }
        layout.addView(scroller, LinearLayout.LayoutParams(-1, mediaDp(56)))
        layout.addView(searchPanel, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        createSearchControls()
        layout.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
        layout.addView(status, LinearLayout.LayoutParams(-1, mediaDp(36)))

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!suppressChanges && !loading && !disposed) {
                    val wasDirty = hasUnsavedChanges
                    revision++
                    updateStatus()
                    if (wasDirty != hasUnsavedChanges) onDirtyChanged?.invoke(hasUnsavedChanges)
                }
            }
        })
        status.text = activity.getString(R.string.media_text_loading)
        setControlsEnabled(false)
        loadText()
    }

    private fun createSearchControls() {
        val firstRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(mediaDp(8), 0, mediaDp(8), 0)
        }
        firstRow.addView(TextInputLayout(activity).apply {
            hint = activity.getString(R.string.media_text_search_hint)
            addView(searchInput)
        }, LinearLayout.LayoutParams(0, mediaDp(62), 1f))
        firstRow.addView(materialAction(activity, activity.getString(R.string.media_text_find_next)) {
            findNext()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, mediaDp(52)))
        searchPanel.addView(firstRow)

        val secondRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(mediaDp(8), 0, mediaDp(8), 0)
        }
        secondRow.addView(TextInputLayout(activity).apply {
            hint = activity.getString(R.string.media_text_replace_hint)
            addView(replaceInput)
        }, LinearLayout.LayoutParams(0, mediaDp(62), 1f))
        secondRow.addView(materialAction(activity, activity.getString(R.string.media_text_replace_one)) {
            replaceCurrent()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, mediaDp(52)))
        secondRow.addView(materialAction(activity, activity.getString(R.string.media_text_replace_all)) {
            replaceAll()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, mediaDp(52)))
        searchPanel.addView(secondRow)
    }

    private fun setControlsEnabled(enabled: Boolean) {
        editor.isEnabled = enabled
        saveButton.isEnabled = enabled && !saving
        saveAsButton.isEnabled = enabled && !saving && onSaveAs != null
        encodingButton.isEnabled = !saving
        findButton.isEnabled = enabled
        replaceButton.isEnabled = enabled
    }

    private fun updateStatus(message: String? = null) {
        status.text = message ?: if (saving) activity.getString(R.string.media_text_busy)
        else if (saveAsRequired) "此文件是临时副本，保存时请选择新位置"
        else if (hasUnsavedChanges) activity.getString(R.string.media_text_edited) +
            " · " + editor.text?.length + " 字符 · " + currentEncoding.label
        else activity.getString(R.string.media_text_ready) +
            " · " + editor.text?.length + " 字符 · " + currentEncoding.label
        encodingButton.text = activity.getString(R.string.media_text_encoding) + " · " + currentEncoding.label
    }

    private fun loadText(preferred: TextEncoding? = desiredEncoding) {
        if (disposed) return
        val epoch = ++loadGeneration
        val previousLoading = loading
        loading = true
        if (!previousLoading) setControlsEnabled(false)
        status.text = activity.getString(R.string.media_text_loading)
        val uri = documentUri
        backgroundWorker.execute {
            val result = runCatching { readDocument(uri, preferred) }
            post {
                if (disposed || epoch != loadGeneration) return@post
                loading = false
                result.onSuccess { loaded ->
                    val wasDirty = hasUnsavedChanges
                    suppressChanges = true
                    editor.setText(loaded.text)
                    editor.setSelection(0)
                    suppressChanges = false
                    revision = 0L
                    savedRevision = 0L
                    hasLoadedDocument = true
                    currentEncoding = loaded.encoding
                    desiredEncoding = preferred
                    heading.text = documentTitle
                    setControlsEnabled(true)
                    updateStatus()
                    if (wasDirty) onDirtyChanged?.invoke(false)
                }.onFailure { cause ->
                    setControlsEnabled(hasLoadedDocument)
                    status.text = when (cause) {
                        is CharacterCodingException -> activity.getString(R.string.media_text_encoding_error)
                        else -> activity.getString(R.string.media_text_error) + ": " +
                            (cause.localizedMessage ?: cause.javaClass.simpleName)
                    }
                }
            }
        }
    }

    private data class LoadedText(val text: String, val encoding: TextEncoding)

    private fun readDocument(uri: Uri, preferred: TextEncoding?): LoadedText {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        activity.contentResolver.openInputStream(uri).use { source ->
            val input = source ?: throw FileNotFoundException(uri.toString())
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                if (buffer.size() + count > MAX_TEXT_BYTES) {
                    throw IOException(activity.getString(R.string.media_text_too_large))
                }
                buffer.write(chunk, 0, count)
            }
        }
        val bytes = buffer.toByteArray()
        val bom = TextEncoding.values().filter { it.bom.isNotEmpty() }
            .sortedByDescending { it.bom.size }
            .firstOrNull { candidate -> bytes.size >= candidate.bom.size &&
                candidate.bom.indices.all { index -> bytes[index] == candidate.bom[index] }
            }
        val encoding = preferred ?: bom ?: TextEncoding.Utf8
        val offset = if (bom?.charsetName == encoding.charsetName) bom.bom.size else 0
        val decoder = Charset.forName(encoding.charsetName).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        return LoadedText(text, encoding)
    }

    private fun showEncodingMenu() {
        val popup = PopupMenu(activity, encodingButton)
        TextEncoding.values().forEachIndexed { index, encoding ->
            popup.menu.add(0, index, index, encoding.label)
        }
        popup.setOnMenuItemClickListener { item ->
            val chosen = TextEncoding.values()[item.itemId]
            if (chosen != currentEncoding) {
                if (hasLoadedDocument && hasUnsavedChanges) {
                    // Keep unsaved edits and change the encoder used by the next save.
                    currentEncoding = chosen
                    revision++
                    updateStatus()
                } else {
                    // A clean document can be reinterpreted from its original bytes.
                    loadText(chosen)
                }
            }
            true
        }
        popup.show()
    }

    private fun findNext() {
        if (loading) return
        val needle = searchInput.text?.toString().orEmpty()
        if (needle.isEmpty()) return
        val text = editor.text?.toString().orEmpty()
        val from = editor.selectionEnd.coerceIn(0, text.length)
        val found = text.indexOf(needle, from).takeIf { it >= 0 } ?: text.indexOf(needle)
        if (found < 0) {
            updateStatus(activity.getString(R.string.media_text_not_found))
            return
        }
        editor.requestFocus()
        editor.setSelection(found, found + needle.length)
        updateStatus()
    }

    private fun replaceCurrent() {
        if (loading || saving) return
        val needle = searchInput.text?.toString().orEmpty()
        if (needle.isEmpty()) return
        val content = editor.text ?: return
        val start = editor.selectionStart
        val end = editor.selectionEnd
        if (start >= 0 && end >= start && end - start == needle.length &&
            content.subSequence(start, end).toString() == needle
        ) {
            val replacement = replaceInput.text?.toString().orEmpty()
            content.replace(start, end, replacement)
            editor.setSelection((start + replacement.length).coerceAtMost(content.length))
            findNext()
        } else {
            findNext()
        }
    }

    private fun replaceAll() {
        if (loading || saving) return
        val needle = searchInput.text?.toString().orEmpty()
        if (needle.isEmpty()) return
        val replacement = replaceInput.text?.toString().orEmpty()
        val snapshot = editor.text?.toString().orEmpty()
        val originalRevision = revision
        status.text = activity.getString(R.string.media_text_replace_all) + "…"
        backgroundWorker.execute {
            val transformed = StringBuilder(snapshot.length)
            var cursor = 0
            var occurrences = 0
            while (true) {
                val next = snapshot.indexOf(needle, cursor)
                if (next < 0) break
                transformed.append(snapshot, cursor, next).append(replacement)
                cursor = next + needle.length
                occurrences++
            }
            transformed.append(snapshot, cursor, snapshot.length)
            val result = transformed.toString()
            post {
                if (disposed || loading || revision != originalRevision) return@post
                if (occurrences > 0) {
                    val oldSelection = editor.selectionStart
                    editor.setText(result)
                    editor.setSelection(oldSelection.coerceIn(0, result.length))
                }
                updateStatus(
                    if (occurrences > 0) activity.getString(R.string.media_text_replaced_count, occurrences)
                    else activity.getString(R.string.media_text_not_found)
                )
            }
        }
    }

    fun save(after: () -> Unit = {}) {
        if (saving || loading || !hasLoadedDocument) {
            updateStatus(activity.getString(R.string.media_text_busy))
            return
        }
        if (saveAsRequired) requestSaveAs(after) else saveTo(documentUri, switchDocument = false, after = after)
    }

    fun requireSaveAs() {
        saveAsRequired = true
        updateStatus("此文件是临时副本，保存时请选择新位置")
    }

    fun cancelSaveAs() { pendingSaveAsAfter = null }

    private fun requestSaveAs(after: () -> Unit = {}) {
        if (saving || loading) return
        if (onSaveAs == null) {
            updateStatus(activity.getString(R.string.media_text_save_as_unavailable))
            return
        }
        val suggestedName = documentTitle.ifBlank { "untitled.txt" }
        pendingSaveAsAfter = after
        onSaveAs.invoke(this, suggestedName)
    }

    /** Called when the host's app-owned Save As picker has selected its destination. */
    fun completeSaveAs(target: Uri, newTitle: String? = null, after: () -> Unit = {}) {
        if (saving || loading || !hasLoadedDocument) return
        val pending = pendingSaveAsAfter
        pendingSaveAsAfter = null
        saveTo(target, switchDocument = true, after = { after(); pending?.invoke() }, destinationTitle = newTitle)
    }

    private fun saveTo(
        destination: Uri,
        switchDocument: Boolean,
        after: () -> Unit,
        destinationTitle: String? = null,
    ) {
        val snapshot = editor.text?.toString().orEmpty()
        val snapshotRevision = revision
        val encoding = currentEncoding
        saving = true
        setControlsEnabled(true)
        updateStatus()
        backgroundWorker.execute {
            val result = runCatching { writeDocument(destination, snapshot, encoding) }
            post {
                if (disposed) return@post
                saving = false
                result.onSuccess {
                    val wasDirty = hasUnsavedChanges
                    if (switchDocument) {
                        documentUri = destination
                        saveAsRequired = false
                        val shownTitle = destinationTitle
                            ?: destination.lastPathSegment?.substringAfterLast('/')
                        shownTitle?.takeIf { it.isNotBlank() }?.let {
                            documentTitle = it
                            heading.text = it
                            onSourceChanged?.invoke(it)
                        }
                    }
                    savedRevision = snapshotRevision
                    setControlsEnabled(true)
                    if (wasDirty != hasUnsavedChanges) onDirtyChanged?.invoke(hasUnsavedChanges)
                    updateStatus(
                        if (hasUnsavedChanges) activity.getString(R.string.media_text_edited)
                        else activity.getString(R.string.media_text_saved)
                    )
                    if (!hasUnsavedChanges) after()
                }.onFailure { cause ->
                    setControlsEnabled(true)
                    status.text = when (cause) {
                        is CharacterCodingException -> activity.getString(R.string.media_text_unmappable)
                        else -> activity.getString(R.string.media_text_error) + ": " +
                            (cause.localizedMessage ?: cause.javaClass.simpleName)
                    }
                }
            }
        }
    }

    private fun writeDocument(destination: Uri, text: String, encoding: TextEncoding) {
        val encoder = Charset.forName(encoding.charsetName).newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val encoded = encoder.encode(CharBuffer.wrap(text))
        val targetFile = if (destination.scheme == "file") {
            File(destination.path ?: throw IOException("无效的目标文件路径"))
        } else null
        val tempDir = targetFile?.parentFile ?: activity.cacheDir
        val staging = File.createTempFile(".androiddesktop-text-", ".tmp", tempDir)
        try {
            FileOutputStream(staging).use { output ->
                output.write(encoding.bom)
                val block = ByteArray(16 * 1024)
                while (encoded.hasRemaining()) {
                    val count = min(encoded.remaining(), block.size)
                    encoded.get(block, 0, count)
                    output.write(block, 0, count)
                }
                output.fd.sync()
            }
            if (targetFile != null) {
                if (!staging.renameTo(targetFile)) {
                    throw IOException("无法替换原文件")
                }
            } else {
                activity.contentResolver.openOutputStream(destination, "wt").use { output ->
                    val sink = output ?: throw FileNotFoundException(destination.toString())
                    staging.inputStream().use { input -> input.copyTo(sink, 16 * 1024) }
                    sink.flush()
                }
            }
        } finally {
            staging.delete()
        }
    }

    override fun confirmClose(close: () -> Unit) {
        if (saving) {
            dialogs.showDesktopMaterialDialog(
                DesktopMaterialDialogSpec(
                    title = activity.getString(R.string.media_text_busy),
                    message = activity.getString(R.string.media_text_busy),
                    positiveAction = DesktopMaterialDialogAction("close", activity.getString(R.string.media_close)),
                ),
            )
            return
        }
        if (!hasUnsavedChanges) {
            close()
            return
        }
        dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = activity.getString(R.string.media_text_close_title),
                message = documentTitle,
                negativeAction = DesktopMaterialDialogAction("cancel", activity.getString(R.string.media_text_close_cancel)),
                neutralAction = DesktopMaterialDialogAction("discard", activity.getString(R.string.media_text_close_discard)) {
                    close()
                },
                positiveAction = DesktopMaterialDialogAction("save", activity.getString(R.string.media_text_close_save)) {
                    save(close)
                },
            ),
        )
    }

    override fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        if (!value) editor.clearFocus()
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        loadGeneration++
        if (saving) backgroundWorker.shutdown() else backgroundWorker.shutdownNow()
        onDirtyChanged = null
        onSourceChanged = null
        removeAllViews()
    }

    private enum class TextEncoding(
        val label: String,
        val charsetName: String,
        val bom: ByteArray = byteArrayOf(),
    ) {
        Utf8("UTF-8", "UTF-8"),
        Utf8Bom("UTF-8 BOM", "UTF-8", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())),
        Utf16Le("UTF-16 LE", "UTF-16LE"),
        Utf16LeBom("UTF-16 LE BOM", "UTF-16LE", byteArrayOf(0xFF.toByte(), 0xFE.toByte())),
        Utf16Be("UTF-16 BE", "UTF-16BE"),
        Utf16BeBom("UTF-16 BE BOM", "UTF-16BE", byteArrayOf(0xFE.toByte(), 0xFF.toByte())),
        Gb18030("GB18030", "GB18030"),
        Gbk("GBK", "GBK"),
        Big5("Big5", "Big5"),
        ShiftJis("Shift_JIS", "Shift_JIS"),
        Windows1252("Windows-1252", "windows-1252"),
        Latin1("ISO-8859-1", "ISO-8859-1"),
    }

    companion object {
        private const val MAX_TEXT_BYTES = 8 * 1024 * 1024
    }
}
