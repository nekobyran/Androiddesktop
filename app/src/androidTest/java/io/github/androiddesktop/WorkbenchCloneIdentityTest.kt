package io.github.androiddesktop

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eightbitlab.com.blurview.BlurTarget
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * 领航工作台的联合身份（`package@userId`）。
 *
 * 覆盖三件事：
 * 1. 旧 `state`（裸包名）迁移一次成 `state_v2`：顺序与 selected 都带当前用户，再次构造不覆盖；
 * 2. 语义损坏的旧文档必须让迁移失败，旧键原样保留、新键不写入（避免 seed 用空状态盖掉旧数据）；
 * 3. 同包 user12/user13 在 rail 并存：各自点击后由真实虚拟显示启动，`taskStatus` 证明 display
 *    属于被选中的那个 Android 用户；释放后重建，选中身份仍落到真实 userB 会话上。
 */
@RunWith(AndroidJUnit4::class)
class WorkbenchCloneIdentityTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val currentUser: Int get() = android.os.Process.myUid() / 100_000

    /**
     * 只把工作台那一个 prefs 名换成本次用例的唯一名字，其余 Context 行为（主题、资源、包管理、
     * 真实 Activity）全部委托给宿主，保证虚拟显示仍走真实路径。
     */
    private class IsolatedPrefsContext(base: Context, private val isolatedName: String) : ContextWrapper(base) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            super.getSharedPreferences(if (name == WORKBENCH_PREFS) isolatedName else name, mode)
    }

    /**
     * 不经过 Activity 的迁移用例也要有 Material 主题：工作台会用 MaterialButton 建图标按钮，
     * application context 没有主题会直接抛 ThemeEnforcement 异常，所以套一层 AppTheme。
     */
    private fun migrationContext(name: String): Context =
        IsolatedPrefsContext(android.view.ContextThemeWrapper(context, R.style.AppTheme), name)

    private fun isolatedPrefs(): Pair<String, SharedPreferences> {
        val name = "workbench-test-${UUID.randomUUID()}"
        return name to context.getSharedPreferences(name, Context.MODE_PRIVATE)
    }

    private fun buildView(
        base: Context,
        apps: List<DesktopApp>,
        onSessionState: (DesktopApp, EmbeddedAppSurfaceView.State) -> Unit = { _, _ -> },
    ): VoyageWorkbenchView = VoyageWorkbenchView(
        context = base,
        blurTarget = BlurTarget(base),
        availableApps = { apps },
        resolveApp = { identity -> apps.firstOrNull { it.instanceKey == identity } },
        resolveIcon = { app -> DefaultAppIconDrawable(app.label, app.glyph, app.packageName) },
        privilegeChannel = { DesktopPrivilegeChannel.Auto },
        onSessionState = onSessionState,
        onOpenStateChanged = { },
    )

    @Test
    fun legacyWorkbenchStateMigratesOnceToTheCurrentUser() {
        val (name, prefs) = isolatedPrefs()
        var first: VoyageWorkbenchView? = null
        var second: VoyageWorkbenchView? = null
        try {
            val legacy = """{"apps":["com.example.one","com.example.two"],"selected":"com.example.two"}"""
            assertTrue(prefs.edit().putString(PREF_STATE_V1, legacy).commit())
            val apps = listOf(
                DesktopApp("One", "com.example.one", "O", "", currentUser),
                DesktopApp("Two", "com.example.two", "T", "", currentUser),
            )
            val base = migrationContext(name)
            first = onMain { buildView(base, apps) }

            val migrated = prefs.getString(PREF_STATE_V2, null)
            assertNotNull("旧 state 必须被迁移成 state_v2", migrated)
            val json = JSONObject(migrated!!)
            assertEquals(
                """["com.example.one@$currentUser","com.example.two@$currentUser"]""",
                json.getJSONArray("apps").toString(),
            )
            assertEquals("com.example.two@$currentUser", json.getString("selected"))
            assertFalse("迁移后旧键必须被消费", prefs.contains(PREF_STATE_V1))

            second = onMain { buildView(base, apps) }
            assertEquals("再次构造不得覆盖已迁移的状态", migrated, prefs.getString(PREF_STATE_V2, null))
            val slots = awaitRailSlots(requireNotNull(second), apps.map { it.label })
            assertEquals(2, slots.size)
            Log.i(
                TAG,
                "WORKBENCH_LEGACY_MIGRATION_OK apps=${json.getJSONArray("apps")} selected=${json.getString("selected")}",
            )
        } finally {
            first?.let(::disposeView)
            second?.let(::disposeView)
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun damagedLegacyWorkbenchDocumentFailsWithoutOverwritingTheLegacyKey() {
        val (name, prefs) = isolatedPrefs()
        try {
            val damaged = """{"apps":"com.example.one"}"""
            assertTrue(prefs.edit().putString(PREF_STATE_V1, damaged).commit())
            val base = migrationContext(name)
            val failure = onMain { runCatching { buildView(base, emptyList()) }.exceptionOrNull() }
            assertNotNull("语义损坏的旧文档必须让迁移失败", failure)
            assertTrue(
                "迁移失败必须抛出 IllegalArgumentException，实际 ${failure!!.javaClass.simpleName}",
                failure is IllegalArgumentException,
            )
            assertEquals("失败的迁移必须原样留下旧键", damaged, prefs.getString(PREF_STATE_V1, null))
            assertFalse("失败的迁移不得伪造 state_v2", prefs.contains(PREF_STATE_V2))
            Log.i(TAG, "WORKBENCH_DAMAGED_LEGACY_OK legacyKeyIntact=true stateV2Absent=true")
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun samePackageAcrossTwoUsersCoexistOnTheRailAndSurviveRecreation() {
        val args = InstrumentationRegistry.getArguments()
        val userA = requireNotNull(args.getString("profileUserA")).toInt()
        val userB = requireNotNull(args.getString("profileUserB")).toInt()
        val settingsPackage = "com.android.settings"
        val (name, prefs) = isolatedPrefs()
        var view: VoyageWorkbenchView? = null
        var rebuilt: VoyageWorkbenchView? = null
        try {
            val apps = listOf(
                DesktopApp("Settings $userA", settingsPackage, "S", "", userA),
                DesktopApp("Settings $userB", settingsPackage, "S", "", userB),
            )
            val client = PrivilegedCoreClient(context)
            assertTrue(
                "统一测试前必须已有一个可用的特权 CORE：${client.ping(1_500).response}",
                client.ping(1_500).success,
            )
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var activityRef: MainActivity? = null
                scenario.onActivity { activityRef = it }
                val base = IsolatedPrefsContext(requireNotNull(activityRef), name)
                val states = ConcurrentHashMap<Int, EmbeddedAppSurfaceView.State>()

                scenario.onActivity { activity ->
                    val container = FrameLayout(activity)
                    val created = buildView(base, apps) { app, state -> states[app.userId] = state }
                    view = created
                    container.addView(created, FrameLayout.LayoutParams(-1, -1))
                    activity.setContentView(container)
                }
                val workbench = requireNotNull(view)
                onMain { workbench.open() }
                val slots = awaitRailSlots(workbench, apps.map { it.label })

                clickRailSlot(workbench, slots.getValue("Settings $userA"))
                val stateA = awaitLaunchedState(states, userA, "user $userA 会话")
                val displayA = requireNotNull(stateA.displayId)
                assertTrue(
                    "display=$displayA 必须属于 user $userA：${client.taskStatus(displayA, settingsPackage, userA).response}",
                    client.taskStatus(displayA, settingsPackage, userA).success,
                )
                assertFalse(
                    "display=$displayA 不得属于其他用户：${client.taskStatus(displayA, settingsPackage, userB).response}",
                    client.taskStatus(displayA, settingsPackage, userB).success,
                )
                assertFalse(
                    "display=$displayA 不得回落到 user 0：${client.taskStatus(displayA, settingsPackage, 0).response}",
                    client.taskStatus(displayA, settingsPackage, 0).success,
                )

                clickRailSlot(workbench, slots.getValue("Settings $userB"))
                val stateB = awaitLaunchedState(states, userB, "user $userB 会话")
                val displayB = requireNotNull(stateB.displayId)
                assertTrue(
                    "display=$displayB 必须属于 user $userB：${client.taskStatus(displayB, settingsPackage, userB).response}",
                    client.taskStatus(displayB, settingsPackage, userB).success,
                )
                assertFalse(
                    "display=$displayB 不得属于 user $userA：${client.taskStatus(displayB, settingsPackage, userA).response}",
                    client.taskStatus(displayB, settingsPackage, userA).success,
                )

                val persisted = JSONObject(requireNotNull(prefs.getString(PREF_STATE_V2, null)))
                assertEquals(
                    """["$settingsPackage@$userA","$settingsPackage@$userB"]""",
                    persisted.getJSONArray("apps").toString(),
                )
                assertEquals("$settingsPackage@$userB", persisted.getString("selected"))

                // 显式释放活动会话，再整体重建，确认选中的联合身份仍指向真实 userB 显示。
                val rebuiltStates = ConcurrentHashMap<Int, EmbeddedAppSurfaceView.State>()
                scenario.onActivity { activity ->
                    val previous = requireNotNull(view)
                    previous.release()
                    (previous.parent as? ViewGroup)?.removeView(previous)
                    val container = FrameLayout(activity)
                    val created = buildView(base, apps) { app, state -> rebuiltStates[app.userId] = state }
                    rebuilt = created
                    container.addView(created, FrameLayout.LayoutParams(-1, -1))
                    activity.setContentView(container)
                    created.open()
                }
                view = null
                val recreated = requireNotNull(rebuilt)
                val rebuiltSlots = awaitRailSlots(recreated, apps.map { it.label })
                assertEquals(2, rebuiltSlots.size)
                val rebuiltStateB = awaitLaunchedState(rebuiltStates, userB, "重建后的 user $userB 会话")
                val rebuiltDisplayB = requireNotNull(rebuiltStateB.displayId)
                assertTrue(
                    "重建后 display=$rebuiltDisplayB 必须是真实 user $userB 会话：" +
                        client.taskStatus(rebuiltDisplayB, settingsPackage, userB).response,
                    client.taskStatus(rebuiltDisplayB, settingsPackage, userB).success,
                )
                assertFalse(
                    "重建后 display=$rebuiltDisplayB 不得回落到其他用户：" +
                        client.taskStatus(rebuiltDisplayB, settingsPackage, userA).response,
                    client.taskStatus(rebuiltDisplayB, settingsPackage, userA).success,
                )
                assertFalse(
                    "重建后 display=$rebuiltDisplayB 不得回落到 user 0：" +
                        client.taskStatus(rebuiltDisplayB, settingsPackage, 0).response,
                    client.taskStatus(rebuiltDisplayB, settingsPackage, 0).success,
                )

                val afterRebuild = JSONObject(requireNotNull(prefs.getString(PREF_STATE_V2, null)))
                assertEquals(
                    "重建后两个联合身份必须都还在",
                    """["$settingsPackage@$userA","$settingsPackage@$userB"]""",
                    afterRebuild.getJSONArray("apps").toString(),
                )
                assertEquals("$settingsPackage@$userB", afterRebuild.getString("selected"))
                Log.i(
                    TAG,
                    "WORKBENCH_CLONE_IDENTITY_OK userA=$userA displayA=$displayA userB=$userB displayB=$displayB " +
                        "rebuiltDisplayB=$rebuiltDisplayB identities=${afterRebuild.getJSONArray("apps")} " +
                        "selected=${afterRebuild.getString("selected")}",
                )
            }
        } finally {
            view?.let(::disposeView)
            rebuilt?.let(::disposeView)
            prefs.edit().clear().commit()
        }
    }

    private fun clickableRailSlots(view: VoyageWorkbenchView, labels: List<String>): Map<String, View> {
        val found = LinkedHashMap<String, View>()
        collect(view) { candidate ->
            val description = candidate.contentDescription?.toString()
            if (candidate.isClickable && description != null && description in labels && !found.containsKey(description)) {
                found[description] = candidate
            }
        }
        return found
    }

    private fun awaitRailSlots(view: VoyageWorkbenchView, labels: List<String>): Map<String, View> {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val slots = onMain { clickableRailSlots(view, labels) }
            if (slots.size == labels.size) return slots
            Thread.sleep(60L)
        }
        fail("工作台 rail 未渲染出全部联合身份：$labels")
        error("unreachable")
    }

    private fun clickRailSlot(view: VoyageWorkbenchView, slot: View) {
        assertTrue("rail 槽位必须可点击：${slot.contentDescription}", onMain { slot.performClick() })
    }

    private fun awaitLaunchedState(
        states: ConcurrentHashMap<Int, EmbeddedAppSurfaceView.State>,
        userId: Int,
        stage: String,
    ): EmbeddedAppSurfaceView.State {
        val deadline = SystemClock.uptimeMillis() + 30_000L
        var last: EmbeddedAppSurfaceView.State? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val state = states[userId]
            if (state != null) {
                last = state
                if (state.terminalFailure) fail("$stage 终态失败：${state.message}")
                if (state.launched && state.displayId != null) return state
            }
            Thread.sleep(90L)
        }
        fail("$stage 未进入 launched：$last")
        error("unreachable")
    }

    private fun disposeView(view: VoyageWorkbenchView) {
        onMain {
            view.release()
            (view.parent as? ViewGroup)?.removeView(view)
        }
    }

    private fun collect(root: View, visit: (View) -> Unit) {
        visit(root)
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) collect(root.getChildAt(index), visit)
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private companion object {
        const val TAG = "AndroiddesktopWorkbenchTest"
        const val WORKBENCH_PREFS = "androiddesktop.workbench.v1"
        const val PREF_STATE_V2 = "state_v2"
        const val PREF_STATE_V1 = "state"
    }
}
