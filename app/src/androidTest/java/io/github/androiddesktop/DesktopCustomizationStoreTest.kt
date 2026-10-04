package io.github.androiddesktop

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 设置项的持久化契约：`DesktopCustomization` 里每个字段都必须能被 `save` 写回、被 `load` 读回。
 *
 * 这里守护的是一次真实回归——`finderCornerRadiusDp`（顶栏卡片圆角）曾经只在 `load` 里出现，
 * `save` 从来没有写过它，用户每次改完重进应用就会看到它变回默认值。
 */
@RunWith(AndroidJUnit4::class)
class DesktopCustomizationStoreTest {

    @Test
    fun finderCornerRadiusSurvivesSaveAndReload() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val target = if (original.finderCornerRadiusDp == 30) 12 else 30
        try {
            store.save(original.copy(finderCornerRadiusDp = target))

            val reloaded = DesktopCustomizationStore(context).load()

            assertEquals(target, reloaded.finderCornerRadiusDp)
        } finally {
            store.save(original)
        }
    }

    @Test
    fun savingWhatWasLoadedDoesNotDrift() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        try {
            store.save(original)

            assertEquals(original, DesktopCustomizationStore(context).load())
        } finally {
            store.save(original)
        }
    }
}
