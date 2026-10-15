package io.github.androiddesktop

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * 桌面分身的联合身份：应用条目现在显式记住 (packageName, userId)，
 * 同包不同用户在同一位置可以并存，而重命名/进出文件夹/换档/迁移都不会丢 userId。
 */
@RunWith(AndroidJUnit4::class)
class DesktopCloneItemStoreTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val currentUser = android.os.Process.myUid() / 100_000

    @Test
    fun samePackageAcrossUsersCoexistAtOneLocationWhileDuplicateIdentityIsRejected() {
        val profile = "clone-store-${UUID.randomUUID()}"
        try {
            val store = DesktopItemStore(context, profile)
            val pkg = "io.github.androiddesktop.clone.fixture"
            listOf(0, 12, 13).forEach { user ->
                store.addApp(DesktopApp("克隆应用 $user", pkg, "C", "", user), null, 36, 48)
            }
            val records = store.load()
            assertEquals(3, records.size)
            assertEquals(setOf(0, 12, 13), records.map { it.userId }.toSet())
            records.forEach { record ->
                assertEquals(pkg, record.packageName)
                assertEquals(36, record.x)
                assertEquals(48, record.y)
            }
            try {
                store.addApp(DesktopApp("重复", pkg, "C", "", 12), null, 36, 48)
                fail("Duplicate (package, userId) at the same location must be refused")
            } catch (expected: IllegalArgumentException) {
                assertNotNull(expected)
            }
            assertEquals(3, store.load().size)
        } finally {
            clear(profile)
        }
    }

    @Test
    fun renameFolderRoundTripAndStoreReloadKeepUserId() {
        val profile = "clone-store-${UUID.randomUUID()}"
        try {
            val store = DesktopItemStore(context, profile)
            val pkg = "io.github.androiddesktop.clone.fixture"
            val folderId = store.addFolder("克隆文件夹", 12, 12)
            store.addApp(DesktopApp("克隆应用", pkg, "C", "", 12), folderId, 0, 0)
            val id = store.load().single { it.kind == DesktopItemKind.App }.id
            assertEquals(12, store.load().single { it.id == id }.userId)
            store.rename(id, "改名后的克隆")
            store.moveToFolder(id, null)
            store.move(id, 220, 320)
            val reloaded = DesktopItemStore(context, profile).load().single { it.id == id }
            assertEquals(12, reloaded.userId)
            assertEquals("改名后的克隆", reloaded.title)
            assertNull(reloaded.parentFolderId)
            assertEquals(220, reloaded.x)
        } finally {
            clear(profile)
        }
    }

    @Test
    fun legacyItemsMigrateOnceToCurrentUserAndKeepFileRecords() {
        val profile = "clone-store-${UUID.randomUUID()}"
        try {
            val prefs = context.getSharedPreferences(
                if (profile == DesktopItemStore.PROFILE_MOBILE) DesktopItemStore.PREFS_NAME
                else "${DesktopItemStore.PREFS_NAME}.$profile",
                Context.MODE_PRIVATE,
            )
            val legacy = """[
                {"id":"legacy-app","kind":"App","title":"旧应用","package":"io.github.androiddesktop.legacy","x":10,"y":20},
                {"id":"legacy-file","kind":"File","title":"旧文件","filePath":"/sdcard/legacy-Ω#1?.txt","x":30,"y":40}
            ]""".trimIndent()
            prefs.edit().putString(DesktopItemStore.KEY_LEGACY_ITEMS, legacy).commit()
            val records = DesktopItemStore(context, profile).load()
            assertEquals(2, records.size)
            val app = records.single { it.id == "legacy-app" }
            val file = records.single { it.id == "legacy-file" }
            assertEquals(currentUser, app.userId)
            assertEquals("io.github.androiddesktop.legacy", app.packageName)
            assertEquals(10, app.x)
            assertEquals("/sdcard/legacy-Ω#1?.txt", file.filePath)
            assertEquals(30, file.x)
            assertFalse("Legacy key must be consumed by the single migration", prefs.contains(DesktopItemStore.KEY_LEGACY_ITEMS))
            assertTrue(prefs.getString(DesktopItemStore.KEY_ITEMS, null)?.contains("legacy-app") == true)
        } finally {
            clear(profile)
        }
    }

    @Test
    fun currentItemsWinOverAStaleLegacyKey() {
        val profile = "clone-store-${UUID.randomUUID()}"
        try {
            val prefs = context.getSharedPreferences("${DesktopItemStore.PREFS_NAME}.$profile", Context.MODE_PRIVATE)
            val current = """[{"id":"current-app","kind":"App","title":"当前应用","package":"io.github.androiddesktop.current","userId":12,"x":5,"y":6}]"""
            val stale = """[{"id":"stale-app","kind":"App","title":"陈旧应用","package":"io.github.androiddesktop.stale","x":1,"y":1}]"""
            prefs.edit().putString(DesktopItemStore.KEY_ITEMS, current)
                .putString(DesktopItemStore.KEY_LEGACY_ITEMS, stale).commit()
            val records = DesktopItemStore(context, profile).load()
            assertEquals(1, records.size)
            assertEquals("current-app", records.single().id)
            assertEquals(12, records.single().userId)
            assertFalse("Stale legacy key must not overwrite the live desktop", prefs.contains(DesktopItemStore.KEY_LEGACY_ITEMS))
            assertTrue(prefs.getString(DesktopItemStore.KEY_ITEMS, null)?.contains("current-app") == true)
        } finally {
            clear(profile)
        }
    }

    @Test
    fun profilesStayIsolated() {
        val profileA = "clone-store-a-${UUID.randomUUID()}"
        val profileB = "clone-store-b-${UUID.randomUUID()}"
        try {
            val store = DesktopItemStore(context, profileA)
            store.addApp(DesktopApp("A 应用", "io.github.androiddesktop.clone.a", "A", "", 12), null, 12, 12)
            val isolated = DesktopItemStore(context, profileB)
            assertTrue(isolated.load().isEmpty())
            isolated.addApp(DesktopApp("B 应用", "io.github.androiddesktop.clone.b", "B", "", 13), null, 24, 24)
            assertEquals("io.github.androiddesktop.clone.a", DesktopItemStore(context, profileA).load().single().packageName)
            assertEquals(12, DesktopItemStore(context, profileA).load().single().userId)
            assertEquals("io.github.androiddesktop.clone.b", DesktopItemStore(context, profileB).load().single().packageName)
            assertEquals(13, DesktopItemStore(context, profileB).load().single().userId)
        } finally {
            clear(profileA); clear(profileB)
        }
    }

    @Test
    fun corruptLegacyRecordKeepsLegacyKeyAndNeverWritesTheCurrentKey() {
        val profile = "clone-store-${UUID.randomUUID()}"
        try {
            val prefs = context.getSharedPreferences("${DesktopItemStore.PREFS_NAME}.$profile", Context.MODE_PRIVATE)
            val corrupt = """[{"kind":"App"}]"""
            prefs.edit().putString(DesktopItemStore.KEY_LEGACY_ITEMS, corrupt).commit()
            val failure = runCatching { DesktopItemStore(context, profile) }.exceptionOrNull()
            assertNotNull("A semantically invalid legacy record must fail the migration", failure)
            assertEquals(
                "Failed migration must leave the legacy key untouched",
                corrupt,
                prefs.getString(DesktopItemStore.KEY_LEGACY_ITEMS, null),
            )
            assertFalse(
                "Failed migration must not fabricate a current key",
                prefs.contains(DesktopItemStore.KEY_ITEMS),
            )
        } finally {
            clear(profile)
        }
    }

    private fun clear(profile: String) {
        val name = if (profile == DesktopItemStore.PROFILE_MOBILE) DesktopItemStore.PREFS_NAME
        else "${DesktopItemStore.PREFS_NAME}.$profile"
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
