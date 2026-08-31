package io.github.androiddesktop

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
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
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        val array = JSONArray(raw)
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

    fun addFolder(title: String, x: Int, y: Int): DesktopItemRecord {
        val normalized = title.trim()
        require(normalized.isNotEmpty()) { "Folder title cannot be blank" }
        val item = DesktopItemRecord(
            id = UUID.randomUUID().toString(),
            kind = DesktopItemKind.Folder,
            title = normalized,
            x = x,
            y = y,
        )
        save(load() + item)
        return item
    }

    fun addApp(app: DesktopApp, parentFolderId: String?, x: Int, y: Int): DesktopItemRecord {
        require(app.packageName.isNotBlank()) { "Desktop app requires a package id" }
        val current = load()
        require(current.none { it.kind == DesktopItemKind.App && it.packageName == app.packageName && it.parentFolderId == parentFolderId }) {
            "App already exists in this desktop location"
        }
        if (parentFolderId != null) {
            require(current.any { it.id == parentFolderId && it.kind == DesktopItemKind.Folder }) { "Folder does not exist" }
        }
        val item = DesktopItemRecord(
            id = UUID.randomUUID().toString(),
            kind = DesktopItemKind.App,
            title = app.label,
            packageName = app.packageName,
            parentFolderId = parentFolderId,
            x = x,
            y = y,
        )
        save(current + item)
        return item
    }

    fun rename(id: String, title: String) {
        val normalized = title.trim()
        require(normalized.isNotEmpty()) { "Desktop item title cannot be blank" }
        save(load().map { if (it.id == id) it.copy(title = normalized) else it })
    }

    fun move(id: String, x: Int, y: Int) {
        save(load().map { if (it.id == id) it.copy(x = max(0, x), y = max(0, y)) else it })
    }

    fun moveToFolder(id: String, folderId: String?) {
        val current = load()
        val target = current.first { it.id == id }
        require(target.kind == DesktopItemKind.App) { "Only apps can be moved into folders" }
        if (folderId != null) {
            require(current.any { it.id == folderId && it.kind == DesktopItemKind.Folder }) { "Folder does not exist" }
            require(current.none {
                it.id != id && it.kind == DesktopItemKind.App && it.packageName == target.packageName && it.parentFolderId == folderId
            }) { "App already exists in destination folder" }
        }
        save(current.map { if (it.id == id) it.copy(parentFolderId = folderId) else it })
    }

    fun removeApp(id: String) {
        val target = load().first { it.id == id }
        require(target.kind == DesktopItemKind.App) { "Only app items can be removed directly" }
        save(load().filterNot { it.id == id })
    }

    fun deleteFolder(id: String) {
        val current = load()
        require(current.any { it.id == id && it.kind == DesktopItemKind.Folder }) { "Folder does not exist" }
        val restored = current.mapNotNull { item ->
            when {
                item.id == id -> null
                item.parentFolderId == id -> item.copy(parentFolderId = null)
                else -> item
            }
        }
        save(restored)
    }

    fun arrangeRoot(columns: Int, itemWidth: Int, itemHeight: Int, padding: Int) {
        require(columns > 0)
        val current = load()
        var rootIndex = 0
        save(current.map { item ->
            if (item.parentFolderId != null) return@map item
            val index = rootIndex++
            item.copy(
                x = padding + (index % columns) * itemWidth,
                y = padding + (index / columns) * itemHeight,
            )
        })
    }

    private fun save(items: List<DesktopItemRecord>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(JSONObject().apply {
                put("id", item.id)
                put("kind", item.kind.name)
                put("title", item.title)
                put("package", item.packageName)
                put("parent", item.parentFolderId ?: JSONObject.NULL)
                put("x", item.x)
                put("y", item.y)
            })
        }
                check(prefs.edit().putString(KEY_ITEMS, array.toString()).commit()) {
            "Failed to persist desktop items"
        }
    }

    private companion object {
        const val PREFS_NAME = "androiddesktop.desktop-items.v1"
        const val KEY_ITEMS = "items"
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
        val input = EditText(context).apply {
            hint = context.getString(R.string.desktop_folder_name_hint)
            setSingleLine(true)
            setText(context.getString(R.string.desktop_folder_default_name))
            selectAll()
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.desktop_new_folder)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val position = nextRootPosition()
                store.addFolder(input.text?.toString().orEmpty(), position.first, position.second)
                refresh()
            }
            .show()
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
                Material3ActionMenu.Item(1, context.getString(R.string.desktop_item_open)) { showFolder(record) },
                Material3ActionMenu.Item(2, context.getString(R.string.desktop_folder_add_app)) { showAppPicker(record.id) },
                Material3ActionMenu.Item(3, context.getString(R.string.desktop_item_rename)) { renameItem(record) },
                Material3ActionMenu.Item(4, context.getString(R.string.desktop_item_delete_folder)) { confirmDeleteFolder(record) },
            )
            DesktopItemKind.App -> buildList {
                add(Material3ActionMenu.Item(1, context.getString(R.string.desktop_item_open)) { openRecord(record, anchor) })
                add(Material3ActionMenu.Item(2, context.getString(R.string.desktop_item_move_to_folder)) { chooseFolderFor(record) })
                add(Material3ActionMenu.Item(3, context.getString(R.string.desktop_item_remove)) {
                    store.removeApp(record.id)
                    refresh()
                })
            }
        }
        Material3ActionMenu.show(anchor, items, Gravity.CENTER)
    }

    private fun showFolder(folder: DesktopItemRecord) {
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind == DesktopItemKind.App }
        val labels = if (children.isEmpty()) arrayOf(context.getString(R.string.desktop_folder_empty)) else children.map { it.title }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(folder.title)
            .setItems(labels) { _, which ->
                if (children.isNotEmpty()) {
                    val child = children[which]
                    resolveApp(child.packageName)?.let { app -> launchApp(app, layer) }
                }
            }
            .setPositiveButton(R.string.desktop_folder_add_app) { _, _ -> showAppPicker(folder.id) }
            .setNeutralButton(R.string.desktop_item_move_to_desktop) { _, _ -> chooseChildToMoveOut(folder) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.desktop_choose_app)
            .setItems(apps.map { it.label }.toTypedArray()) { _, which ->
                val app = apps[which]
                val position = if (parentFolderId == null) nextRootPosition() else 0 to 0
                store.addApp(app, parentFolderId, position.first, position.second)
                refresh()
                if (parentFolderId != null) store.load().firstOrNull { it.id == parentFolderId }?.let(::showFolder)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseFolderFor(appItem: DesktopItemRecord) {
        val folders = store.load().filter { it.kind == DesktopItemKind.Folder && it.parentFolderId == null }
        if (folders.isEmpty()) {
            Toast.makeText(context, R.string.desktop_no_folders, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.desktop_choose_folder)
            .setItems(folders.map { it.title }.toTypedArray()) { _, which ->
                store.moveToFolder(appItem.id, folders[which].id)
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseChildToMoveOut(folder: DesktopItemRecord) {
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind == DesktopItemKind.App }
        if (children.isEmpty()) {
            Toast.makeText(context, R.string.desktop_folder_empty, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.desktop_item_move_to_desktop)
            .setItems(children.map { it.title }.toTypedArray()) { _, which ->
                val child = children[which]
                val position = nextRootPosition()
                store.moveToFolder(child.id, null)
                store.move(child.id, position.first, position.second)
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renameItem(record: DesktopItemRecord) {
        val input = EditText(context).apply {
            setSingleLine(true)
            setText(record.title)
            selectAll()
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.desktop_item_rename)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                store.rename(record.id, input.text?.toString().orEmpty())
                refresh()
            }
            .show()
    }

    private fun confirmDeleteFolder(folder: DesktopItemRecord) {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.desktop_item_delete_folder)
            .setMessage(R.string.desktop_folder_delete_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.desktop_item_delete_folder) { _, _ ->
                store.deleteFolder(folder.id)
                arrange()
            }
            .show()
    }

    private fun nextRootPosition(): Pair<Int, Int> {
        val count = store.load().count { it.parentFolderId == null }
        val columns = max(1, ((layer.width.takeIf { it > 0 } ?: dp(900)) - gridPadding * 2) / (itemWidth + gridGap))
        return (gridPadding + (count % columns) * (itemWidth + gridGap)) to
            (gridPadding + (count / columns) * (itemHeight + gridGap))
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
