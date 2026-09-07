package io.github.androiddesktop

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View

import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

import org.json.JSONArray
import java.util.UUID
import kotlin.math.max

enum class DesktopItemKind {
    App,
    Folder,
}

data class DesktopItemRecord(
    val id: String,
    val kind: DesktopItemKind,
    val title: String,
    val packageName: String = "",
    val parentFolderId: String? = null,
    val x: Int = 0,
    val y: Int = 0,
)

class DesktopItemStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): List<DesktopItemRecord> {
        val array = JSONArray(rawState())
        return buildList(array.length()) {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    DesktopItemRecord(
                        id = item.getString("id"),
                        kind = DesktopItemKind.valueOf(item.getString("kind")),
                        title = item.getString("title"),
                        packageName = item.optString("package", ""),
                        parentFolderId = if (item.isNull("parent")) null else item.getString("parent"),
                        x = item.optInt("x", 0),
                        y = item.optInt("y", 0),
                    )
                )
            }
        }
    }

    fun addFolder(title: String, x: Int, y: Int) {
        transition(
            action = ACTION_ADD_FOLDER,
            id = UUID.randomUUID().toString(),
            title = title,
            value0 = x,
            value1 = y,
        )
    }

    fun addApp(app: DesktopApp, parentFolderId: String?, x: Int, y: Int) {
        transition(
            action = ACTION_ADD_APP,
            id = UUID.randomUUID().toString(),
            title = app.label,
            packageName = app.packageName,
            parentFolderId = parentFolderId.orEmpty(),
            value0 = x,
            value1 = y,
        )
    }

    fun rename(id: String, title: String) = transition(ACTION_RENAME, id = id, title = title)

    fun move(id: String, x: Int, y: Int) = transition(ACTION_MOVE, id = id, value0 = x, value1 = y)

    fun moveToFolder(id: String, folderId: String?) =
        transition(ACTION_MOVE_TO_FOLDER, id = id, parentFolderId = folderId.orEmpty())

    fun removeApp(id: String) = transition(ACTION_REMOVE_APP, id = id)

    fun deleteFolder(id: String) = transition(ACTION_DELETE_FOLDER, id = id)

    fun arrangeRoot(columns: Int, itemWidth: Int, itemHeight: Int, padding: Int) = transition(
        action = ACTION_ARRANGE_ROOT,
        value0 = columns,
        value1 = itemWidth,
        value2 = itemHeight,
        value3 = padding,
    )

    private fun transition(
        action: Int,
        id: String = "",
        title: String = "",
        packageName: String = "",
        parentFolderId: String = "",
        value0: Int = 0,
        value1: Int = 0,
        value2: Int = 0,
        value3: Int = 0,
    ) {
        val next = DesktopCoreNative.desktopItemsTransition(
            rawState(),
            action,
            id,
            title,
            packageName,
            parentFolderId,
            value0,
            value1,
            value2,
            value3,
        )
        check(prefs.edit().putString(KEY_ITEMS, next).commit()) { "Failed to persist desktop items" }
    }

    private fun rawState(): String = prefs.getString(KEY_ITEMS, null) ?: "[]"

    private companion object {
        const val PREFS_NAME = "androiddesktop.desktop-items.v1"
        const val KEY_ITEMS = "items"
        const val ACTION_ADD_FOLDER = 0
        const val ACTION_ADD_APP = 1
        const val ACTION_RENAME = 2
        const val ACTION_MOVE = 3
        const val ACTION_MOVE_TO_FOLDER = 4
        const val ACTION_REMOVE_APP = 5
        const val ACTION_DELETE_FOLDER = 6
        const val ACTION_ARRANGE_ROOT = 7
    }
}
class DesktopItemHost(
    private val context: Context,
    private val layer: FrameLayout,
    private val store: DesktopItemStore,
    private val availableApps: () -> List<DesktopApp>,
    private val resolveApp: (String) -> DesktopApp?,
    private val resolveIcon: (DesktopApp) -> Drawable,
        private val launchApp: (DesktopApp, View) -> Unit,
    private val dialogHost: DesktopMaterialDialogHost,
) {
    private val itemWidth = dp(92)
    private val itemHeight = dp(96)
    private val gridGap = dp(8)
    private val gridPadding = dp(12)

    fun refresh() {
        val records = store.load()
        layer.removeAllViews()
        records.filter { it.parentFolderId == null }.forEach { record ->
            val itemView = buildRootItem(record)
            layer.addView(
                itemView,
                FrameLayout.LayoutParams(itemWidth, itemHeight).apply {
                    leftMargin = record.x
                    topMargin = record.y
                },
            )
        }
    }

    fun createFolder() {
        val field = createDesktopMaterialTextField(
            context,
            context.getString(R.string.desktop_folder_name_hint),
            context.getString(R.string.desktop_folder_default_name),
        )
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_new_folder),
                content = field.layout,
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("create", context.getString(android.R.string.ok), dismissAfterClick = false) { handle ->
                    val title = field.input.text?.toString().orEmpty().trim()
                    if (title.isBlank()) {
                        field.layout.error = context.getString(R.string.desktop_folder_name_hint)
                        return@DesktopMaterialDialogAction
                    }
                    field.layout.error = null
                    val position = nextRootPosition()
                    store.addFolder(title, position.first, position.second)
                    refresh()
                    handle.dismiss()
                },
                preferredHeightDp = 270,
            )
        )
    }

    fun addAppToDesktop() = showAppPicker(parentFolderId = null)

    fun arrange() {
        val columns = max(1, (layer.width - gridPadding * 2) / (itemWidth + gridGap))
        store.arrangeRoot(columns, itemWidth + gridGap, itemHeight + gridGap, gridPadding)
        refresh()
    }

    private fun buildRootItem(record: DesktopItemRecord): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            isLongClickable = true
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = Material3Tokens.ripple(Material3Tokens.SurfaceContainerHigh, dp(16))
            contentDescription = record.title
        }

        if (record.kind == DesktopItemKind.Folder) {
            container.addView(TextView(context).apply {
                text = "📁"
                textSize = 36f
                gravity = Gravity.CENTER
                includeFontPadding = false
                contentDescription = null
            }, LinearLayout.LayoutParams(dp(56), dp(56)))
        } else {
            val app = resolveApp(record.packageName)
            container.addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
                setImageDrawable(app?.let(resolveIcon) ?: DefaultAppIconDrawable(record.title, record.title.take(1), record.packageName))
            }, LinearLayout.LayoutParams(dp(56), dp(56)))
        }

        container.addView(TextView(context).apply {
            text = record.title
            textSize = 11f
            maxLines = 2
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Material3Tokens.OnSurface)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        installGestures(container, record)
        container.setOnContextClickListener {
            showItemMenu(record, container)
            true
        }
        return container
    }

    private fun installGestures(view: View, record: DesktopItemRecord) {
        var dragged = false
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                openRecord(record, view)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!dragged) showItemMenu(record, view)
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                dragged = true
                val maxX = (layer.width - view.width).coerceAtLeast(0).toFloat()
                val maxY = (layer.height - view.height).coerceAtLeast(0).toFloat()
                view.x = (view.x - distanceX).coerceIn(0f, maxX)
                view.y = (view.y - distanceY).coerceIn(0f, maxY)
                return true
            }
        })
        view.setOnTouchListener { _, event ->
            val handled = detector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP && dragged) {
                store.move(record.id, view.x.toInt(), view.y.toInt())
                dragged = false
                true
            } else {
                handled
            }
        }
    }

    private fun openRecord(record: DesktopItemRecord, anchor: View) {
        when (record.kind) {
            DesktopItemKind.Folder -> showFolder(record)
            DesktopItemKind.App -> resolveApp(record.packageName)?.let { launchApp(it, anchor) }
        }
    }

    private fun showItemMenu(record: DesktopItemRecord, anchor: View) {
        val items = when (record.kind) {
            DesktopItemKind.Folder -> listOf(
                KotlinDesignActionMenu.Item(1, context.getString(R.string.desktop_item_open), iconRes = R.drawable.ic_open_24) { showFolder(record) },
                KotlinDesignActionMenu.Item(2, context.getString(R.string.desktop_folder_add_app), iconRes = R.drawable.ic_folder_add_24) { showAppPicker(record.id) },
                KotlinDesignActionMenu.Item(3, context.getString(R.string.desktop_item_rename), iconRes = R.drawable.ic_edit_24) { renameItem(record) },
                KotlinDesignActionMenu.Item(4, context.getString(R.string.desktop_item_delete_folder), iconRes = R.drawable.ic_delete_24, destructive = true) { confirmDeleteFolder(record) },
            )
            DesktopItemKind.App -> buildList {
                add(KotlinDesignActionMenu.Item(1, context.getString(R.string.desktop_item_open), iconRes = R.drawable.ic_open_24) { openRecord(record, anchor) })
                add(KotlinDesignActionMenu.Item(2, context.getString(R.string.desktop_item_move_to_folder), iconRes = R.drawable.ic_folder_24) { chooseFolderFor(record) })
                add(KotlinDesignActionMenu.Item(3, context.getString(R.string.desktop_item_remove), iconRes = R.drawable.ic_delete_24, destructive = true) {
                    store.removeApp(record.id)
                    refresh()
                })
            }
        }
        KotlinDesignActionMenu.show(anchor, items, Gravity.CENTER)
    }

    private fun showFolder(folder: DesktopItemRecord) {
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind == DesktopItemKind.App }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = folder.title,
                message = if (children.isEmpty()) context.getString(R.string.desktop_folder_empty) else null,
                items = children.map { child ->
                    DesktopMaterialDialogItem(child.title, onClick = { _ ->
                        resolveApp(child.packageName)?.let { app -> launchApp(app, layer) }
                    })
                },
                positiveAction = DesktopMaterialDialogAction("add", context.getString(R.string.desktop_folder_add_app)) {
                    showAppPicker(folder.id)
                },
                neutralAction = DesktopMaterialDialogAction("move-out", context.getString(R.string.desktop_item_move_to_desktop)) {
                    chooseChildToMoveOut(folder)
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = if (children.size > 3) 420 else 330,
            )
        )
    }

    private fun showAppPicker(parentFolderId: String?) {
        val current = store.load()
        val apps = availableApps()
            .filter { app -> app.packageName.isNotBlank() }
            .filter { app -> current.none { it.kind == DesktopItemKind.App && it.packageName == app.packageName && it.parentFolderId == parentFolderId } }
            .sortedBy { it.label.lowercase() }
        if (apps.isEmpty()) {
            Toast.makeText(context, R.string.desktop_no_available_apps, Toast.LENGTH_SHORT).show()
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_choose_app),
                items = apps.map { app ->
                    DesktopMaterialDialogItem(app.label, onClick = { _ ->
                        val position = if (parentFolderId == null) nextRootPosition() else 0 to 0
                        store.addApp(app, parentFolderId, position.first, position.second)
                        refresh()
                        if (parentFolderId != null) store.load().firstOrNull { it.id == parentFolderId }?.let(::showFolder)
                    })
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = 460,
            )
        )
    }

    private fun chooseFolderFor(appItem: DesktopItemRecord) {
        val folders = store.load().filter { it.kind == DesktopItemKind.Folder && it.parentFolderId == null }
        if (folders.isEmpty()) {
            Toast.makeText(context, R.string.desktop_no_folders, Toast.LENGTH_SHORT).show()
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_choose_folder),
                items = folders.map { folder ->
                    DesktopMaterialDialogItem(folder.title, onClick = { _ ->
                        store.moveToFolder(appItem.id, folder.id)
                        refresh()
                    })
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = 400,
            )
        )
    }

    private fun chooseChildToMoveOut(folder: DesktopItemRecord) {
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind == DesktopItemKind.App }
        if (children.isEmpty()) {
            Toast.makeText(context, R.string.desktop_folder_empty, Toast.LENGTH_SHORT).show()
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_item_move_to_desktop),
                items = children.map { child ->
                    DesktopMaterialDialogItem(child.title, onClick = { _ ->
                        val position = nextRootPosition()
                        store.moveToFolder(child.id, null)
                        store.move(child.id, position.first, position.second)
                        refresh()
                    })
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = 400,
            )
        )
    }

    private fun renameItem(record: DesktopItemRecord) {
        val field = createDesktopMaterialTextField(context, context.getString(R.string.desktop_item_rename), record.title)
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_item_rename),
                content = field.layout,
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("save", context.getString(android.R.string.ok), dismissAfterClick = false) { handle ->
                    val title = field.input.text?.toString().orEmpty().trim()
                    if (title.isBlank()) {
                        field.layout.error = context.getString(R.string.desktop_folder_name_hint)
                        return@DesktopMaterialDialogAction
                    }
                    field.layout.error = null
                    store.rename(record.id, title)
                    refresh()
                    handle.dismiss()
                },
                preferredHeightDp = 270,
            )
        )
    }

    private fun confirmDeleteFolder(folder: DesktopItemRecord) {
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_item_delete_folder),
                message = context.getString(R.string.desktop_folder_delete_confirm),
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("delete", context.getString(R.string.desktop_item_delete_folder)) {
                    store.deleteFolder(folder.id)
                    arrange()
                },
                preferredHeightDp = 270,
            )
        )
    }

    private fun nextRootPosition(): Pair<Int, Int> {
        val count = store.load().count { it.parentFolderId == null }
        val columns = max(1, ((layer.width.takeIf { it > 0 } ?: dp(900)) - gridPadding * 2) / (itemWidth + gridGap))
        return (gridPadding + (count % columns) * (itemWidth + gridGap)) to
            (gridPadding + (count / columns) * (itemHeight + gridGap))
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
