package io.github.androiddesktop

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.slider.Slider
import io.github.androiddesktop.widgets.FixtureAppWidgetProvider
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real AppWidget host behavior for the desktop.
 *
 * The fixture provider, RemoteViews layout and configure activity live in the instrumentation APK, so
 * they run under the test UID and are bound by the desktop exactly like an external provider. Nothing
 * is shared through a static: the desktop host binds the fixture through AppWidgetManager, and every
 * assertion reads platform state, the live HostView tree, or AppWidgetOptions.
 *
 * The test drives the same controls a user sees. The system bind permission sheet is completed by an
 * accessibility click when it appears; the test never injects a bind result or grants appops through
 * a shell command.
 */
@RunWith(AndroidJUnit4::class)
class DesktopAppWidgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var fixtureComponent: ComponentName
    private var activeDecor: View? = null
    private var activeSession: DesktopSession? = null
    private var configureEvidence: String? = null
    private var configureWidgetId: Int? = null

    @Before
    fun setUp() {
        fixtureComponent = ComponentName(instrumentation.context, FixtureAppWidgetProvider::class.java)
        configureEvidence = null
        configureWidgetId = null
    }

    @After
    fun tearDown() {
        activeSession?.let { runCatching { it.close() } }
        activeSession = null
        activeDecor = null
    }

    @Test
    fun pickerAddsFixtureAndRendersClicksAndProviderUpdates() {
        runDesktop { session ->
            val id = addFixtureThroughPicker(session)
            val view = awaitHostView(session.layer, id)
            assertEquals("fixture-idle", fixtureText(view))

            val button = findInHost(view, io.github.androiddesktop.test.R.id.fixture_appwidget_button)
            assertNotNull("Fixture button must be inflated by the host", button)
            assertEquals(
                "RemoteViews Button must stay a platform widget",
                android.widget.Button::class.java,
                button?.javaClass,
            )
            instrumentation.runOnMainSync { button!!.performClick() }
            assertEquals("clicked", awaitFixtureText(view, "clicked"))

            broadcastToFixture(FixtureAppWidgetProvider.ACTION_SET_TEXT, id, "provider-pushed")
            assertEquals("provider-pushed", awaitFixtureText(view, "provider-pushed"))
        }
    }

    @Test
    fun stoppingThenStartingListeningKeepsTheMountedView() {
        runDesktop { session ->
            val id = addFixtureThroughPicker(session)
            val view = awaitHostView(session.layer, id)
            assertEquals("fixture-idle", fixtureText(view))

            instrumentation.runOnMainSync { session.controller.onStop() }
            broadcastToFixture(FixtureAppWidgetProvider.ACTION_SET_TEXT, id, "while-stopped")
            instrumentation.runOnMainSync { session.controller.onStart() }

            assertEquals("Listening must not rebuild the host view", view, awaitHostView(session.layer, id))
            assertEquals("while-stopped", awaitFixtureText(view, "while-stopped"))
            broadcastToFixture(FixtureAppWidgetProvider.ACTION_SET_TEXT, id, "after-start")
            assertEquals("after-start", awaitFixtureText(view, "after-start"))
            assertEquals("A provider update must stay on the same HostView", view, awaitHostView(session.layer, id))
        }
    }

    @Test
    fun firstConfigureCancelReleasesTheNewlyBoundId() {
        runDesktop { session ->
            val id = startPickerAndReachConfigure(session)
            val manager = session.manager()
            val bound = manager.getAppWidgetInfo(id)
            assertTrue(
                "The new id must be bound before the cancel",
                bound?.provider == fixtureComponent && id in hostIds(session.host),
            )

            clickConfigureButton(CONFIGURE_CANCEL)
            awaitCondition("id release after cancel", 12_000) {
                manager.getAppWidgetInfo(id) == null && id !in hostIds(session.host)
            }
            awaitCondition("Rust pending cleared after cancel") {
                pendingWidgetId(session.controller) == 0
            }
            assertTrue(
                "The host view must not remain for a canceled first configure",
                hostViews(session.layer).none { hostViewId(it) == id },
            )
        }
    }

    @Test
    fun reconfigureStartedFromTheMenuAndCanceledKeepsTheId() {
        runDesktop { session ->
            val id = addFixtureThroughPicker(session)
            val view = awaitHostView(session.layer, id)

            openControllerMenu(view)
            clickMenuText(RECONFIGURE_LABELS)
            awaitConfigureActivity()
            clickConfigureButton(CONFIGURE_CANCEL)

            awaitCondition("configured host view returns") {
                onMainValue { view.parent != null }
            }
            val manager = session.manager()
            assertTrue(
                "Canceling a reconfigure must keep the bound id",
                manager.getAppWidgetInfo(id)?.provider == fixtureComponent && id in hostIds(session.host),
            )
            awaitCondition("Rust pending cleared after reconfigure cancel") {
                pendingWidgetId(session.controller) == 0
            }
            assertEquals(id, hostViewId(awaitHostView(session.layer, id)))
            assertEquals("fixture-idle", fixtureText(awaitHostView(session.layer, id)))
        }
    }

    @Test
    fun resizeSliderCommitUpdatesAppWidgetOptions() {
        runDesktop { session ->
            val id = addFixtureThroughPicker(session)
            val view = awaitHostView(session.layer, id)
            val manager = session.manager()
            awaitCondition("initial AppWidgetOptions", diagnose = { widgetDiagnostics(id, view) }) {
                manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) > 0
            }
            val before = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)

            openControllerMenu(view)
            clickMenuText(RESIZE_LABELS)
            val slider = awaitValue("resize slider") { sliderOnMainThread() }
            instrumentation.runOnMainSync {
                slider.value = if (slider.value != slider.valueTo) slider.valueTo else slider.valueFrom
            }
            clickMenuText(APPLY_LABELS)

            val after = awaitValue("options commit", 12_000, diagnose = { widgetDiagnostics(id, view) }) {
                manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                    .takeIf { it != before }
            }
            assertTrue("The slider commit must change AppWidgetOptions, before=$before after=$after", after != before)
            assertEquals("A resize must keep the bound id", id, hostViewId(awaitHostView(session.layer, id)))
        }
    }

    @Test
    fun hostBoundsChangeKeepsMountedViewAndRefreshesContentOptions() {
        runDesktop { session ->
            val id = addFixtureThroughPicker(session)
            val view = awaitHostView(session.layer, id)
            assertEquals("fixture-idle", fixtureText(view))
            val otherIds = hostIds(session.host) - id
            val originalLayout = onMainValue {
                val params = session.layer.layoutParams as ViewGroup.MarginLayoutParams
                intArrayOf(params.width, params.height)
            }
            val originalWidth = onMainValue { session.layer.width }
            val originalHeight = onMainValue { session.layer.height }
            val changedWidth = (originalWidth * 3 / 4).coerceAtLeast(1)
            val changedHeight = (originalHeight * 3 / 4).coerceAtLeast(1)

            var failure: Throwable? = null
            try {
                instrumentation.runOnMainSync {
                    val params = session.layer.layoutParams as ViewGroup.MarginLayoutParams
                    params.width = changedWidth
                    params.height = changedHeight
                    session.layer.layoutParams = params
                    session.layer.requestLayout()
                }
                awaitCondition(
                    "widget layer layout change",
                    12_000,
                    diagnose = { widgetDiagnostics(id, view) },
                ) {
                    onMainValue {
                        session.layer.width == changedWidth &&
                            session.layer.height == changedHeight
                    }
                }

                val changed = awaitHostView(session.layer, id)
                assertTrue("A host bounds refresh must keep the mounted view", view === changed)
                awaitOptionsMatchHostView(session, id, changed)
                assertEquals("fixture-idle", fixtureText(changed))
                assertTrue(
                    "Other widgets must survive a host bounds refresh",
                    hostIds(session.host).containsAll(otherIds),
                )
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                val restore = runCatching {
                    instrumentation.runOnMainSync {
                        val params = session.layer.layoutParams as ViewGroup.MarginLayoutParams
                        params.width = originalLayout[0]
                        params.height = originalLayout[1]
                        session.layer.layoutParams = params
                        session.layer.requestLayout()
                    }
                    awaitCondition(
                        "widget layer layout restore",
                        12_000,
                        diagnose = { widgetDiagnostics(id, view) },
                    ) {
                        onMainValue {
                            session.layer.width == originalWidth &&
                                session.layer.height == originalHeight
                        }
                    }

                    val restored = awaitHostView(session.layer, id)
                    assertTrue("Restoring bounds must keep the mounted view", view === restored)
                    awaitOptionsMatchHostView(session, id, restored)
                    assertEquals("fixture-idle", fixtureText(restored))
                }
                if (failure == null) restore.getOrThrow()
            }
        }
    }

    @Test
    fun activityRecreationKeepsTheIdAndContentWithoutReconfiguring() {
        runDesktop { session ->
            val id = addFixtureThroughPicker(session)
            assertEquals("fixture-idle", fixtureText(awaitHostView(session.layer, id)))

            session.recreate()

            val rebuilt = awaitHostView(session.layer, id)
            assertEquals("Recreation must keep the bound id", id, hostViewId(rebuilt))
            assertEquals("Recreation must keep the provider content", "fixture-idle", fixtureText(rebuilt))
        }
    }

    @Test
    fun densityChangeRebuildsHostViewGeometryAndOptionsThenRestores() {
        runDesktop { session ->
            val id = addFixtureThroughPicker(session)
            val before = awaitHostView(session.layer, id)
            val originalWidth = before.width
            val originalHeight = before.height
            val currentMode = GlobalUiScale.mode(session.activity)
            val currentConfiguration = session.activity.resources.configuration
            val original = GlobalUiScale.Profile(
                mode = currentMode,
                scale = GlobalUiScale.scale(session.activity, currentMode),
                font = GlobalUiScale.font(session.activity, currentMode),
                densityDpi = session.activity.resources.displayMetrics.densityDpi,
                fontScale = currentConfiguration.fontScale,
                widthDp = currentConfiguration.screenWidthDp,
                heightDp = currentConfiguration.screenHeightDp,
            )
            val delta = if (original.densityDpi < 400) 80 else 60
            val changedDensity = if (original.densityDpi + delta <= 640) {
                original.densityDpi + delta
            } else {
                (original.densityDpi - delta).coerceAtLeast(120)
            }
            assertTrue("The test needs a real density change", changedDensity != original.densityDpi)
            val ratio = original.densityDpi.toFloat() / changedDensity
            val changed = original.copy(
                densityDpi = changedDensity,
                widthDp = (original.widthDp * ratio).roundToInt().coerceAtLeast(1),
                heightDp = (original.heightDp * ratio).roundToInt().coerceAtLeast(1),
            )

            var changedHost = before
            var failure: Throwable? = null
            try {
                applyDisplayProfile(session.activity, changed)
                val rebuilt = awaitValue("density rebuild", 12_000, diagnose = { widgetDiagnostics(id, before) }) {
                    hostViews(session.layer).firstOrNull {
                        it.appWidgetId == id && it !== before && it.width > 0 && it.height > 0
                    }
                }
                changedHost = rebuilt
                assertEquals(id, hostViewId(rebuilt))
                assertEquals(
                    "The rebuilt HostView must use the new density",
                    changedDensity,
                    rebuilt.context.resources.displayMetrics.densityDpi,
                )
                assertHostInsideLayer(session.layer, rebuilt)
                awaitOptionsMatchHostView(session, id, rebuilt)
                assertEquals("fixture-idle", fixtureText(rebuilt))
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                val restore = runCatching {
                    applyDisplayProfile(session.activity, original)
                    val restored = awaitValue("original density restore", 12_000, diagnose = { widgetDiagnostics(id, before) }) {
                        hostViews(session.layer).firstOrNull {
                            it.appWidgetId == id && it !== changedHost &&
                                it.width == originalWidth &&
                                it.height == originalHeight
                        }
                    }
                    assertEquals(
                        "The restored HostView must use the original density",
                        original.densityDpi,
                        restored.context.resources.displayMetrics.densityDpi,
                    )
                    assertEquals(
                        "The restored configuration must keep the original font scale",
                        original.fontScale,
                        restored.context.resources.configuration.fontScale,
                        0.0001f,
                    )
                    awaitOptionsMatchHostView(session, id, restored)
                }
                if (failure == null) restore.getOrThrow()
            }
        }
    }

    // ---- desktop / picker / fixture driving ----

    private fun runDesktop(block: (DesktopSession) -> Unit) {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val session = DesktopSession(scenario)
        activeSession = session
        var failure: Throwable? = null
        try {
            session.refresh()
            block(session)
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            val cleanup = runCatching { session.close() }
            activeSession = null
            scenario.close()
            if (failure == null) cleanup.getOrThrow()
        }
    }

    private inner class DesktopSession(
        private val scenario: ActivityScenario<MainActivity>,
    ) {
        lateinit var activity: MainActivity
        lateinit var controller: DesktopAppWidgetController
        lateinit var host: AppWidgetHost
        lateinit var layer: ViewGroup
        val ownedIds = LinkedHashSet<Int>()

        fun refresh() {
            scenario.onActivity { current ->
                activity = current
                controller = controller(current)
                host = appWidgetHost(controller)
                layer = widgetLayer(current)
                activeDecor = current.window.decorView
            }
            awaitCondition("widget controller snapshot") {
                onMainValue {
                    controller.javaClass.declaredFields
                        .firstOrNull { it.name == "snapshot" }
                        ?.apply { isAccessible = true }
                        ?.get(controller) != null
                }
            }
        }

        fun recreate() {
            scenario.recreate()
            refresh()
        }

        fun manager(): AppWidgetManager = activity.getSystemService(AppWidgetManager::class.java)

        fun close() {
            instrumentation.waitForIdleSync()
            var firstFailure: Throwable? = null
            for (id in ownedIds.toList()) {
                val active = manager().getAppWidgetInfo(id) != null &&
                    hostViews(layer).any { hostViewId(it) == id }
                if (!active) continue
                try {
                    openControllerMenuForId(this, id)
                    clickMenuText(REMOVE_LABELS)
                    awaitCondition("own widget removal", 12_000) {
                        manager().getAppWidgetInfo(id) == null &&
                            hostViews(layer).none { hostViewId(it) == id }
                    }
                } catch (error: Throwable) {
                    if (firstFailure == null) firstFailure = error
                }
            }

            val pendingId = pendingWidgetId(controller)
            if (pendingId in ownedIds && hostViews(layer).none { hostViewId(it) == pendingId }) {
                try {
                    instrumentation.runOnMainSync { controller.showPicker() }
                    clickMenuText(CANCEL_PENDING_LABELS)
                    awaitCondition("own pending cancellation", 12_000) {
                        pendingWidgetId(controller) != pendingId
                    }
                } catch (error: Throwable) {
                    if (firstFailure == null) firstFailure = error
                }
            }
            firstFailure?.let { throw it }
        }
    }

    /** Opens the controller picker, clicks the fixture provider, and completes its configure step. */
    private fun addFixtureThroughPicker(session: DesktopSession): Int {
        val before = hostIds(session.host)
        instrumentation.runOnMainSync { session.controller.showPicker() }
        awaitCondition("fixture provider in picker", diagnose = { accessibilityDiagnostics() }) {
            findPickerProviderOption(FIXTURE_LABEL) != null
        }
        clickPickerProvider(FIXTURE_LABEL)
        val id = awaitValue("new owned id", 12_000, diagnose = { pickerFlowDiagnostics() }) {
            (hostIds(session.host) - before).firstOrNull()
        }
        Log.i(TAG, "picker completed hostId=$id configureEvidence=$configureEvidence configureId=$configureWidgetId")
        session.ownedIds.add(id)
        awaitConfigureActivity()
        clickConfigureButton(CONFIGURE_COMPLETE)
        awaitHostView(session.layer, id)
        return id
    }

    /** Opens the picker and clicks the fixture, then stops at the configure step without completing. */
    private fun startPickerAndReachConfigure(session: DesktopSession): Int {
        val before = hostIds(session.host)
        instrumentation.runOnMainSync { session.controller.showPicker() }
        awaitCondition("fixture provider in picker", diagnose = { accessibilityDiagnostics() }) {
            findPickerProviderOption(FIXTURE_LABEL) != null
        }
        clickPickerProvider(FIXTURE_LABEL)
        val id = awaitValue("new owned id before configure", 12_000, diagnose = { pickerFlowDiagnostics() }) {
            (hostIds(session.host) - before).firstOrNull()
        }
        session.ownedIds.add(id)
        awaitConfigureActivity()
        return id
    }

    private fun awaitConfigureActivity() {
        var authorized = false
        awaitCondition("configure activity", 15_000, diagnose = { accessibilityDiagnostics() }) {
            if (configureActivityVisible()) return@awaitCondition true
            if (!authorized && authorizeSystemBindIfVisible()) authorized = true
            false
        }
        val title = findAccessibilityNode { node ->
            node.contentDescription?.toString() == CONFIGURE_TITLE
        }
        configureEvidence = title?.text?.toString()?.takeIf { it.isNotBlank() }
            ?: title?.contentDescription?.toString()
            ?: "<missing>"
        configureWidgetId = CONFIGURE_ID_PATTERN.find(configureEvidence.orEmpty())
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()
        Log.i(TAG, "configure activity evidence=$configureEvidence parsedId=$configureWidgetId")
    }

    private fun configureActivityVisible(): Boolean =
        findAccessibilityNode { node -> node.contentDescription?.toString() == CONFIGURE_TITLE } != null

    private fun authorizeSystemBindIfVisible(): Boolean {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() != BIND_SETTINGS_PACKAGE) return false
        if (!subtreeContainsLabel(root, FIXTURE_LABEL)) return false
        val button = findNodeBelow(root) { node ->
            node.isClickable && node.isEnabled && node.viewIdResourceName == ANDROID_POSITIVE_BUTTON_ID
        } ?: findNodeBelow(root) { node ->
            if (!node.isClickable || !node.isEnabled) return@findNodeBelow false
            val label = nodeLabel(node)?.trim() ?: return@findNodeBelow false
            BIND_CREATE_LABELS.any { label.equals(it, ignoreCase = true) }
        } ?: return false
        return button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun clickConfigureButton(contentDescription: String) {
        awaitCondition("configure button '$contentDescription'") {
            findAccessibilityNode { node -> node.contentDescription?.toString() == contentDescription } != null
        }
        clickAccessibilityDescription(contentDescription)
        instrumentation.waitForIdleSync()
    }

    /**
     * Clicks the provider row in the picker dialog. Mounted widget headers repeat the provider label
     * and are also clickable, so an unscoped accessibility match can select the desktop card forever.
     */
    private fun clickPickerProvider(label: String) {
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < deadline) {
            val clicked = AtomicReference(false)
            instrumentation.runOnMainSync {
                findPickerProviderOptionOnMainThread(label)?.let { clicked.set(it.performClick()) }
            }
            if (clicked.get()) {
                return
            }
            SystemClock.sleep(60)
        }
        throw AssertionError(
            "Picker provider '$label' was not clickable\n${accessibilityDiagnostics()}",
        )
    }

    private fun findPickerProviderOption(label: String): TextView? =
        onMainValue { findPickerProviderOptionOnMainThread(label) }

    private fun findPickerProviderOptionOnMainThread(label: String): TextView? {
        val root = activeDecor ?: return null
        return findDesktopMaterialDialogs(root)
            .firstNotNullOfOrNull { dialog ->
                collectClickableTexts(dialog).firstOrNull {
                    it.isEnabled && it.text.toString().contains(label, ignoreCase = true)
                }
            }
    }

    private fun findDesktopMaterialDialogs(root: View): List<View> {
        val found = ArrayList<View>()
        fun walk(view: View) {
            if (view.contentDescription?.toString()?.startsWith(MATERIAL_DIALOG_DESCRIPTION_PREFIX) == true) {
                found.add(view)
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
        walk(root)
        return found
    }

    private fun clickAccessibilityDescription(contentDescription: String) {
        clickAccessibilityNode { node -> node.contentDescription?.toString() == contentDescription }
            ?: throw AssertionError(
                "Could not click accessibility description '$contentDescription'\n${accessibilityDiagnostics()}",
            )
    }

    private fun clickAccessibilityNode(
        matcher: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < deadline) {
            findAccessibilityNode(matcher)?.let { node ->
                if (clickNodeOrClickableParent(node)) return node
            }
            SystemClock.sleep(60)
        }
        return null
    }

    private fun clickNodeOrClickableParent(found: AccessibilityNodeInfo): Boolean {
        var node: AccessibilityNodeInfo? = found
        while (node != null) {
            if (node.isEnabled && node.isClickable &&
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
            node = node.parent
        }
        return false
    }

    private fun findAccessibilityNode(
        matcher: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val roots = listOfNotNull(instrumentation.uiAutomation.rootInActiveWindow) +
            instrumentation.uiAutomation.windows.mapNotNull { it.root }
        for (root in roots) {
            findAccessibilityNodeBelow(root, matcher)?.let { return it }
        }
        return null
    }

    private fun findAccessibilityNodeBelow(
        node: AccessibilityNodeInfo,
        matcher: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (matcher(node)) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            findAccessibilityNodeBelow(child, matcher)?.let { return it }
        }
        return null
    }

    private fun findNodeBelow(
        root: AccessibilityNodeInfo,
        matcher: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? = findAccessibilityNodeBelow(root, matcher)

    private fun subtreeContainsLabel(root: AccessibilityNodeInfo, text: String): Boolean =
        findNodeBelow(root) { node ->
            nodeLabel(node)?.contains(text, ignoreCase = true) == true
        } != null

    private fun nodeLabel(node: AccessibilityNodeInfo): String? =
        when {
            !node.text.isNullOrBlank() -> node.text.toString()
            !node.contentDescription.isNullOrBlank() -> node.contentDescription.toString()
            else -> null
        }

    private fun accessibilityDiagnostics(): String {
        val roots = listOfNotNull(instrumentation.uiAutomation.rootInActiveWindow) +
            instrumentation.uiAutomation.windows.mapNotNull { it.root }
        val summaries = ArrayList<String>()
        fun field(value: CharSequence?): String =
            value?.toString()
                ?.replace('\n', ' ')
                ?.replace('\r', ' ')
                ?.replace('\t', ' ')
                ?.take(MAX_DIAGNOSTIC_FIELD_CHARS)
                .orEmpty()
        fun describe(node: AccessibilityNodeInfo): String {
            val bounds = Rect().also(node::getBoundsInScreen)
            return "class=${node.className?.toString()?.substringAfterLast('.')} " +
                "viewId=${field(node.viewIdResourceName)} text=${field(node.text)} " +
                "desc=${field(node.contentDescription)} clickable=${node.isClickable} " +
                "enabled=${node.isEnabled} focused=${node.isFocused} " +
                "bounds=${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}"
        }
        fun walk(node: AccessibilityNodeInfo) {
            if (summaries.size >= MAX_DIAGNOSTIC_NODES) return
            if (node.isVisibleToUser &&
                (node.isClickable || !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank())
            ) {
                summaries.add(describe(node))
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(::walk)
                if (summaries.size >= MAX_DIAGNOSTIC_NODES) return
            }
        }
        for (root in roots) {
            walk(root)
            if (summaries.size >= MAX_DIAGNOSTIC_NODES) break
        }
        return "visibleNodes=${summaries.joinToString(prefix = "[", postfix = "]") { it }}"
    }

    private fun pickerFlowDiagnostics(): String =
        "configureEvidence=${configureEvidence ?: "<none>"} " +
            "configureId=${configureWidgetId ?: "<none>"}\n${accessibilityDiagnostics()}"

    private fun broadcastToFixture(action: String, id: Int, text: String) {
        val command = "am broadcast -n ${fixtureComponent.flattenToShortString()} -a $action " +
            "-e ${FixtureAppWidgetProvider.EXTRA_TEXT} $text --eia ${AppWidgetManager.EXTRA_APPWIDGET_IDS} $id"
        val output = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).use { it.readBytes().toString(Charsets.UTF_8) }.trim()
        Log.i(TAG, "broadcast action=$action widgetId=$id output=$output")
        assertTrue(
            "Fixture broadcast action=$action widgetId=$id failed: $output",
            Regex("Broadcast completed: result=0\\b").containsMatchIn(output),
        )
    }

    private fun openControllerMenuForId(session: DesktopSession, id: Int) {
        val view = hostViews(session.layer).firstOrNull { hostViewId(it) == id }
            ?: throw AssertionError("Host view for $id is not mounted")
        openControllerMenu(view)
    }

    private fun openControllerMenu(view: AppWidgetHostView) {
        val button = awaitValue("controller options button") {
            onMainValue { findOptionsButton(view) }
        }
        instrumentation.runOnMainSync { button.performClick() }
        SystemClock.sleep(150)
    }

    private fun findOptionsButton(view: View): View? {
        var ancestor = view.parent as? View
        while (ancestor != null) {
            findDescendantByDescriptionPrefix(ancestor, OPTIONS_PREFIX)?.let { return it }
            ancestor = ancestor.parent as? View
        }
        return null
    }

    private fun findDescendantByDescriptionPrefix(root: View, prefix: String): View? {
        if (root.contentDescription?.toString()?.startsWith(prefix) == true) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findDescendantByDescriptionPrefix(root.getChildAt(index), prefix)?.let { return it }
            }
        }
        return null
    }

    private fun clickMenuText(labels: List<String>) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            val matchRef = AtomicReference<TextView?>(null)
            instrumentation.runOnMainSync {
                val match = activeDecor?.let { root ->
                    collectClickableTexts(root)
                        .firstOrNull { text -> labels.any { text.text.contains(it, ignoreCase = true) } }
                }
                matchRef.set(match)
            }
            val match = matchRef.get()
            if (match != null) {
                instrumentation.runOnMainSync { match.performClick() }
                SystemClock.sleep(180)
                return
            }
            SystemClock.sleep(60)
        }
        throw AssertionError("Menu item not found for $labels")
    }

    private fun collectClickableTexts(root: View): List<TextView> {
        val found = ArrayList<TextView>()
        fun walk(node: View) {
            if (node is TextView && node.isClickable && node.text.isNotBlank()) found.add(node)
            if (node is ViewGroup) for (index in 0 until node.childCount) walk(node.getChildAt(index))
        }
        walk(root)
        return found
    }

    /** Reads the resize panel's Material slider on the main thread. */
    private fun sliderOnMainThread(): Slider? =
        onMainValue { activeDecor?.let(::findSlider) }

    private fun findSlider(root: View): Slider? {
        var found: Slider? = null
        fun walk(node: View) {
            if (found != null) return
            if (node is Slider) { found = node; return }
            if (node is ViewGroup) for (index in 0 until node.childCount) walk(node.getChildAt(index))
        }
        walk(root)
        return found
    }

    // ---- host view facts ----

    private fun awaitHostView(layer: ViewGroup, id: Int): AppWidgetHostView =
        awaitValue("host view $id", diagnose = { widgetDiagnostics(id) }) {
            onMainValue {
                val session = requireNotNull(activeSession)
                val controller = session.controller
                val pending = listOf("operations", "refreshRequested", "rebuildRequested").any { name ->
                    val value = controller.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(controller)
                    value == true || (value is Int && value != 0)
                }
                if (pending || layer.isLayoutRequested) null else findHostViews(layer).firstOrNull {
                    it.appWidgetId == id && it.isAttachedToWindow && it.width > 0 && it.height > 0
                }
            }
        }

    private fun awaitFixtureText(view: AppWidgetHostView, expected: String): String =
        awaitValue("fixture text '$expected'", diagnose = { widgetDiagnostics(hostViewId(view), view) }) {
            fixtureTextOrNull(view)?.takeIf { it == expected }
        }

    private fun fixtureText(view: AppWidgetHostView): String =
        awaitValue("mounted fixture text", diagnose = { widgetDiagnostics(hostViewId(view), view) }) {
            fixtureTextOrNull(view)
        }

    private fun fixtureTextOrNull(view: AppWidgetHostView): String? =
        onMainValue {
            val id = io.github.androiddesktop.test.R.id.fixture_appwidget_text
            (view.findViewById(id) as? TextView)
                ?.takeIf { it.isAttachedToWindow }
                ?.text
                ?.toString()
                ?.takeIf { it.isNotEmpty() }
        }

    private fun findInHost(view: AppWidgetHostView, id: Int): View? =
        onMainValue { view.findViewById(id) }

    private fun hostIds(host: AppWidgetHost): Set<Int> =
        onMainValue { host.appWidgetIds.toSet() }

    private fun hostViewId(view: AppWidgetHostView): Int =
        onMainValue { view.appWidgetId }

    private fun hostViews(layer: ViewGroup): List<AppWidgetHostView> =
        onMainValue { findHostViews(layer) }

    private fun findHostViews(layer: ViewGroup): List<AppWidgetHostView> {
        val found = ArrayList<AppWidgetHostView>()
        fun walk(node: View) {
            if (node is AppWidgetHostView) found.add(node)
            if (node is ViewGroup) for (index in 0 until node.childCount) walk(node.getChildAt(index))
        }
        walk(layer)
        return found
    }

    private fun widgetDiagnostics(id: Int, cachedView: AppWidgetHostView? = null): String {
        val session = requireNotNull(activeSession)
        val views = onMainValue {
            fun describe(view: AppWidgetHostView): String {
                val textView = view.findViewById(io.github.androiddesktop.test.R.id.fixture_appwidget_text) as? TextView
                val text = textView?.text?.toString()
                val density = view.context.resources.displayMetrics.density
                val contentWidth = view.width - view.paddingLeft - view.paddingRight
                val contentHeight = view.height - view.paddingTop - view.paddingBottom
                val tree = if (view.appWidgetId == id) " tree=${hostTreeDiagnostics(view)}" else ""
                return "id=${view.appWidgetId} attached=${view.isAttachedToWindow} " +
                    "sizePx=${view.width}x${view.height} contentPx=${contentWidth}x${contentHeight} " +
                    "contentDp=${(contentWidth / density).roundToInt()}x${(contentHeight / density).roundToInt()} " +
                    "density=$density text=$text textAttached=${textView?.isAttachedToWindow}$tree"
            }
            val mounted = findHostViews(session.layer).joinToString(prefix = "[", postfix = "]") { describe(it) }
            "mounted=$mounted cached=${cachedView?.let(::describe) ?: "<none>"}"
        }
        val options = session.manager().getAppWidgetOptions(id)
        return "widgetId=$id $views " +
            "configureEvidence=${configureEvidence ?: "<none>"} configureId=${configureWidgetId ?: "<none>"} " +
            "options min=${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)}x" +
            "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)} " +
            "max=${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)}x" +
            "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)}"
    }

    private fun hostTreeDiagnostics(root: View): String {
        val nodes = ArrayList<String>()
        fun walk(view: View, depth: Int) {
            if (nodes.size >= MAX_HOST_DIAGNOSTIC_NODES) return
            val resourceId = if (view.id == View.NO_ID) {
                "none"
            } else {
                val name = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
                "0x${view.id.toString(16)}" + name?.let { "($it)" }.orEmpty()
            }
            val text = if (view is TextView) view.text.toString().replace('\n', ' ') else ""
            val description = view.contentDescription?.toString()?.replace('\n', ' ').orEmpty()
            nodes.add(
                "d=$depth class=${view.javaClass.simpleName} id=$resourceId " +
                    "text=${text.take(MAX_DIAGNOSTIC_FIELD_CHARS)} " +
                    "desc=${description.take(MAX_DIAGNOSTIC_FIELD_CHARS)} " +
                    "attached=${view.isAttachedToWindow} shown=${view.isShown} size=${view.width}x${view.height}",
            )
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index), depth + 1)
                    if (nodes.size >= MAX_HOST_DIAGNOSTIC_NODES) return
                }
            }
        }
        walk(root, 0)
        return nodes.joinToString(prefix = "[", postfix = "]")
    }

    private fun awaitOptionsMatchHostView(
        session: DesktopSession,
        id: Int,
        view: AppWidgetHostView,
    ) {
        awaitCondition("AppWidgetOptions follow host geometry", 12_000, diagnose = { widgetDiagnostics(id, view) }) {
            val geometry = onMainValue {
                floatArrayOf(
                    (view.width - view.paddingLeft - view.paddingRight).toFloat(),
                    (view.height - view.paddingTop - view.paddingBottom).toFloat(),
                    view.context.resources.displayMetrics.density,
                )
            }
            val expectedWidth = (geometry[0] / geometry[2]).roundToInt()
            val expectedHeight = (geometry[1] / geometry[2]).roundToInt()
            val options = session.manager().getAppWidgetOptions(id)
            val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            abs(width - expectedWidth) <= 2 && abs(height - expectedHeight) <= 2
        }
    }

    private fun assertHostInsideLayer(layer: ViewGroup, view: AppWidgetHostView) {
        val geometry = onMainValue {
            val layerLocation = IntArray(2).also(layer::getLocationOnScreen)
            val viewLocation = IntArray(2).also(view::getLocationOnScreen)
            intArrayOf(
                viewLocation[0] - layerLocation[0] - layer.paddingLeft,
                viewLocation[1] - layerLocation[1] - layer.paddingTop,
                layer.width - layer.paddingLeft - layer.paddingRight,
                layer.height - layer.paddingTop - layer.paddingBottom,
            )
        }
        val left = geometry[0]
        val top = geometry[1]
        val availableWidth = geometry[2]
        val availableHeight = geometry[3]
        assertTrue("HostView left=$left outside layer", left >= -2)
        assertTrue("HostView top=$top outside layer", top >= -2)
        assertTrue(
            "HostView right=${left + view.width} exceeds $availableWidth",
            left + view.width <= availableWidth + 2,
        )
        assertTrue(
            "HostView bottom=${top + view.height} exceeds $availableHeight",
            top + view.height <= availableHeight + 2,
        )
    }

    private fun <T> onMainValue(read: () -> T): T {
        val reference = AtomicReference<T>()
        instrumentation.runOnMainSync { reference.set(read()) }
        return reference.get()
    }

    private fun <T : Any> awaitValue(
        what: String,
        timeoutMs: Long = 8_000,
        diagnose: (() -> String)? = null,
        read: () -> T?,
    ): T {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            read()?.let { return it }
            SystemClock.sleep(40)
        }
        throw AssertionError("Timed out waiting for $what${diagnose?.invoke()?.let { "\n$it" } ?: ""}")
    }

    private fun awaitCondition(
        what: String,
        timeoutMs: Long = 8_000,
        diagnose: (() -> String)? = null,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(40)
        }
        throw AssertionError("Timed out waiting for $what${diagnose?.invoke()?.let { "\n$it" } ?: ""}")
    }

    // ---- reflection discovery of desktop-owned state ----

    private fun controller(activity: MainActivity): DesktopAppWidgetController {
        val field = activity.javaClass.declaredFields.firstOrNull { it.name == "desktopAppWidgetController" }
        assertNotNull("MainActivity must own the desktop app widget controller", field)
        val value = field!!.apply { isAccessible = true }.get(activity)
        assertNotNull("The controller must be initialized", value)
        return value as DesktopAppWidgetController
    }

    private fun appWidgetHost(controller: DesktopAppWidgetController): AppWidgetHost {
        val field = controller.javaClass.declaredFields.firstOrNull {
            AppWidgetHost::class.java.isAssignableFrom(it.type)
        }
        assertNotNull("The controller must own an AppWidgetHost", field)
        val value = field!!.apply { isAccessible = true }.get(controller)
        assertNotNull("The AppWidgetHost must be initialized", value)
        return value as AppWidgetHost
    }

    private fun widgetLayer(activity: MainActivity): ViewGroup {
        val field = activity.javaClass.declaredFields.firstOrNull { it.name == "desktopWidgetLayer" }
        assertNotNull("MainActivity must own the desktop widget layer", field)
        val value = field!!.apply { isAccessible = true }.get(activity)
        assertNotNull("desktopWidgetLayer must be initialized", value)
        return value as ViewGroup
    }

    private fun pendingWidgetId(controller: DesktopAppWidgetController): Int {
        val snapshotField = controller.javaClass.declaredFields.firstOrNull { it.name == "snapshot" } ?: return 0
        val snapshot = snapshotField.apply { isAccessible = true }.get(controller) ?: return 0
        val pending = snapshot.javaClass.declaredMethods
            .firstOrNull { it.name == "getPending" && it.parameterCount == 0 }
            ?.apply { isAccessible = true }
            ?.invoke(snapshot) ?: return 0
        val widget = pending.javaClass.declaredMethods
            .firstOrNull { it.name == "getWidget" && it.parameterCount == 0 }
            ?.apply { isAccessible = true }
            ?.invoke(pending) ?: return 0
        return widget.javaClass.declaredMethods
            .firstOrNull { it.name == "getId" && it.parameterCount == 0 }
            ?.apply { isAccessible = true }
            ?.invoke(widget) as? Int ?: 0
    }

    private fun applyDisplayProfile(activity: MainActivity, profile: GlobalUiScale.Profile) {
        val method = MainActivity::class.java.getDeclaredMethod(
            "applyUiDisplayProfile",
            GlobalUiScale.Profile::class.java,
        ).apply { isAccessible = true }
        instrumentation.runOnMainSync { method.invoke(activity, profile) }
    }

    private companion object {
        const val TAG = "DesktopAppWidgetTest"
        const val FIXTURE_LABEL = "Fixture Widget"
        const val OPTIONS_PREFIX = "组件选项："
        const val CONFIGURE_TITLE = "fixture-configure-title"
        const val CONFIGURE_COMPLETE = "fixture-configure-complete"
        const val CONFIGURE_CANCEL = "fixture-configure-cancel"
        const val BIND_SETTINGS_PACKAGE = "com.android.settings"
        const val ANDROID_POSITIVE_BUTTON_ID = "android:id/button1"
        const val MATERIAL_DIALOG_DESCRIPTION_PREFIX = "Material 3 弹窗："
        const val MAX_DIAGNOSTIC_NODES = 32
        const val MAX_DIAGNOSTIC_FIELD_CHARS = 80
        const val MAX_HOST_DIAGNOSTIC_NODES = 32

        val BIND_CREATE_LABELS = listOf("Create", "创建")
        val CONFIGURE_ID_PATTERN = Regex("id=(\\d+)")
        val RECONFIGURE_LABELS = listOf("重新配置", "reconfigure")
        val RESIZE_LABELS = listOf("调整大小", "resize")
        val APPLY_LABELS = listOf("应用", "apply", "确定", "完成", "done")
        val REMOVE_LABELS = listOf("移除组件", "remove widget", "remove")
        val CANCEL_PENDING_LABELS = listOf("取消添加", "cancel add")
    }
}
