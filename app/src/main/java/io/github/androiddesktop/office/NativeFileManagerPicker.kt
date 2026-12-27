package io.github.androiddesktop.office

import android.app.Activity
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHandle
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.R
import io.github.androiddesktop.files.AndroidFileManagerController
import io.github.androiddesktop.files.FileManagerSelectionMode
import io.github.androiddesktop.files.TabbedFileManagerPanel
import java.io.File

/** A file-selection window backed by the same panel as the Files application. */
internal class NativeFileManagerPicker(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val controller: AndroidFileManagerController,
    private val title: String,
    extensions: Set<String>,
    private val multiple: Boolean,
    private val allowEmpty: Boolean,
    private val cancelled: () -> Unit,
    private val saveName: String? = null,
    private val requiredExtension: String? = null,
    private val selected: (List<OfficeSource>) -> Unit,
) : LinearLayout(activity), BuiltinDisplayTarget {
    private var mobile = GlobalUiScale.mode(context) == DesktopDisplayMode.Android
    private var selectedEntries = emptyList<AndroidFileManagerController.FileEntry>()
    private var generation = 0
    private var preparing = false
    private var closed = false
    private var delivered = false
    private var disposed = false
    private lateinit var handle: DesktopMaterialDialogHandle
    private lateinit var footer: LinearLayout
    private lateinit var cancelButton: MaterialButton
    private lateinit var actions: LinearLayout
    private lateinit var cancelMetrics: IntArray
    private var shortLayout = false
    private var ultraCompactLayout = false
    private var imeVisible = false

    private val selectionLabel = TextView(activity).apply {
        setText(R.string.app_file_picker_none)
        textSize = 14f
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(32)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        setTextColor(Material3Tokens.OnSurfaceVariant)
    }
    private val confirmButton = MaterialButton(activity).apply {
        setText(if (saveName != null) R.string.app_file_picker_save else if (multiple && allowEmpty) R.string.app_file_picker_clear else R.string.app_file_picker_select)
        isAllCaps = false
        minHeight = dp(48)
        cornerRadius = dp(24)
        isEnabled = saveName != null || multiple && allowEmpty
        setOnClickListener { confirm() }
    }
    private val nameField = saveName?.let {
        MaterialSurfaceControls.inputField(activity, activity.getString(R.string.app_file_picker_name), "androiddesktop-files-save-name").apply {
            (editText as TextInputEditText).setText(it)
        }
    }
    private val confirmMetrics = buttonMetrics(confirmButton)
    private val nameMetrics = nameField?.editText?.let {
        intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom, it.minHeight, it.minimumHeight)
    }
    private val manager = TabbedFileManagerPanel(
        activity = activity,
        controller = controller,
        dialogHost = dialogs,
        onDetachTab = {},
        onCloseWindow = { if (::handle.isInitialized) handle.dismiss() },
        onMessage = {},
        onOpenFile = { _, _, _ -> },
        selectionMode = FileManagerSelectionMode(extensions, multiple, ::selectionChanged),
    )
    private val lifecycle = (activity as? LifecycleOwner)?.lifecycle
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> if (!closed) manager.onHostResume()
            Lifecycle.Event.ON_DESTROY -> onDismissed()
            else -> Unit
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = title
        addView(manager, LayoutParams(-1, 0, 1f))
        footer = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.files_ui_pick_dialog_background)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(nameField ?: selectionLabel, LayoutParams(0, -2, 1f))
            cancelButton = io.github.androiddesktop.BuiltinMaterialActions.text(activity).apply {
                setText(R.string.app_file_picker_cancel)
                isAllCaps = false
                minHeight = dp(48)
                setOnClickListener { handle.dismiss() }
            }
            cancelMetrics = buttonMetrics(cancelButton)
            actions = LinearLayout(activity).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(cancelButton, LayoutParams(-2, -2).apply { marginStart = dp(8) })
                addView(confirmButton, LayoutParams(-2, -2).apply { marginStart = dp(8) })
            }
            addView(actions, LayoutParams(-2, -2))
        }
        addView(footer, LayoutParams(-1, -2))
        manager.onLocationChanged = {
            generation++
            preparing = false
            updateConfirmButton()
        }
        if (saveName != null) {
            nameField?.editText?.apply {
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                setOnEditorActionListener { input, action, event ->
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                        (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                            .hideSoftInputFromWindow(input.windowToken, 0)
                        input.clearFocus()
                        true
                    } else false
                }
            }
            nameField?.editText?.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (preparing) {
                        generation++
                        preparing = false
                        updateConfirmButton()
                    }
                    nameField?.error = null
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        installKeyboardInsets()
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        mobile = mode == DesktopDisplayMode.Android
        manager.applyBuiltinMode(mode)
        requestLayout()
    }

    override fun handleMobileBack(): Boolean = mobile && manager.handleMobileBack()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val available = height - paddingBottom
        val limited = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        val stacked = (width < dp((392 * scale).toInt()) || mobile && width < dp(600)) &&
            (!limited || available >= dp(320))
        val desiredOrientation = if (stacked) VERTICAL else HORIZONTAL
        if (footer.orientation != desiredOrientation) {
            footer.orientation = desiredOrientation
            val leading = nameField ?: selectionLabel
            leading.layoutParams = if (stacked) LayoutParams(-1, -2) else LayoutParams(0, -2, 1f)
            actions.layoutParams = LayoutParams(if (stacked) -1 else -2, -2)
        }
        val rowBudget = if (mobile || width < dp(720)) 104 else 56
        val tabsBudget = if (mobile) 0 else 52
        val footerBudget = if (stacked) 128 else 72
        val short = limited && available < dp(tabsBudget + rowBudget + footerBudget + 48 + 96 + (48 * (scale - 1)).toInt())
        val ultra = limited && height > 0 && available < dp(224)
        if (short != shortLayout || ultra != ultraCompactLayout) {
            shortLayout = short
            ultraCompactLayout = ultra
            manager.setShortPickerLayout(short)
            manager.setUltraCompactPickerLayout(ultra)
            updateCompactFooter(ultra)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun buttonMetrics(button: MaterialButton) =
        intArrayOf(button.minHeight, button.minimumHeight, button.insetTop, button.insetBottom)

    private fun updateCompactFooter(compact: Boolean) {
        val footerParams = footer.layoutParams as LayoutParams
        footerParams.height = if (compact) dp(44) else LayoutParams.WRAP_CONTENT
        footer.layoutParams = footerParams
        footer.setPadding(if (compact) dp(4) else dp(16), if (compact) 0 else dp(if (shortLayout) 4 else 8),
            if (compact) dp(4) else dp(16), if (compact) 0 else dp(if (shortLayout) 4 else 8))
        actions.layoutParams.height = if (compact) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
        fun resizeButton(button: MaterialButton, original: IntArray) {
            button.minHeight = if (compact) dp(44) else original[0]
            button.minimumHeight = if (compact) dp(44) else original[1]
            button.insetTop = if (compact) 0 else original[2]
            button.insetBottom = if (compact) 0 else original[3]
            val params = button.layoutParams as LayoutParams
            params.height = if (compact) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
            params.marginStart = dp(if (compact) 4 else 8)
            button.layoutParams = params
        }
        resizeButton(cancelButton, cancelMetrics)
        resizeButton(confirmButton, confirmMetrics)
        nameField?.let { field ->
            field.isHintEnabled = !compact
            field.hint = if (compact) null else activity.getString(R.string.app_file_picker_name)
            val params = field.layoutParams as LayoutParams
            params.height = if (compact) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
            field.layoutParams = params
            val input = field.editText
            val original = nameMetrics
            if (input != null && original != null) {
                input.minHeight = if (compact) 0 else original[4]
                input.minimumHeight = if (compact) 0 else original[5]
                if (compact) input.setPadding(dp(8), 0, dp(8), 0)
                else input.setPadding(original[0], original[1], original[2], original[3])
            }
        }
    }

    fun show() {
        handle = dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = title,
            content = this,
            preferredWidthDp = 1000,
            preferredHeightDp = 680,
            onDismissRequested = ::onDismissRequested,
            onDismiss = ::onDismissed,
            contentFillsDialog = true,
            compactFullscreen = true,
        ))
        lifecycle?.addObserver(lifecycleObserver)
        post {
            requestFocus()
            ViewCompat.requestApplyInsets(this)
        }
    }

    private fun selectionChanged(entries: List<AndroidFileManagerController.FileEntry>) {
        selectedEntries = entries
        generation++
        preparing = false
        selectionLabel.text = when {
            entries.isEmpty() -> activity.getString(R.string.app_file_picker_none)
            multiple -> activity.getString(R.string.app_file_picker_count, entries.size)
            else -> entries.single().name
        }
        selectionLabel.setTextColor(if (entries.isEmpty()) Material3Tokens.OnSurfaceVariant else Material3Tokens.OnSurface)
        if (saveName != null && entries.size == 1) nameField?.editText?.setText(entries.single().name)
        confirmButton.setText(if (saveName != null) R.string.app_file_picker_save else if (multiple && allowEmpty && entries.isEmpty()) R.string.app_file_picker_clear else R.string.app_file_picker_select)
        updateConfirmButton()
    }

    private fun updateConfirmButton() {
        confirmButton.isEnabled = !preparing && (saveName != null || selectedEntries.isNotEmpty() || multiple && allowEmpty)
    }

    private fun confirm() {
        if (saveName != null) {
            confirmSave()
            return
        }
        if (closed || preparing || (selectedEntries.isEmpty() && !(multiple && allowEmpty))) return
        val entries = selectedEntries.toList()
        val request = ++generation
        preparing = true
        confirmButton.isEnabled = false
        val prepared = mutableListOf<OfficeSource>()
        fun prepare(index: Int) {
            if (closed || request != generation) return
            if (index == entries.size) {
                preparing = false
                delivered = true
                handle.dismiss()
                selected(prepared.toList())
                return
            }
            val entry = entries[index]
            controller.prepareForOpen(entry) { result ->
                if (closed || request != generation) return@prepareForOpen
                val file = result.getOrNull()
                if (file == null) {
                    preparing = false
                    val detail = listOfNotNull(entry.name, result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() })
                        .joinToString(": ")
                    selectionLabel.text = activity.getString(R.string.app_file_picker_open_failed, detail)
                    confirmButton.isEnabled = true
                    return@prepareForOpen
                }
                prepared.add(OfficeSource(Uri.fromFile(file), entry.name))
                prepare(index + 1)
            }
        }
        prepare(0)
    }

    private fun confirmSave() {
        if (closed || preparing) return
        val field = nameField ?: return
        val name = field.editText?.text?.toString().orEmpty().trim()
        if (name.isBlank() || name == "." || name == ".." || '/' in name || '\\' in name) {
            showSaveError(field, activity.getString(R.string.app_file_picker_invalid_name))
            return
        }
        if (requiredExtension != null && !name.endsWith(".$requiredExtension", ignoreCase = true)) {
            showSaveError(field, activity.getString(R.string.app_file_picker_required_extension, requiredExtension))
            return
        }
        field.error = null
        val path = manager.locationPath
        val request = ++generation
        preparing = true
        updateConfirmButton()
        controller.listDirectory(path) { result ->
            if (closed || request != generation || manager.locationPath != path) return@listDirectory
            preparing = false
            updateConfirmButton()
            result.onFailure { error ->
                showSaveError(field, activity.getString(R.string.app_file_picker_open_failed, error.message.orEmpty()))
            }.onSuccess { listing ->
                val existing = listing.entries.firstOrNull { it.name == name }
                val (directory, targetFile) = runCatching {
                    val directory = File(listing.path).canonicalFile
                    directory to File(directory, name).canonicalFile
                }.getOrElse { error ->
                    showSaveError(field, "无法访问目标：${error.message.orEmpty()}")
                    return@onSuccess
                }
                if (existing?.isDirectory == true || targetFile.isDirectory) {
                    showSaveError(field, "同名文件夹已存在")
                    return@onSuccess
                }
                if (!canWriteTarget(directory, targetFile)) {
                    showSaveError(field, "此位置无法直接写入，请选择可写文件夹")
                    return@onSuccess
                }
                val target = OfficeSource(Uri.fromFile(targetFile), name)
                if (existing == null && !targetFile.exists()) {
                    acceptSaved(target)
                } else {
                    dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                        title = activity.getString(R.string.app_file_picker_replace_title),
                        message = name,
                        negativeAction = DesktopMaterialDialogAction("cancel", activity.getString(R.string.app_file_picker_cancel)),
                        positiveAction = DesktopMaterialDialogAction("replace", activity.getString(R.string.app_file_picker_replace)) {
                            if (!closed && request == generation && manager.locationPath == path &&
                                field.editText?.text?.toString()?.trim() == name) {
                                if (canWriteTarget(directory, targetFile)) acceptSaved(target)
                                else showSaveError(field, "此位置无法直接写入，请选择可写文件夹")
                            }
                        },
                    ))
                }
            }
        }
    }

    private fun showSaveError(field: TextInputLayout, message: String) {
        field.error = if (ultraCompactLayout) null else message
        if (ultraCompactLayout) DesktopFeedback.show(this, message)
    }

    private fun canWriteTarget(directory: File, target: File): Boolean =
        directory.isDirectory && directory.canWrite() && target.parentFile == directory &&
            (!target.exists() || target.isFile && target.canWrite())

    private fun acceptSaved(source: OfficeSource) {
        if (closed || delivered) return
        delivered = true
        handle.dismiss()
        selected(listOf(source))
    }

    private fun installKeyboardInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (saveName != null) post {
                if (!isAttachedToWindow) return@post
                val decor = activity.window.decorView
                val decorLocation = IntArray(2).also(decor::getLocationOnScreen)
                val viewLocation = IntArray(2).also(::getLocationOnScreen)
                val keyboardTop = decorLocation[1] + decor.height - imeBottom
                val overlap = if (imeBottom == 0) 0 else (viewLocation[1] + height - keyboardTop).coerceIn(0, height)
                val boundedOverlap = overlap.coerceAtMost((height - dp(44)).coerceAtLeast(0))
                if (paddingBottom != boundedOverlap) setPadding(0, 0, 0, boundedOverlap)
                val tight = imeBottom > 0 && height - overlap < dp(320)
                manager.visibility = if (tight) INVISIBLE else VISIBLE
            }
            insets
        }
    }

    private fun onDismissRequested() {
        closed = true
        generation++
    }

    private fun onDismissed() {
        if (disposed) return
        disposed = true
        onDismissRequested()
        lifecycle?.removeObserver(lifecycleObserver)
        manager.dispose()
        if (!delivered) {
            delivered = true
            cancelled()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE)) {
            if (imeVisible) {
                val focused = findFocus()
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(focused?.windowToken ?: windowToken, 0)
                focused?.clearFocus()
                return true
            }
            if (!handleMobileBack()) handle.dismiss()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
