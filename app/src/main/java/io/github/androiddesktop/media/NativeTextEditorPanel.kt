package io.github.androiddesktop.media

import android.app.Activity
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.widget.Toolbar
import com.google.android.material.appbar.MaterialToolbar
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import io.github.androiddesktop.DesktopCoreNative
import io.github.androiddesktop.media.EditorSearchBar.Action
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.MaterialSurfaceControls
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
) : BuiltinMediaPanel(activity), BuiltinDisplayTarget {
    private var phone = false
    private val actionStrip = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false }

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
    private val topBar = MaterialToolbar(activity).apply {
        setTitleTextColor(Material3Tokens.OnSurface)
        setTitleTextAppearance(activity, com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        setBackgroundColor(Material3Tokens.Surface)
        setContentInsetsRelative(mediaDp(16), mediaDp(4))
        minimumHeight = 0
        this.title = documentTitle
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
        // 编辑器正文区：16dp 圆角 + 描边，与面板其他卡片同族。
        background = Material3Tokens.surface(
            Material3Tokens.SurfaceContainerLowest,
            mediaDp(MaterialSurfaceControls.CORNER_DP),
            androidx.core.graphics.ColorUtils.setAlphaComponent(Material3Tokens.Outline, 56),
            1,
        )
        setPadding(mediaDp(18), mediaDp(14), mediaDp(18), mediaDp(14))
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = false
        isEnabled = false
    }
    private val searchPanel = EditorSearchBar(activity, ::search)
    private val searchInput = searchPanel.query
    private val replaceInput = searchPanel.replacement
    private var searchGeneration = 0L
    private lateinit var content: LinearLayout
    private var compactLayout = false
    private var searchDialog: AlertDialog? = null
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
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        addView(content, LayoutParams(-1, -1))
        val toolbar = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        saveButton = materialIconAction(activity, activity.getString(R.string.media_text_save), R.drawable.ic_save_24) {
            save()
        }
        saveAsButton = materialIconAction(activity, activity.getString(R.string.media_text_save_as), R.drawable.ic_save_as_24) {
            requestSaveAs()
        }
        encodingButton = materialIconAction(activity, activity.getString(R.string.media_text_encoding), io.github.androiddesktop.R.drawable.ic_tune_24) {
            showEncodingMenu()
        }
        findButton = materialIconAction(activity, activity.getString(R.string.media_text_find), io.github.androiddesktop.R.drawable.ic_search_24) {
            showSearch(replace = false)
        }
        replaceButton = materialIconAction(activity, activity.getString(R.string.media_text_replace), io.github.androiddesktop.R.drawable.ic_edit_24) {
            showSearch(replace = true)
        }
        for (button in listOf(findButton, replaceButton, encodingButton, saveAsButton, saveButton)) {
            toolbar.addView(button, LinearLayout.LayoutParams(mediaDp(48), mediaDp(48)))
        }
        actionStrip.addView(toolbar, LayoutParams(LayoutParams.WRAP_CONTENT, mediaDp(48)))
        content.addView(topBar, LinearLayout.LayoutParams(-1, mediaDp(64)))
        content.addView(searchPanel, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        content.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            leftMargin = mediaDp(10); rightMargin = mediaDp(10); topMargin = mediaDp(4); bottomMargin = mediaDp(4)
        })
        content.addView(status, LinearLayout.LayoutParams(-1, mediaDp(36)))
        status.setOnClickListener {
            if (compactLayout && status.text.isNotBlank()) {
                MaterialAlertDialogBuilder(activity).setMessage(status.text)
                    .setPositiveButton(R.string.media_close, null).show()
            }
        }
        status.isClickable = false
        applyBuiltinMode(GlobalUiScale.mode(activity))

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!suppressChanges && !loading && !disposed) {
                    val wasDirty = hasUnsavedChanges
                    revision++
                    searchPanel.refresh()
                    updateStatus()
                    if (wasDirty != hasUnsavedChanges) onDirtyChanged?.invoke(hasUnsavedChanges)
                }
            }
        })
        status.text = activity.getString(R.string.media_text_loading)
        setControlsEnabled(false)
        loadText()
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val mobile = mode == DesktopDisplayMode.Android
        if (phone == mobile && actionStrip.parent != null) return
        phone = mobile
        (actionStrip.parent as? ViewGroup)?.removeView(actionStrip)
        actionStrip.isFillViewport = phone
        (actionStrip.getChildAt(0) as LinearLayout).gravity =
            if (phone) Gravity.CENTER else Gravity.CENTER_VERTICAL
        if (phone) {
            actionStrip.setBackgroundColor(Material3Tokens.SurfaceContainer)
            content.addView(actionStrip, LinearLayout.LayoutParams(-1, mediaDp(52)))
        } else {
            actionStrip.background = null
            topBar.addView(actionStrip, Toolbar.LayoutParams(-2, mediaDp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        }
        syncTitle()
        requestLayout()
    }

    override fun handleMobileBack(): Boolean {
        if (searchPanel.visibility != View.VISIBLE && searchDialog == null) return false
        search(Action.Close)
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        syncTitle(MeasureSpec.getSize(widthMeasureSpec))
        val available = MeasureSpec.getSize(heightMeasureSpec)
        updateCompactLayout(available < mediaDp(300))
        // With the phone action bar, keep a complete editable line above the keyboard.
        status.visibility = if (phone && available < mediaDp(168) + editor.lineHeight) GONE else VISIBLE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun updateCompactLayout(compact: Boolean) {
        if (compact == compactLayout) return
        compactLayout = compact
        topBar.layoutParams.height = mediaDp(if (compact) 48 else 64)
        (status.layoutParams as LinearLayout.LayoutParams).height = mediaDp(if (compact) 28 else 36)
        status.setPadding(mediaDp(12), mediaDp(if (compact) 0 else 6), mediaDp(12), mediaDp(if (compact) 0 else 6))
        status.setSingleLine(compact)
        status.maxLines = if (compact) 1 else 2
        status.ellipsize = if (compact) android.text.TextUtils.TruncateAt.END else null
        status.isClickable = compact
        editor.setPadding(mediaDp(18), mediaDp(if (compact) 4 else 14), mediaDp(18), mediaDp(if (compact) 4 else 14))
        if (compact && searchDialog == null) searchPanel.visibility = View.GONE
    }

    private fun showSearch(replace: Boolean) {
        searchPanel.showReplace(replace)
        if (!compactLayout) {
            MaterialSurfaceControls.crossFade(this) {
                searchPanel.visibility = if (!replace && searchPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            if (searchPanel.visibility == View.VISIBLE) {
                searchPanel.refresh()
                (if (replace && !searchInput.text.isNullOrEmpty()) replaceInput else searchInput).requestFocus()
            }
            return
        }
        if (searchDialog != null) return
        content.removeView(searchPanel)
        searchPanel.visibility = View.VISIBLE
        val scroll = ScrollView(activity).apply { addView(searchPanel) }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.media_text_find)
            .setView(scroll)
            .setPositiveButton(R.string.media_close, null)
            .create()
        searchDialog = dialog
        dialog.setOnDismissListener {
            (searchPanel.parent as? ViewGroup)?.removeView(searchPanel)
            searchPanel.visibility = View.GONE
            if (!disposed) content.addView(searchPanel, content.indexOfChild(editor),
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            searchDialog = null
        }
        dialog.show()
        searchPanel.refresh()
        (if (replace && !searchInput.text.isNullOrEmpty()) replaceInput else searchInput).requestFocus()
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
        val encodingLabel = activity.getString(R.string.media_text_encoding) + " · " + currentEncoding.label
        encodingButton.contentDescription = encodingLabel
        if (android.os.Build.VERSION.SDK_INT >= 26) encodingButton.tooltipText = encodingLabel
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
                    syncTitle()
                    setControlsEnabled(true)
                    searchPanel.refresh()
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
        val decoded = runCatching { decodeStrict(bytes, offset, encoding) }
        if (decoded.isSuccess) return LoadedText(decoded.getOrThrow(), encoding)
        // 需求 09：无 BOM 且未手动指定编码时，UTF-8 严格解码失败（中文 TXT 常见的 GBK/GB18030）
        // 不应直接报错；按中文/东亚常见编码顺序回退，仍然全部失败才把首个错误抛给调用方。
        if (preferred != null || bom != null) throw requireNotNull(decoded.exceptionOrNull())
        for (candidate in FALLBACK_ENCODINGS) {
            val attempt = runCatching { decodeStrict(bytes, 0, candidate) }
            if (attempt.isSuccess) return LoadedText(attempt.getOrThrow(), candidate)
        }
        throw requireNotNull(decoded.exceptionOrNull())
    }

    private fun decodeStrict(bytes: ByteArray, offset: Int, encoding: TextEncoding): String {
        val decoder = Charset.forName(encoding.charsetName).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
    }

    private fun showEncodingMenu() {
        io.github.androiddesktop.KotlinDesignActionMenu.show(encodingButton,
            TextEncoding.values().mapIndexed { index, chosen ->
                io.github.androiddesktop.KotlinDesignActionMenu.Item(index, chosen.label) {
                    if (chosen != currentEncoding) {
                        if (hasLoadedDocument && hasUnsavedChanges) {
                            currentEncoding = chosen
                            revision++
                            updateStatus()
                        } else loadText(chosen)
                    }
                }
            })
    }

    private fun search(action: Action) {
        if (action == Action.Close) {
            searchGeneration++
            searchDialog?.dismiss()
            searchPanel.visibility = View.GONE
            editor.requestFocus()
            return
        }
        val replace = action == Action.Replace || action == Action.ReplaceAll
        if (disposed || loading || (saving && replace)) return
        val query = searchInput.text.toString()
        if (query.isEmpty()) return
        val generation = if (action == Action.Count) searchGeneration else ++searchGeneration
        val version = revision
        val document = loadGeneration
        val ignoreCase = searchPanel.ignoreCase
        val mode = searchPanel.mode.ordinal
        val start = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        val end = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        val snapshot = editor.text.toString()
        val replacement = replaceInput.text.toString()

        fun find(direction: Int) =
            DesktopCoreNative.editorSearch(snapshot, query, ignoreCase, mode, start, end, direction)

        fun evaluate(): Pair<IntArray, String?> {
            val match = find(when (action) {
                Action.Next -> 1
                Action.Previous -> -1
                else -> 0
            })
            if (!replace || match[0] == 0) return match to null
            if (action == Action.Replace && match[1] == 0) return find(1) to null
            return match to DesktopCoreNative.editorReplacement(
                snapshot, query, ignoreCase, mode, start, end, replacement, action == Action.ReplaceAll,
            )
        }

        fun display(result: Pair<IntArray, String?>?) {
            if (disposed || loading || version != revision || document != loadGeneration ||
                generation != searchGeneration || searchInput.text.toString() != query ||
                searchPanel.mode.ordinal != mode || searchPanel.ignoreCase != ignoreCase) return
            if (result == null) {
                searchPanel.showCount(0, 0, invalid = true)
                return
            }
            val (match, output) = result
            searchPanel.showCount(match[1], match[0])
            if (action == Action.Count) return
            if (match[0] == 0) {
                updateStatus(activity.getString(R.string.media_text_not_found))
                return
            }
            searchDialog?.dismiss()
            if (output == null) {
                editor.requestFocus()
                editor.setSelection(match[2], match[3])
                updateStatus()
            } else if (action == Action.ReplaceAll) {
                editor.setText(output)
                editor.setSelection(start.coerceAtMost(output.length))
                updateStatus(activity.getString(R.string.media_text_replaced_count, match[0]))
            } else {
                editor.text!!.replace(start, end, output)
                editor.setSelection(start + output.length)
                search(Action.Next)
            }
        }

        fun execute() = try {
            evaluate()
        } catch (_: IllegalArgumentException) {
            null
        }
        if (snapshot.length < 32768 && mode != EditorSearchBar.Mode.Regex.ordinal && action != Action.ReplaceAll) {
            display(execute())
        } else {
            backgroundWorker.execute {
                val result = execute()
                post { display(result) }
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
                            syncTitle()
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

    private fun syncTitle(availableWidth: Int = width) {
        val showTitle = phone || availableWidth >= mediaDp(384)
        val title = documentTitle.takeIf { showTitle }
        if (topBar.title != title) topBar.title = title
        topBar.contentDescription = documentTitle.takeUnless { showTitle }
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
        searchDialog?.dismiss()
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

        /** 无 BOM 文本解码失败时的回退顺序：GB18030 覆盖 GBK/GB2312，其后是繁体与日文。 */
        private val FALLBACK_ENCODINGS = listOf(
            TextEncoding.Gb18030, TextEncoding.Big5, TextEncoding.ShiftJis, TextEncoding.Windows1252,
        )
    }
}
