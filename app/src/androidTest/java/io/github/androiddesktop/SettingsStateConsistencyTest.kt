package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.content.res.Configuration
import com.google.android.material.button.MaterialButton
import com.google.android.material.R as M3
import android.view.View
import android.view.MotionEvent
import android.view.KeyEvent
import android.graphics.Rect
import android.view.ViewGroup
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real DesktopSettingsPanel callbacks must merge against the store's latest snapshot.
 *
 * A settings panel is long-lived, so another settings window can commit a different
 * customization while this panel still holds an older state. Driving the actual controls
 * catches both a stale `state.transform()` whole-record overwrite and DPI/font callbacks
 * that carry the panel's old display mode.
 */
@RunWith(AndroidJUnit4::class)
class SettingsStateConsistencyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = DesktopCustomizationStore(context)
    private val uiPreferences = context.getSharedPreferences("androiddesktop_ui", Context.MODE_PRIVATE)
    private lateinit var originalCustomization: DesktopCustomization
    private lateinit var originalUiPreferences: Map<String, *>
    private lateinit var themedContext: Context

    private val noDialogs = object : DesktopMaterialDialogHost {
        override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle =
            throw UnsupportedOperationException("settings state tests do not open dialogs")
    }

    @Test
    fun preferenceSurfaceFrames() {
        val config = android.content.res.Configuration(context.resources.configuration).apply { densityDpi = 160 }
        val unit = context.createConfigurationContext(config)
        val image = android.graphics.Bitmap.createBitmap(128, 64, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(image)
        val pixels = java.nio.ByteBuffer.allocate(image.byteCount)
        val bytes = java.io.ByteArrayOutputStream()
        instrumentation.runOnMainSync {
            val out = java.io.DataOutputStream(bytes)
            out.writeBytes("ROW1")
            out.writeInt(Material3Tokens.SurfaceContainer)
            out.writeInt(Material3Tokens.OnSurface)
            for (hz in listOf(60, 90, 120)) {
                val surface = SettingsRowSurface(unit, Material3Tokens.OnSurface)
                surface.drawable.setBounds(0, 0, 128, 64)
                surface.style(PanelAppearance(), false, false, false)
                surface.style(PanelAppearance(), true, true, true)
                surface.interact(true, false, true, false, true)
                val corners = requireNotNull(surface.corners)
                val hover = requireNotNull(surface.effects)
                assertEquals(500L, corners.duration)
                assertEquals(150L, hover.duration)
                var pressing = false
                var releasing = false
                for (frame in 0..hz / 2) {
                    val ms = (frame * 1000L + hz / 2) / hz
                    corners.currentPlayTime = ms
                    if (!pressing && ms >= 150) {
                        hover.currentPlayTime = 150
                        surface.interact(true, true, true, false, true)
                        pressing = true
                    }
                    if (!releasing && ms >= 300) {
                        requireNotNull(surface.effects).currentPlayTime = 150
                        surface.interact(true, false, false, false, true)
                        releasing = true
                    }
                    val local = ms - if (releasing) 300 else if (pressing) 150 else 0
                    requireNotNull(surface.effects).currentPlayTime = minOf(150, local)
                    image.eraseColor(0)
                    surface.drawable.draw(canvas)
                    pixels.rewind()
                    image.copyPixelsToBuffer(pixels)
                    val shape = surface.drawable.getDrawable(0) as android.graphics.drawable.GradientDrawable
                    out.writeInt(ms.toInt())
                    out.writeFloat(requireNotNull(shape.cornerRadii)[0])
                    out.writeInt(surface.stateAlpha)
                    out.write(pixels.array())
                }
                surface.finish()
                surface.interact(true, false, true, false, false)
                assertEquals(20, surface.stateAlpha)
                surface.interact(false, true, true, true, false)
                assertEquals(0, surface.stateAlpha)
            }
        }
        java.util.zip.GZIPOutputStream(context.openFileOutput("rows-coverage.bin.gz", 0)).use(bytes::writeTo)
    }

    @Test
    fun lockStyleAndFrames() {
        assertEquals(DesktopLockStyle.Default, DesktopLockStyle.fromKey(null))
        assertEquals(DesktopLockStyle.Default, DesktopLockStyle.fromKey("unknown"))
        for (style in DesktopLockStyle.entries) {
            store.save(originalCustomization.copy(lockStyle = style))
            assertEquals(style, DesktopCustomizationStore(context).load().lockStyle)
        }
        val motion = SettingsCurves.load(context).lock
        java.io.DataOutputStream(context.openFileOutput("lock149.bin", Context.MODE_PRIVATE)).use { output ->
            for ((width, height) in listOf(1200f to 540f, 1920f to 1080f, 2560f to 1440f, 390f to 844f)) {
                output.writeFloat(LockMotion.scale(width, height))
                output.writeFloat(LockMotion.clockSize(width, height))
            }
            with(motion) {
                for (hz in listOf(60, 90, 120)) {
                    for (index in 0..(hz * 1200 + 999) / 1000) {
                        val ms = minOf(1200L, (1000L * index + hz / 2) / hz)
                        val frame = enter(ms)
                        val exit = exit(ms)
                        listOf(reveal.at(ms), fadeOut.at(ms), clockTravel.at(ms), authTravel.at(ms),
                            clockFade.at(ms), authFade.at(ms), frame.blur, frame.scale, frame.angle,
                            frame.progress, frame.iconAngle, frame.iconAlpha, frame.contentAlpha,
                            frame.contentScale, exit.blur, exit.progress, exit.iconAngle, exit.iconAlpha,
                            exit.contentAlpha, exit.contentScale, exit.opacity).forEach(output::writeDouble)
                    }
                }
            }
        }
    }

    @Test
    fun searchableFontGeometry() {
        java.io.DataOutputStream(context.openFileOutput("font-menu147.bin", Context.MODE_PRIVATE)).use { out ->
            for (density in 1..3) for (top in listOf(20, 265, 266, 267, 470)) {
                for (width in listOf(112, 203, 278)) for (count in listOf(0, 1, 2, 8)) {
                    val rect = DesktopDropdown.menuBounds(
                        Rect(0, 0, 960*density, 540*density),
                        Rect(768*density, top*density, 928*density, (top+36)*density),
                        (width*density).toFloat(), count, density.toFloat(), true,
                    )
                    for (component in listOf(rect.left, rect.top, rect.width(), rect.height())) {
                        out.writeInt(component)
                    }
                }
            }
        }
    }

    @Test
    @Suppress("RestrictedApi")
    fun themeSchemeSelection() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30)
        val seed = 0xff6750a4.toInt()
        val choices = DesktopColorScheme.entries
        assertEquals(listOf("scheme-tonal-spot",
            "scheme-vibrant",
            "scheme-content",
            "scheme-expressive",
            "scheme-fidelity",
            "scheme-fruit-salad",
            "scheme-monochrome",
            "scheme-neutral",
            "scheme-rainbow"), choices.map { it.id })
        assertEquals(DesktopColorScheme.Content, DesktopColorScheme.fromId(null))
        for (dark in listOf(false, true)) {
            val palettes = choices.map { choice ->
                val actual = choice.palette(seed, dark, 0.0)
                assertEquals(choice.id.removePrefix("scheme-").replace('-', '_'), actual.variant.name.lowercase())
                listOf(actual.primary, actual.secondary, actual.tertiary, actual.surface)
            }
            assertEquals(9, palettes.distinct().size)
        }
        store.save(originalCustomization.copy(colorSource = DesktopColorSource.Custom, customColorSeedArgb = seed,
            colorScheme = DesktopColorScheme.Content))
        onMain {
            val chinese = Configuration(context.resources.configuration).apply {
                setLocale(java.util.Locale.SIMPLIFIED_CHINESE)
            }
            themedContext = ContextThemeWrapper(context.createConfigurationContext(chinese), R.style.AppTheme)
            Material3Tokens.bind(themedContext)
            val settings = panel(mutableListOf())
            renderCategory(settings, "Appearance")
            val buttons = choices.map {
                requireNotNull(panelContentDescription(settings, themedContext.desktopText("配色方案") +
                    " · " + themedContext.desktopText(it.label)))
            }
            assertEquals(buttons[2], buttons.single { it.isSelected })
            val strip = buttons.first().parent as ViewGroup
            val group = strip.parent.parent as ViewGroup
            val density = settings.resources.displayMetrics.density
            val row = group.parent as PreferenceRow
            val page = row.parent as ViewGroup
            val extract = page.getChildAt(page.indexOfChild(row) - 1) as PreferenceRow
            page.layoutDirection = View.LAYOUT_DIRECTION_LTR
            page.measure(View.MeasureSpec.makeMeasureSpec((720 * density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            page.layout(0, 0, page.measuredWidth, page.measuredHeight)
            assertEquals(5, strip.childCount)
            assertEquals(4, (buttons.last().parent as ViewGroup).childCount)
            assertEquals((84 * density).toInt(), group.height)
            for (button in buttons) {
                val label = button as android.widget.TextView
                assertEquals(label.text.toString(), 0, label.layout.getEllipsisCount(0))
            }
            val bmp = Bitmap.createBitmap(row.width, row.bottom - extract.top, Bitmap.Config.ARGB_8888)
            page.draw(Canvas(bmp).apply { translate(-row.left.toFloat(), -extract.top.toFloat()) })
            context.openFileOutput("theme186.png", 0).use {
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            val action = extract.getChildAt(2) as MaterialButton
            val icon = requireNotNull(action.compoundDrawablesRelative[0]) { "missing colorize icon" }
            assertEquals((18 * density).toInt(), icon.bounds.width())
            assertTrue("colorize drawable not resolved", action.compoundPaddingLeft >= action.paddingLeft + icon.bounds.width())
            val title = (extract.getChildAt(1) as ViewGroup).getChildAt(0) as android.widget.TextView
            assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(
                title.currentTextColor, Material3Tokens.SurfaceContainer) >= 4.5)
            for ((i, button) in buttons.withIndex()) {
                button.performClick()
                assertEquals(button, buttons.single { it.isSelected })
                assertEquals(choices[i], store.load().colorScheme)
            }
        }
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val before = prefs.all["onboarding_complete_v1"] as Boolean?
        try {
            assertTrue(prefs.edit().putBoolean("onboarding_complete_v1", true).commit())
            androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    val dark = it.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                    val expected = DesktopColorScheme.Rainbow.palette(seed, dark, 0.0)
                    val primary = com.google.android.material.color.MaterialColors.getColor(it, androidx.appcompat.R.attr.colorPrimary, 0)
                    assertEquals(expected.primary, primary)
                    assertEquals(expected.surface, Material3Tokens.Surface)
                }
            }
        } finally {
            val edit = prefs.edit()
            if (before == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", before)
            assertTrue(edit.commit())
        }
    }

    @Test
    fun themeFontRolesAndReset() {
        val defaults = DesktopFonts()
        store.save(originalCustomization.copy(fonts = defaults))
        onMain {
            DesktopTypography.configure(defaults)
            try {
                val settings = panel(mutableListOf())
                renderCategory(settings, "Appearance")
                val labels = DesktopFontRole.entries.associateWith { role ->
                    android.widget.TextView(themedContext).apply {
                        text = "界面 · 09:45"
                        DesktopTypography.bind(this, role)
                    }
                }
                val originals = labels.mapValues { it.value.typeface }
                for (role in DesktopFontRole.entries) {
                    val previous = store.load().fonts
                    selectChoice(settings, role.label, DesktopTypography.options.indexOf("Android Serif"))
                    val updated = store.load().fonts
                    assertEquals(previous.change(role, "Android Serif"), updated)
                    DesktopTypography.configure(updated)
                    for ((r, label) in labels) {
                        assertEquals(r == role, originals[r] != label.typeface)
                        assertTrue(label.paint.measureText(label.text.toString()) > 0)
                    }
                    val controls = arrayListOf<View>()
                    settings.findViewsWithText(controls, "恢复默认值，${role.label}", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    assertTrue(controls.single().performClick())
                    assertEquals(defaults, store.load().fonts)
                    DesktopTypography.configure(defaults)
                    assertEquals(originals[role], labels.getValue(role).typeface)
                }
                selectChoice(settings, "字体微调", 2)
                selectChoice(settings, "界面字重", 1)
                val changed = store.load().fonts
                DesktopTypography.configure(changed)
                assertEquals(android.graphics.Paint.HINTING_OFF, labels.getValue(DesktopFontRole.Ui).paint.hinting)
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    assertEquals(500, labels.getValue(DesktopFontRole.Ui).typeface.weight)
                    assertEquals(400, labels.getValue(DesktopFontRole.Numeric).typeface.weight)
                }
                val deviceFont = DesktopTypography.options.firstOrNull { it !in DesktopTypography.builtIns }
                if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(deviceFont != null)
                for (family in DesktopTypography.builtIns + listOfNotNull(deviceFont)) {
                    val paint = android.graphics.Paint().apply { typeface = DesktopTypography.face(context, family, 400) }
                    assertTrue(family, paint.hasGlyph("中") && paint.hasGlyph("9"))
                }
                val fields = DesktopFontRole.entries.map { defaults.family(it) } +
                    listOf(defaults.hinting, defaults.weight, changed.hinting, changed.weight)
                context.openFileOutput("font-roles147.bin", Context.MODE_PRIVATE).use {
                    it.write(fields.joinToString("\u0000").toByteArray(Charsets.UTF_8))
                }
            } finally {
                DesktopTypography.configure(originalCustomization.fonts)
            }
        }
    }

    @Test
    fun regionCoordinatesAndHardwareUnits() {
        val prefs = WeatherPreferences(context)
        val oldWeather = prefs.fahrenheit
        val oldHardware = prefs.hardwareFahrenheit
        assertEquals("35.680000, 139.690000", WeatherPreferences.parseCoordinates("35.68，139.69").label)
        assertEquals("-90.000000, 180.000000", WeatherPreferences.parseCoordinates("-90 180").label)
        assertEquals("0.000000, 0.000000", WeatherPreferences.parseCoordinates("0.0000005 -0.0").label)
        assertEquals("51.509865, -0.118093", WeatherPreferences.parseCoordinates("51.5098655 -0.1180925").label)
        for (invalid in listOf("91,0", "0,-181", "0 NaN", "Infinity,0", "1 2 3", "")) {
            assertTrue(runCatching { WeatherPreferences.parseCoordinates(invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        try {
            prefs.fahrenheit = false
            prefs.hardwareFahrenheit = false
            onMain {
                val settings = panel(mutableListOf())
                renderCategory(settings, "Region")
                selectChoice(settings, "硬件温度单位", 1)
                assertEquals(String.format(java.util.Locale.getDefault(), "%.1f°F", 95.0), prefs.hardwareTemperature(35.0))
                assertEquals("35°C", prefs.temperature(35.0))
                selectChoice(settings, "天气温度单位", 1)
                selectChoice(settings, "硬件温度单位", 0)
                assertEquals(String.format(java.util.Locale.getDefault(), "%.1f°C", -5.0), prefs.hardwareTemperature(-5.0))
                assertEquals("95°F", prefs.temperature(35.0))
            }
        } finally {
            prefs.fahrenheit = oldWeather
            prefs.hardwareFahrenheit = oldHardware
        }
    }

    @Test
    fun weatherSceneAndAir() {
        val report = DesktopWeatherData.parse(WeatherCity("Tokyo", 35.68, 139.69), """
            {"current":{"time":"2026-12-21T05:15","temperature_2m":7,"apparent_temperature":6,
            "weather_code":1,"is_day":0,"relative_humidity_2m":58,"surface_pressure":1002,
            "wind_speed_10m":5,"wind_gusts_10m":28.8,"wind_direction_10m":359},
            "hourly":{"time":["2026-12-21T04:00","2026-12-21T05:00"],"visibility":[500,16000]}}
        """.trimIndent())
        assertEquals(16000.0, report.visibilityMeters)
        assertEquals("北", WeatherDetails.direction(report.windDirection!!))
        assertEquals(WeatherScene("overcast", true, true), WeatherScene.from(report))
        assertEquals(66L, WeatherScene.from(report.copy(gustKmh = 28.79)).interval)
        val air = DesktopWeatherData.parseAir("""{"current":{"time":"2026-12-21T05:00",
            "us_aqi":79,"pm2_5":null,"nitrogen_dioxide":25,"ozone":49,"pm10":12}}""")
        assertEquals(50, WeatherDetails.index(air))
        assertEquals(null, WeatherDetails.index(WeatherAir("", 90, null, null, null)))
        java.io.DataOutputStream(context.openFileOutput("weather143.bin", Context.MODE_PRIVATE)).use { out ->
            for (value in 0..2100) {
                val n = value * .5
                val empty = WeatherAir("", null, null, null, null)
                for (single in listOf(empty.copy(ozone=n), empty.copy(no2=n), empty.copy(pm10=n), empty.copy(pm25=n))) {
                    val index = WeatherDetails.index(single)!!
                    out.writeInt(index)
                    out.writeInt(WeatherDetails.color(index))
                }
            }
            for (code in listOf(0, 2, 3, 61, 71, 95)) for (day in listOf(true, false)) {
                val scene = WeatherScene.from(report.copy(code=code, isDay=day, gustKmh=null))
                scene.colors().forEach { out.writeInt(it) }
                out.writeInt(scene.interval.toInt())
            }
        }
        assertEquals(listOf("浓雾","能见度低","轻霾","能见度良好","清晰","非常清晰"),
            listOf(999,1000,3000,6000,10000,16000).map { WeatherDetails.visibility(it.toDouble()) })
    }

    @Before
    fun preserveState() {
        originalCustomization = store.load()
        originalUiPreferences = uiPreferences.all.toMap()
        themedContext = ContextThemeWrapper(context, R.style.AppTheme)
    }

    @After
    fun restoreState() {
        store.save(originalCustomization)
        val edit = uiPreferences.edit().clear()
        for ((key, value) in originalUiPreferences) {
            when (value) {
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is String -> edit.putString(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        assertTrue(edit.commit())
    }

    @Test
    fun weatherUsesCityTimeAndRejectsMissingReadings() {
        val city = WeatherCity("Tokyo", 35.68, 139.69)
        val json = """
            {
              "current":{"time":"2026-12-21T13:45","temperature_2m":7.5,"apparent_temperature":5,
                         "weather_code":3,"surface_pressure":977.8,"relative_humidity_2m":50,"wind_speed_10m":36},
              "hourly":{"time":["2026-12-21T00:00","2026-12-21T13:00","2026-12-21T14:00"],
                        "temperature_2m":[1,7.5,8],"weather_code":[0,3,61],"precipitation_probability":[0,null,80]},
              "daily":{"time":["2026-12-21"],"temperature_2m_min":[1],"temperature_2m_max":[9],"weather_code":[3]}
            }
        """.trimIndent()
        val report = DesktopWeatherData.parse(city, json)
        assertEquals(listOf("2026-12-21T13:00", "2026-12-21T14:00"), report.hours.map { it.time })
        assertEquals(null, report.hours.first().rainChance)
        assertEquals(80, report.hours.last().rainChance)
        assertEquals(977.8, report.pressure, 0.0)
        assertEquals(1, report.days.size)
        val incomplete = json.replace("977.8", "null")
        assertTrue(runCatching { DesktopWeatherData.parse(city, incomplete) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun hotCornerActionsAndWeatherPreferences() {
        val upstream = listOf(
            "disabled", "overview", "dashboard:info", "dashboard:drawer", "dashboard:weather",
            "quicksettings:settings", "quicksettings:network", "quicksettings:bluetooth",
            "quicksettings:audio", "quicksettings:microphone", "quicksettings:idle", "quicksettings:night",
        )
        assertTrue(upstream.joinToString("\n").toByteArray().contentEquals(
            CornerAction.entries.joinToString("\n") { it.key }.toByteArray()))
        assertEquals(DesktopCorner.TopLeft, desktopCornerAt(15.9f, 15.9f, 1280, 720, 16))
        assertEquals(null, desktopCornerAt(16f, 15f, 1280, 720, 16))
        assertEquals(DesktopCorner.TopRight, desktopCornerAt(1264f, 0f, 1280, 720, 16))
        assertEquals(DesktopCorner.BottomLeft, desktopCornerAt(0f, 704f, 1280, 720, 16))
        assertEquals(DesktopCorner.BottomRight, desktopCornerAt(1279f, 719f, 1280, 720, 16))
        assertEquals(null, desktopCornerAt(-1f, 0f, 1280, 720, 16))
        assertEquals(null, desktopCornerAt(1280f, 720f, 1280, 720, 16))
        for (actions in CornerAction.entries.chunked(4)) {
            val corners = DesktopCorner.entries.zip(actions).toMap()
            store.save(originalCustomization.copy(corners = corners))
            assertEquals(corners, store.load().corners)
        }
        val prefs = WeatherPreferences(context)
        val place = prefs.city
        val unit = prefs.wind
        val useF = prefs.fahrenheit
        try {
            val city = WeatherCity("東京", 35.6895, 139.69171)
            prefs.city = city
            assertEquals(city, WeatherPreferences(context).city)
            prefs.fahrenheit = true
            assertEquals("32°F", prefs.temperature(0.0))
            prefs.wind = WeatherPreferences.WindUnit.Ms
            assertEquals("10.0 m/s", prefs.wind.format(36.0))
            prefs.city = null
            assertEquals(null, WeatherPreferences(context).city)
        } finally {
            prefs.city = place
            prefs.wind = unit
            prefs.fahrenheit = useF
        }
    }

    @Test
    fun languagePickerPersistenceAndSearch() {
        val system = android.content.res.Resources.getSystem().configuration.locales[0]
        val original = originalCustomization.copy(interfaceLanguage = DesktopLanguage.Chinese)
        store.save(original)
        val changes = mutableListOf<DesktopCustomization>()
        onMain {
            themedContext = ContextThemeWrapper(GlobalUiScale.wrap(context), R.style.AppTheme)
            val chinese = panel(changes)
            assertEquals("zh_CN", themedContext.resources.configuration.locales[0].toString())
            selectChoice(chinese, "显示语言", 0)
            assertEquals(original.copy(interfaceLanguage = DesktopLanguage.English), store.load())
            themedContext = ContextThemeWrapper(GlobalUiScale.wrap(context), R.style.AppTheme)
            val english = panel(changes)
            assertEquals("en_US", themedContext.resources.configuration.locales[0].toString())
            assertEquals("Previous workspace", themedContext.getString(R.string.shortcut_action_workspace_up))
            assertEquals("Display language", themedContext.desktopText("显示语言"))
            val hit = SettingsSearch.find(themedContext, "interface language", DesktopDisplayMode.Desktop).first()
            assertEquals(DesktopSettingsPanel.Category.Region, hit.page)
            assertEquals("界面语言", hit.anchor)
            for (page in DesktopSettingsPanel.Category.entries) {
                assertTrue("English title for $page", themedContext.desktopText(page.label).none { it in '一'..'龥' })
                assertTrue("English description for $page", themedContext.desktopText(page.subtitle).none { it in '一'..'龥' })
            }
            renderCategory(english, "Region")
            selectChoice(english, "Interface language", 1)
            assertEquals(original, store.load())
            assertEquals(system, android.content.res.Resources.getSystem().configuration.locales[0])
        }
    }

    @Test
    fun superKeySelectionAndGeometry() {
        val shortcut = DesktopShortcut(KeyEvent.KEYCODE_SLASH, shift = true, meta = true)
        val packed = shortcut.packed()
        assertEquals("Shift+Super+/", shortcut.displayLabel(SuperKeyStyle.Text))
        assertEquals("Shift+⌘+/", shortcut.displayLabel(SuperKeyStyle.Command))
        assertEquals(listOf("Shift", "Meta", "/"), shortcut.keycaps())
        val event = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SLASH, 0,
            KeyEvent.META_SHIFT_ON or KeyEvent.META_META_ON)
        java.io.DataOutputStream(context.openFileOutput("keycaps153.bin", Context.MODE_PRIVATE)).use { out ->
            instrumentation.runOnMainSync {
                for (dpi in listOf(160, 240, 320)) {
                    val configuration = android.content.res.Configuration(context.resources.configuration).apply {
                        densityDpi = dpi
                        fontScale = 1f
                    }
                    val themed = ContextThemeWrapper(context.createConfigurationContext(configuration), R.style.AppTheme)
                    val choices = SuperKeyChoices(themed, SuperKeyStyle.Text) { style ->
                        store.save(store.load().copy(superKeyStyle = style))
                    }
                    assertTrue(choices.getChildAt(0).isSelected)
                    for (width in listOf(120, 175, 176, 300)) {
                        val size = Math.round(width * dpi / 160f)
                        choices.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                        choices.layout(0, 0, size, choices.measuredHeight)
                        for (i in 0..1) {
                            val button = choices.getChildAt(i) as ViewGroup
                            val key = button.getChildAt(0)
                            for (item in listOf(button, key)) {
                                out.writeInt(item.left)
                                out.writeInt(item.top)
                                out.writeInt(item.width)
                                out.writeInt(item.height)
                            }
                        }
                    }
                    choices.getChildAt(1).performClick()
                    assertTrue(choices.getChildAt(1).isSelected && !choices.getChildAt(0).isSelected)
                    assertEquals(SuperKeyStyle.Command, store.load().superKeyStyle)
                    assertEquals(packed, shortcut.packed())
                    assertTrue(shortcut.matches(event))
                    choices.getChildAt(0).performClick()
                    assertEquals(SuperKeyStyle.Text, store.load().superKeyStyle)
                }
            }
        }
    }

    @Test
    fun shortcutMapLayoutAndDefaults() {
        val bindings = DesktopShortcutStore(context).load()
        assertEquals(70, DesktopShortcutAction.ShortcutMap.ordinal)
        assertEquals(DesktopShortcut(KeyEvent.KEYCODE_SLASH, shift = true, meta = true),
            DesktopShortcutStore(context).defaultFor(DesktopShortcutAction.ShortcutMap))
        assertEquals(listOf("Shift", "Meta", "/"), bindings.getValue(DesktopShortcutAction.ShortcutMap).keycaps())
        assertEquals(listOf("Ctrl", "+"), DesktopShortcut(KeyEvent.KEYCODE_PLUS, ctrl = true).keycaps())
        val rows = StringBuilder("height,column,heading,y,action\n")
        for (height in listOf(120, 188, 364, 508, 776)) {
            val columns = DesktopShortcutMap.arrange(bindings.keys, height)
            val seen = mutableSetOf<DesktopShortcutAction>()
            columns.forEachIndexed { index, blocks ->
                assertTrue(blocks.isNotEmpty())
                var end = 0
                for (block in blocks) {
                    assertEquals(if (end == 0) 0 else end + 36, block.y)
                    val header = if (block.heading == null) 0 else 56
                    block.actions.forEachIndexed { i, action ->
                        assertTrue(seen.add(action))
                        val y = block.y + header + i * 58
                        rows.append("$height,$index,${if (i == 0) header else 0},$y,${action.ordinal}\n")
                        end = y + 58
                    }
                    assertTrue(end <= maxOf(120, height - 20))
                }
            }
            assertEquals(DesktopShortcutAction.entries.toSet(), seen)
        }
        context.openFileOutput("shortcut-layout.csv", Context.MODE_PRIVATE).use {
            it.write(rows.toString().toByteArray())
        }
    }

    @Test
    fun pairedControlsAndConfirmation() {
        val client = PrivilegedCoreClient(context)
        val invalid = "not-a-device"
        assertTrue(!client.forgetBondedBluetooth(invalid).success)
        assertTrue(!client.disconnectBondedBluetooth(invalid).success)
        assertTrue(CoreBluetoothConnection.forget(context, invalid).startsWith("ERR bluetooth-forget"))
        assertTrue(CoreBluetoothConnection.disconnect(context, invalid).startsWith("ERR bluetooth-disconnect"))
        onMain {
            val settings = panel(mutableListOf())
            val paired = PairedBluetooth(settings, {}, { _, _ -> error("unexpected request") })
            val device = "example"
            assertEquals(PairedAction.Connect, paired.action(device))
            paired.observe(device, android.content.Intent(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED))
            assertEquals(PairedAction.Disconnect, paired.action(device))
            assertEquals(PairedAction.Connect, paired.action("other"))
            paired.observe(device, android.content.Intent(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED))
            assertEquals(PairedAction.Connect, paired.action(device))
            val choices = mutableListOf<PairedAction>()
            lateinit var spec: DesktopMaterialDialogSpec
            val dialogs = object : DesktopMaterialDialogHost {
                override fun showDesktopMaterialDialog(value: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
                    spec = value
                    return DesktopMaterialDialogHandle()
                }
            }
            val density = themedContext.resources.displayMetrics.density
            fun dp(n: Int) = (density * n).toInt()
            val group = android.widget.LinearLayout(themedContext).apply {
                orientation = android.widget.LinearLayout.VERTICAL
            }
            fun row(name: String, kind: Int, connected: Boolean, busy: Boolean = false): PreferenceRow {
                val op = if (connected) PairedAction.Disconnect else PairedAction.Connect
                val view = settings.preferenceRow().pairedDevice(name, context.desktopText(if (connected) "已连接" else "已配对"),
                    kind, op, busy, dialogs) { choices.add(it) }
                view.first = group.childCount == 0
                view.setLast(busy)
                group.addView(view)
                return view
            }
            val audio = row("Studio headphones", 0x0418, true)
            val keys = row("Keyboard", 0x0540, false)
            val mouse = row("Travel mouse", 0x0580, false, true)
            fun layout(width: Int) {
                group.measure(View.MeasureSpec.makeMeasureSpec(dp(width), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                group.layout(0, 0, group.measuredWidth, group.measuredHeight)
            }
            layout(480)
            val image = Bitmap.createBitmap(group.width, group.height, Bitmap.Config.ARGB_8888)
            group.draw(Canvas(image))
            context.openFileOutput("paired179.png", Context.MODE_PRIVATE).use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            val more = audio.getChildAt(3)
            assertEquals(Material3Tokens.OnSurfaceVariant,
                image.getPixel(more.left + more.width / 2, more.top + more.height / 2))
            assertEquals(Material3Tokens.Primary, (audio.getChildAt(2) as MaterialButton).currentTextColor)
            layout(280)
            assertEquals(dp(34), audio.getChildAt(2).height)
            assertEquals(dp(34), audio.getChildAt(3).width)
            assertTrue(audio.getChildAt(1).width > 0)
            assertTrue(audio.getChildAt(3).right <= audio.width - dp(20))
            assertTrue(!mouse.getChildAt(2).isEnabled && !mouse.getChildAt(3).isEnabled)
            assertTrue(audio.getChildAt(2).performClick())
            assertTrue(keys.getChildAt(2).performClick())
            audio.confirmForgetDevice("Studio headphones", dialogs) { choices.add(it) }
            assertTrue(spec.title.contains("Studio headphones"))
            requireNotNull(spec.negativeAction).onClick(DesktopMaterialDialogHandle())
            assertEquals(listOf(PairedAction.Disconnect, PairedAction.Connect), choices)
            requireNotNull(spec.positiveAction).onClick(DesktopMaterialDialogHandle())
            assertEquals(PairedAction.Forget, choices.last())
        }
    }

    @Test
    fun accountWallpaperVideoAndGrid() {
        val file = java.io.File(context.filesDir, "sample179.mp4")
        VideoEditorFixture.create(file)
        val source = android.net.Uri.fromFile(file).toString()
        val web = android.net.Uri.fromFile(java.io.File(context.filesDir, "site.html")).toString()
        val ids = listOf(source, BUILT_IN_WALLPAPER_ID, web)
        val clicks = mutableListOf<String>()
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var grid: AccountWallpaperGrid
            scenario.onActivity { activity ->
                grid = AccountWallpaperGrid(activity, ids) { clicks.add(it) }
                activity.addContentView(grid, ViewGroup.LayoutParams((600 * grid.resources.displayMetrics.density).toInt(), -2))
            }
            fun card(i: Int) = grid.getChildAt(i) as com.google.android.material.card.MaterialCardView
            fun thumb(i: Int) = card(i).getChildAt(0) as android.widget.ImageView
            val deadline = android.os.SystemClock.uptimeMillis() + 10000
            while (android.os.SystemClock.uptimeMillis() < deadline && !onMain {
                thumb(0).drawable is android.graphics.drawable.BitmapDrawable && grid.isLaidOut &&
                    thumb(2).scaleType == android.widget.ImageView.ScaleType.CENTER
            }) android.os.SystemClock.sleep(50)
            scenario.onActivity {
                val dp = grid.resources.displayMetrics.density
                assertTrue(thumb(0).drawable is android.graphics.drawable.BitmapDrawable)
                assertTrue(thumb(1).drawable is DesktopWallpaperDrawable)
                assertEquals(android.widget.ImageView.ScaleType.CENTER, thumb(2).scaleType)
                assertTrue(card(0).contentDescription.contains("sample179.mp4"))
                assertEquals(12 * dp, card(0).radius, 0.5f)
                assertEquals((2 * dp).toInt(), card(0).strokeWidth)
                assertEquals(0, card(1).strokeWidth)
                assertEquals(grid.width, card(2).right)
                val image = Bitmap.createBitmap(grid.width, grid.height, Bitmap.Config.ARGB_8888)
                grid.draw(Canvas(image))
                context.openFileOutput("grid179.png", Context.MODE_PRIVATE).use { out ->
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
                assertEquals(0, android.graphics.Color.alpha(image.getPixel(0, 0)))
                assertEquals(0, android.graphics.Color.alpha(image.getPixel(card(1).left, 0)))
                assertTrue(android.graphics.Color.red(image.getPixel(card(0).width / 2, grid.height / 2)) > 200)
                grid.measure(View.MeasureSpec.makeMeasureSpec((640 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
                assertTrue(card(2).right <= grid.width / 2)
                card(1).performClick()
                assertEquals(listOf(BUILT_IN_WALLPAPER_ID), clicks)
            }
        }
    }

    @Test
    fun focusRingOptionsAndPixels() {
        val defaults = FocusRingStyle()
        assertEquals(0xff7fc8ff.toInt(), defaults.color(true))
        assertEquals(0xff505050.toInt(), defaults.color(false))
        assertTrue(defaults.enabled && !defaults.gradient && !defaults.workspace)
        assertEquals(4, defaults.width)
        assertEquals(180, defaults.angle)
        val custom = defaults.copy(palette = FocusRingPalette.Custom, active = 0xff8f00e1.toInt(),
            inactive = 0xff773400.toInt(), end = 0xff994400.toInt(), width = 8, gradient = true, angle = 90)
        store.save(originalCustomization.copy(focusRing = custom))
        assertEquals(custom, store.load().focusRing)
        assertTrue(SettingsSearch.find(context, "focus-ring", DesktopDisplayMode.Desktop)
            .any { it.anchor == "显示焦点环" })
        onMain {
            val painter = FocusRingPainter()
            val viewport = android.graphics.RectF(0f, 0f, 320f, 200f)
            val rect = android.graphics.RectF(48f, 36f, 272f, 164f)
            val image = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            fun render(style: FocusRingStyle, active: Boolean, density: Float) {
                image.eraseColor(0)
                painter.draw(canvas, rect, viewport, 12f, density, style, active, 1f)
            }
            for (density in listOf(1f, 1.5f, 2f, 3f)) {
                for (active in listOf(false, true)) {
                    render(defaults, active, density)
                    val stroke = (4 * density).toInt()
                    for (x in 0 until image.width) {
                        val inside = x in 48 - stroke until 48 || x in 272 until 272 + stroke
                        assertEquals(if (inside) defaults.color(active) else 0, image.getPixel(x, 100))
                    }
                }
            }
            render(custom, true, 1f)
            val first = image.getPixel(40, 100)
            assertTrue(first != image.getPixel(279, 100))
            render(custom.copy(workspace = true), true, 1f)
            assertTrue(first != image.getPixel(40, 100))
            render(defaults.copy(enabled = false), true, 1f)
            assertEquals(0, image.getPixel(47, 100))
        }
    }

    @Test
    fun focusRingManagedWindow() {
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val saved = onboarding.all["onboarding_complete_v1"] as Boolean?
        try {
            store.save(originalCustomization.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Rules, focusRing = FocusRingStyle(),
                tabStyle = NiriTabStyle(), columnLayout = NiriColumnLayout()))
            assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
            androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity.DesktopHost
                fun field(value: Any, key: String) = value.javaClass.getDeclaredField(key).run {
                    isAccessible = true
                    get(value)
                }
                fun waitUntil(name: String, ready: () -> Boolean) {
                    val deadline = android.os.SystemClock.uptimeMillis() + 12000
                    while (android.os.SystemClock.uptimeMillis() < deadline) {
                        if (onMain(ready)) return
                        android.os.SystemClock.sleep(50)
                    }
                    error(name)
                }
                scenario.onActivity {
                    host = field(it, "desktopHost") as MainActivity.DesktopHost
                    host.openSettingsPage("Window", "显示焦点环")
                }
                fun toggle(key: String): SettingsSwitch? {
                    val settings = host.settingsPanels.values.firstOrNull() ?: return null
                    val hits = ArrayList<View>()
                    settings.findViewsWithText(hits, settings.context.desktopText(key), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    return hits.filterIsInstance<SettingsSwitch>().singleOrNull()
                }
                fun owner() = field(host.windowLayer, "target") as? BorderlessDesktopWindow
                waitUntil("settings and focus layer") {
                    val frame = owner()
                    frame != null && frame.isShown && frame.width > 0 && frame.scaleX == 1f &&
                        frame.alpha == 1f && host.hostActivity.hasWindowFocus() &&
                        toggle("显示焦点环")?.getGlobalVisibleRect(Rect()) == true
                }
                val first = onMain { requireNotNull(owner()) }
                val before = onMain { first.currentBounds() }
                val capture = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                context.openFileOutput("ring181.png", Context.MODE_PRIVATE).use {
                    assertTrue(capture.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                onMain {
                    val point = IntArray(2).also(first::getLocationOnScreen)
                    val edge = (4 * first.resources.displayMetrics.density).toInt()
                    assertEquals(FocusRingStyle.ACTIVE, capture.getPixel(point[0] - edge / 2, point[1] + first.height / 2))
                    val corner = first.visibleCornerRadius()
                    val offset = (corner - (corner + edge / 2f) / kotlin.math.sqrt(2f)).toInt()
                    assertEquals(FocusRingStyle.ACTIVE, capture.getPixel(point[0] + offset, point[1] + offset))
                    requireNotNull(toggle("显示焦点环")).performClick()
                    assertEquals(null, owner())
                    requireNotNull(toggle("显示焦点环")).performClick()
                    assertTrue(owner() === first)
                    requireNotNull(toggle("渐变焦点环")).performClick()
                    requireNotNull(toggle("相对工作区渐变")).performClick()
                    assertTrue(store.load().focusRing.run { enabled && gradient && workspace })
                    assertEquals(before, first.currentBounds())
                    val manager = host.niriManager
                    val row = requireNotNull(manager.snapshot().focusedWindow)
                    val second = 90001
                    val app = DesktopApp("Ring test", "test.ring", "R", "Ring test")
                    val frame = host.createManagedWindow(second, View(host.hostActivity))
                    host.windowApps[second] = app
                    host.attachManagedWindow(second, frame, before)
                    val next = manager.addWindow(second, app, before, false, columnId = row.columnId)
                    val spaces = host.windowManagementState.spaces
                    spaces.tabs[spaces.current to row.columnId] = second
                    host.applyWorkspaceState(next, animateLayout = false)
                    assertTrue(owner() === frame)
                    assertTrue(first.windowId in spaces.hidden)
                    assertTrue(host.stepTab(second, -1))
                    assertTrue(owner() === first)
                    assertTrue(second in spaces.hidden)
                    host.toggleFullscreenWindow(first.windowId)
                }
                waitUntil("fullscreen hides focus ring") {
                    first.fullscreen && host.windowManagementState.fullscreenTransitions.isEmpty() &&
                        field(host.windowLayer, "opacity") == 0f
                }
                onMain { host.toggleFullscreenWindow(first.windowId) }
                waitUntil("restored ring") {
                    !first.fullscreen && host.windowManagementState.fullscreenTransitions.isEmpty() &&
                        field(host.windowLayer, "opacity") == 1f
                }
            }
        } finally {
            val edit = onboarding.edit()
            if (saved == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", saved)
            assertTrue(edit.commit())
        }
    }

    @Test
    fun searchHighlightFrames() {
        val reveal = SettingsReveal()
        val output = context.openFileOutput("reveal181.bin.gz", Context.MODE_PRIVATE)
        java.io.DataOutputStream(java.util.zip.GZIPOutputStream(output).buffered()).use { data ->
            onMain {
                val width = 240
                val height = 112
                val target = View(themedContext)
                val rgba = java.nio.ByteBuffer.allocate(width * height * 4)
                target.layout(0, 0, width, height)
                val base = Material3Tokens.SurfaceContainer
                data.writeInt(base)
                data.writeInt(Material3Tokens.Primary)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val pixels = IntArray(width * height)
                for (hz in listOf(60, 90, 120)) {
                    reveal.highlight(target, 2f)
                    val animator = SettingsReveal::class.java.getDeclaredField("animation").run {
                        isAccessible = true
                        get(reveal) as android.animation.ValueAnimator
                    }
                    assertEquals(1300L, animator.duration)
                    for (i in 0..hz * 13 / 10) {
                        val time = (i * 1000L + hz / 2) / hz
                        animator.currentPlayTime = time
                        canvas.drawColor(base)
                        target.draw(canvas)
                        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                        if (time == 0L || time == 1300L) assertTrue(pixels.all { it == base })
                        if (time == 200L) assertTrue(pixels[width * height / 2 + width / 2] != base)
                        data.writeInt(time.toInt())
                        for (pixel in pixels) data.writeInt(pixel)
                        bitmap.eraseColor(0)
                        target.draw(canvas)
                        rgba.rewind()
                        bitmap.copyPixelsToBuffer(rgba)
                        data.write(rgba.array())
                    }
                    reveal.cancel()
                }
            }
        }
    }

    @Test
    fun liveAccountNetworkRefreshDoesNotReplaceHeader() {
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var settings: DesktopSettingsPanel
            lateinit var header: NyxuriAccountHeader
            lateinit var observer: DesktopWifiConnections
            fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).run {
                isAccessible = true
                get(owner)
            }
            scenario.onActivity { activity ->
                themedContext = ContextThemeWrapper(activity, R.style.AppTheme)
                settings = panel(mutableListOf())
                settings.openPage("Account")
                activity.addContentView(settings, ViewGroup.LayoutParams(1800, 960))
                observer = field(settings, "wifiConnections") as DesktopWifiConnections
                assertEquals(true, field(observer, "networkCallbackRegistered"))
                header = (field(settings, "profileBanner") as View).parent as NyxuriAccountHeader
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val manager = activity.getSystemService(android.net.ConnectivityManager::class.java)
                val active = requireNotNull(manager.activeNetwork)
                val capabilities = requireNotNull(manager.getNetworkCapabilities(active))
                val callback = field(observer, "networkChanges") as android.net.ConnectivityManager.NetworkCallback
                header.updateNetwork(AccountNetwork(R.drawable.ic_wifi_find_24, "previous"))
                callback.onCapabilitiesChanged(active, capabilities)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertTrue((field(settings, "profileBanner") as View).parent === header)
                assertEquals(observer.accountNetwork(), field(header, "networkState"))
                (settings.parent as ViewGroup).removeView(settings)
                assertEquals(false, field(observer, "networkCallbackRegistered"))
            }
        }
    }

    @Test
    fun accountNetworkStatesAndMotion() {
        onMain {
            val icons = listOf(R.drawable.ic_signal_wifi_0_bar_24, R.drawable.ic_network_wifi_1_bar_24,
                R.drawable.ic_network_wifi_2_bar_24, R.drawable.ic_network_wifi_3_bar_24,
                R.drawable.ic_network_wifi_24, R.drawable.ic_signal_wifi_4_bar_24)
            val limits = listOf(17, 33, 50, 67, 83)
            for (strength in 0..100) {
                assertEquals(icons[limits.count { it < strength }], AccountNetwork.strengthIcon(strength))
            }
            val settings = panel(mutableListOf())
            settings.openPage("Account")
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            settings.measure(exact(1800), exact(1040))
            settings.layout(0, 0, 1800, 1040)
            fun field(owner: Any, key: String) = owner.javaClass.getDeclaredField(key).run {
                isAccessible = true
                get(owner)
            }
            val header = (field(settings, "profileBanner") as View).parent as NyxuriAccountHeader
            val network = field(header, "network") as View
            val detail = field(header, "networkDetail") as View
            val dp = settings.resources.displayMetrics.density
            fun layout(width: Int) {
                header.measure(exact((width * dp).toInt()), View.MeasureSpec.UNSPECIFIED)
                header.layout(0, 0, header.measuredWidth, header.measuredHeight)
                assertEquals((48 * dp).toInt(), network.height)
                assertTrue(network.left > header.avatar.right && network.right <= header.width)
            }
            val offline = AccountNetwork.idle(context, false, null, null)
            header.updateNetwork(offline)
            layout(320)
            assertEquals(View.GONE, detail.visibility)
            assertEquals(offline.title, network.contentDescription)
            assertEquals(R.drawable.ic_signal_wifi_off_24, offline.icon)
            assertEquals(R.drawable.ic_wifi_find_24, AccountNetwork.idle(context, true, null, null).icon)
            val connecting = AccountNetwork.idle(context, true, android.net.wifi.SupplicantState.ASSOCIATING, "Studio")
            header.updateNetwork(connecting)
            layout(320)
            assertEquals(View.VISIBLE, detail.visibility)
            assertEquals("Studio, " + context.desktopText("正在连接"), network.contentDescription)
            val sample = AccountNetwork(icons[4], "Studio", context.desktopText("已连接，加密网络"))
            header.updateNetwork(sample)
            layout(800)
            val image = Bitmap.createBitmap(header.width, header.height, Bitmap.Config.ARGB_8888)
            header.draw(Canvas(image))
            context.openFileOutput("account178.png", Context.MODE_PRIVATE).use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }

            val layer = field(network, "layer") as android.graphics.drawable.GradientDrawable
            val bitmap = Bitmap.createBitmap((144 * dp).toInt(), network.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val base = Material3Tokens.SurfaceContainerHigh
            layer.setBounds(0, 0, bitmap.width, bitmap.height)
            val row = IntArray(bitmap.width * bitmap.height)
            java.io.DataOutputStream(context.openFileOutput("account178.bin", Context.MODE_PRIVATE).buffered()).use { out ->
                out.writeInt(bitmap.width)
                out.writeInt(bitmap.height)
                out.writeInt(base)
                out.writeInt(Material3Tokens.SecondaryContainer)
                for (hz in listOf(60, 90, 120)) {
                    for (phase in 0..2) {
                        when (phase) {
                            0 -> network.isHovered = true
                            1 -> network.isPressed = true
                            else -> {
                                network.isHovered = false
                                network.isPressed = false
                            }
                        }
                        val motion = field(network, "motion") as android.animation.ValueAnimator
                        assertEquals(150L, motion.duration)
                        val count = (hz * 150 + 999) / 1000
                        for (i in 0..count) {
                            val time = minOf(150L, (i * 1000L + hz / 2) / hz)
                            motion.currentPlayTime = time
                            canvas.drawColor(base)
                            layer.draw(canvas)
                            out.writeInt(time.toInt())
                            out.writeDouble(field(network, "opacity") as Double)
                            bitmap.getPixels(row, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                            for (pixel in row) out.writeInt(pixel)
                        }
                    }
                }
            }
            assertTrue(network.performClick())
            assertEquals("Wifi", settings.visiblePage())
        }
    }

    @Test
    fun bluetoothSubpageAndBackStack() {
        onMain {
            val settings = panel(mutableListOf())
            fun layout(dp: Int) {
                val width = (dp * settings.resources.displayMetrics.density).toInt()
                settings.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY))
                settings.layout(0, 0, width, 960)
            }
            layout(440)
            assertEquals(null, settings.visiblePage())
            val hit = SettingsSearch.find(context, "bluetooth pairing", DesktopDisplayMode.Desktop)
                .first { it.anchor == "配对新设备" }
            settings.openPage(hit.page.name, hit.anchor)
            layout(440)
            assertEquals("BluetoothPairing", settings.visiblePage())
            fun button(label: String) = requireNotNull(panelContentDescription(settings, settings.context.desktopText(label)))
            val back = button("返回已连接设备")
            assertEquals(View.VISIBLE, back.visibility)
            assertTrue(back.performClick())
            assertEquals("Bluetooth", settings.visiblePage())
            assertTrue(settings.handleBack())
            assertEquals(null, settings.visiblePage())
            assertTrue(!settings.handleBack())
            settings.openPage("BluetoothPairing")
            layout(960)
            assertEquals("BluetoothPairing", settings.visiblePage())
            assertEquals(View.VISIBLE, button("返回已连接设备").visibility)
            assertTrue(settings.handleBack())
            assertEquals("Bluetooth", settings.visiblePage())
            assertTrue(!settings.handleBack())
            settings.openPage("Bluetooth", "附近蓝牙设备")
            settings.openPage("Appearance")
            assertEquals("Appearance", settings.visiblePage())
            assertEquals(View.GONE, button("返回设置分类").visibility)
            assertTrue(!settings.handleBack())
        }
    }

    @Test
    fun navTypographyAndFadeFrames() {
        onMain {
            val theme = ContextThemeWrapper(context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { densityDpi = 320 }
            ), R.style.AppTheme)
            val nav = DesktopNavList(theme, iconSizeDp = 24, onSelected = {})
            val row = nav.javaClass.declaredMethods.single { it.name == "buildRow" }.run {
                isAccessible = true
                invoke(nav, DesktopNavList.Item(1, "账户", R.drawable.ic_account_circle_24, "个人资料"),
                    false, true, false) as ViewGroup
            }
            val badge = row.getChildAt(0)
            val labels = row.getChildAt(1) as ViewGroup
            val exact = View.MeasureSpec.EXACTLY
            for (size in listOf(14f, 21f)) {
                (labels.getChildAt(0) as android.widget.TextView).textSize = size
                row.measure(View.MeasureSpec.makeMeasureSpec(480, exact), View.MeasureSpec.makeMeasureSpec(0, 0))
                row.layout(0, 0, 480, row.measuredHeight)
                assertEquals(labels.height + 64, row.height)
                assertEquals(labels.height + 4, badge.height)
                assertEquals(badge.height, badge.width)
                assertEquals(labels.top - 2, badge.top)
                assertEquals(24, labels.left - badge.right)
            }
            val root = android.widget.FrameLayout(theme)
            val scroll = SettingsNavScroll(theme).apply { fadeEdges = true }
            val swatch = View(theme).apply {
                setBackgroundColor(android.graphics.Color.WHITE)
                minimumHeight = 600
            }
            scroll.addView(swatch, android.widget.FrameLayout.LayoutParams(64, ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(scroll, android.widget.FrameLayout.LayoutParams(64, 200))
            fun layout() {
                root.measure(View.MeasureSpec.makeMeasureSpec(64, exact), View.MeasureSpec.makeMeasureSpec(200, exact))
                root.layout(0, 0, 64, 200)
            }
            layout()
            val frame = Bitmap.createBitmap(64, 200, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frame)
            fun alpha(y: Int) = android.graphics.Color.alpha(frame.getPixel(32, y))
            fun draw() {
                frame.eraseColor(0)
                root.draw(canvas)
            }
            fun motion(name: String): android.animation.ValueAnimator {
                val edge = scroll.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(scroll)!!
                return edge.javaClass.getDeclaredField("animator").apply { isAccessible = true }
                    .get(edge) as android.animation.ValueAnimator
            }
            assertEquals(600, swatch.height)
            motion("lower").end()
            draw()
            assertEquals(255, alpha(0))
            assertTrue(alpha(199) < 5)
            scroll.scrollTo(0, 400)
            val top = motion("upper")
            val bottom = motion("lower")
            assertEquals(300L, top.duration)
            assertEquals(300L, bottom.duration)
            val bytes = java.io.ByteArrayOutputStream()
            val out = java.io.DataOutputStream(bytes)
            for (ms in 0..300 step 5) {
                top.currentPlayTime = ms.toLong()
                bottom.currentPlayTime = ms.toLong()
                draw()
                out.writeDouble(SettingsCurves.load(theme).slowEffects.sample(ms / 300f))
                for (y in 0 until 200) out.writeByte(alpha(y))
                assertEquals(255, alpha(40))
                assertEquals(255, alpha(159))
            }
            assertTrue(alpha(0) < 5)
            assertEquals(255, alpha(199))
            context.openFileOutput("navfade160.bin", Context.MODE_PRIVATE).use(bytes::writeTo)
            swatch.minimumHeight = 160
            layout()
            draw()
            assertEquals(255, alpha(0))
        }
    }

    @Test
    fun columnLayoutPreferencesAndFocus() {
        store.save(originalCustomization.copy(displayMode = DesktopDisplayMode.Desktop, columnLayout = NiriColumnLayout()))
        onMain {
            val settings = panel(mutableListOf())
            renderCategory(settings, "Window")
            fun setting(name: String) = requireNotNull(panelContentDescription(settings, themedContext.desktopText(name)))
            (setting("窗口间距") as SettingsSlider).select(20)
            selectChoice(settings, themedContext.desktopText("焦点列居中"), 2)
            (setting("单列始终居中") as SettingsSwitch).performClick()
            (setting("新列默认使用标签") as SettingsSwitch).performClick()
            val options = store.load().columnLayout
            assertEquals(NiriColumnLayout(20, ColumnCenter.OnOverflow, true, true), options)
            assertTrue(SettingsSearch.find(context, "center-focused-column", DesktopDisplayMode.Desktop)
                .any { it.anchor == "焦点列居中" })
            val manager = NiriStyleWindowManager(18)
            manager.configure(options, options.gap)
            manager.layout(intArrayOf(), 1220, 720)
            fun add(id: Int, width: NiriColumnWidth) = manager.addWindow(
                id, DesktopApp("Test $id", "test.layout.$id", "", ""), Rect(0, 0, 400, 300), false, width = width,
            )
            fun NiriWorkspaceState.bounds(id: Int) = windows.single { it.windowId == id }.bounds
            val one = add(1, NiriColumnWidth.Half)
            assertEquals(Rect(320, 20, 900, 700), one.bounds(1))
            add(2, NiriColumnWidth.TwoThirds)
            val first = manager.focusWindow(1)
            assertEquals(610, first.bounds(1).centerX())
            val second = manager.focusWindow(2)
            assertEquals(610, second.bounds(2).centerX())
            assertEquals(20, second.bounds(2).left - second.bounds(1).right)
            assertEquals(second.bounds(2), manager.layout(intArrayOf(1, 2), 1220, 720).bounds(2))
            selectChoice(settings, themedContext.desktopText("焦点列居中"), 1)
            manager.configure(store.load().columnLayout, 20)
            manager.setColumnWidth(NiriColumnWidth.Third)
            assertEquals(610, manager.focusWindow(1).bounds(1).centerX())
            selectChoice(settings, themedContext.desktopText("焦点列居中"), 0)
            manager.configure(store.load().columnLayout, 20)
            assertEquals(20, manager.layout(intArrayOf(1, 2), 1220, 720).bounds(1).left)
            assertEquals(610, manager.layout(intArrayOf(1), 1220, 720).bounds(1).centerX())
        }
    }

    @Test
    fun editWallpaperCurve() {
        assertTrue(WallpaperBezier.Default.valid())
        assertTrue(WallpaperBezier.parse("1.5,0,-1,1") == null)
        assertTrue(WallpaperBezier.parse("0.2,5,0.9,1") == null)
        assertTrue(WallpaperBezier.parse("0,0,NaN,1") == null)
        val custom = requireNotNull(WallpaperBezier.parse("cubic-bezier(0.25,0.1,0.25,1)"))
        assertEquals(custom, WallpaperBezier.parse("[0.25, 0.1, 0.25, 1, 1, 1]"))
        val config = WallpaperTransitions(easing = PaperEasing.Bezier, curve = custom)
        store.save(originalCustomization.copy(wallpaperTransitions = config))
        assertEquals(config, store.load().wallpaperTransitions)
        onMain {
            val settings = panel(mutableListOf())
            renderCategory(settings, "Wallpaper")
            val edit = requireNotNull(panelContentDescription(settings, themedContext.desktopText("编辑贝塞尔曲线")))
            assertTrue(edit.isEnabled)
            val flip = requireNotNull(panelContentDescription(settings, themedContext.desktopText("翻转曲线")))
            assertTrue(flip.performClick())
            assertEquals(custom.flipped(), store.load().wallpaperTransitions.curve)
            selectChoice(settings, themedContext.desktopText("转场缓动"), PaperEasing.Quad.ordinal)
            assertEquals(custom.flipped(), store.load().wallpaperTransitions.curve)
            assertEquals(PaperEasing.Quad, store.load().wallpaperTransitions.easing)
            lateinit var dialog: DesktopMaterialDialogSpec
            val host = object : DesktopMaterialDialogHost {
                override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
                    dialog = spec
                    return DesktopMaterialDialogHandle()
                }
            }
            var saved = custom
            val editor = WallpaperCurveEditor(themedContext, config, host, { 1000 }, {}, { saved = it })
            fun button(name: String) = requireNotNull(panelContentDescription(editor, themedContext.desktopText(name)))
            val density = editor.resources.displayMetrics.density
            val section = editor.getChildAt(1) as ViewGroup
            val plot = section.getChildAt(0) as WallpaperCurvePlot
            for (width in listOf(360, 720)) {
                val w = (width * density).toInt()
                editor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                editor.layout(0, 0, w, editor.measuredHeight)
                assertEquals(plot.width, plot.height)
                assertTrue(section.getChildAt(1).right <= w)
                val pixels = Bitmap.createBitmap(w, editor.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(pixels)
                canvas.drawColor(Material3Tokens.SurfaceContainer)
                editor.draw(canvas)
                context.openFileOutput("curve167-$width.png", Context.MODE_PRIVATE).use {
                    assertTrue(pixels.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            fun touch(action: Int, x: Float, y: Float) {
                val inset = density * 14
                val side = plot.width - 2 * inset
                val e = MotionEvent.obtain(0,10,action,inset+x*side,inset+(1-y)*side,0)
                assertTrue(plot.dispatchTouchEvent(e))
                e.recycle()
            }
            touch(MotionEvent.ACTION_DOWN, .25f,.1f)
            touch(MotionEvent.ACTION_MOVE, .5f,.5f)
            touch(MotionEvent.ACTION_CANCEL,.5f,.5f)
            assertEquals(custom, plot.curve)
            touch(MotionEvent.ACTION_DOWN, .25f,.1f)
            touch(MotionEvent.ACTION_MOVE, .5f,.5f)
            touch(MotionEvent.ACTION_UP,.5f,.5f)
            assertEquals(.5, saved.x1, .0001)
            button("播放曲线").performClick()
            if (!AppMotion.reducedMotion(themedContext)) button("暂停曲线").performClick()
            button("反向播放").performClick()
            if (!AppMotion.reducedMotion(themedContext)) button("暂停曲线").performClick()
            button("编辑贝塞尔曲线").performClick()
            val body = dialog.content as ViewGroup
            val manual = body.getChildAt(3) as ViewGroup
            val field = manual.getChildAt(0) as com.google.android.material.textfield.TextInputLayout
            val graph = body.getChildAt(0) as WallpaperCurveCanvas
            fun tool(label: String) = requireNotNull(panelContentDescription(body, themedContext.desktopText(label)))
            val tools = body.getChildAt(2) as WallpaperCurveTools
            assertTrue(tool("重置视图").performLongClick())
            val w = (density * 360).toInt()
            fun layoutDialog() {
                body.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((density * 468).toInt(), View.MeasureSpec.EXACTLY))
                body.layout(0, 0, w, body.measuredHeight)
            }
            layoutDialog()
            assertEquals((72 * density).toInt(), tool("展开工具").width)
            tool("展开工具").performClick()
            tools.seek(18)
            assertTrue(tool("手动输入").alpha > 0f)
            assertEquals(0f, tool("反向播放").alpha, 0f)
            val trace = java.io.DataOutputStream(context.openFileOutput("curve169.bin", Context.MODE_PRIVATE).buffered())
            val frame = Bitmap.createBitmap((density * 80).toInt(), (density * 80).toInt(), Bitmap.Config.ARGB_8888)
            val pixels = IntArray(frame.width * frame.height)
            fun frames(open: Boolean) {
                val duration = if (open) 404 else 386
                val primary = tools.getChildAt(4) as ViewGroup
                for (i in 0..(duration * 60 + 999) / 1000) {
                    val ms = minOf(duration, (i * 1000 + 30) / 60)
                    tools.seek(ms.toLong())
                    layoutDialog()
                    trace.writeInt(ms)
                    trace.writeFloat(primary.getChildAt(0).rotation)
                    for (j in 0..3) trace.writeFloat(tools.getChildAt(j).scaleX)
                    frame.eraseColor(0)
                    val canvas = Canvas(frame)
                    canvas.translate((frame.width - primary.width).toFloat(), (frame.height - primary.height).toFloat())
                    primary.draw(canvas)
                    frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                    for (pixel in pixels) trace.writeByte(pixel ushr 24)
                }
            }
            frames(true)
            layoutDialog()
            assertEquals((50 * density).toInt(), tool("收起工具").width)
            assertEquals(45f, (tool("收起工具") as ViewGroup).getChildAt(0).rotation, 0f)
            assertTrue(tool("播放曲线").isEnabled)
            val bitmap = Bitmap.createBitmap(w, body.height, Bitmap.Config.ARGB_8888)
            val output = Canvas(bitmap)
            output.drawColor(Material3Tokens.SurfaceContainer)
            body.draw(output)
            context.openFileOutput("curve169-360.png", Context.MODE_PRIVATE).use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            tool("手动输入").performClick()
            assertEquals(View.VISIBLE, manual.visibility)
            frames(false)
            trace.close()
            layoutDialog()
            assertTrue(manual.right < tools.left + tool("展开工具").left)
            assertTrue(!tool("播放曲线").isEnabled)
            assertEquals(0f, tool("播放曲线").alpha, 0f)
            val size = (.46f * minOf(w, graph.height) / density).coerceIn(140f, 280f)
            val left = (w / density - size) / 2
            val bottom = (graph.height / density + size) / 2
            fun drag(action: Int, x: Float, y: Float) {
                val event = MotionEvent.obtain(0, 10, action, x * density, y * density, 0)
                assertTrue(graph.dispatchTouchEvent(event))
                event.recycle()
            }
            drag(MotionEvent.ACTION_DOWN, left + .43f * size, bottom - 1.19f * size)
            drag(MotionEvent.ACTION_MOVE, left + .35f * size, bottom - 1.15f * size)
            assertEquals(1.15, graph.curve.y1, .0001)
            drag(MotionEvent.ACTION_CANCEL, left, bottom)
            assertEquals(WallpaperBezier.Default, graph.curve)
            drag(MotionEvent.ACTION_DOWN, 8f, 8f)
            drag(MotionEvent.ACTION_MOVE, 38f, 20f)
            drag(MotionEvent.ACTION_UP, 38f, 20f)
            assertEquals(left + 30f, graph.originX, .001f)
            assertEquals(bottom + 12f, graph.originY, .001f)
            val pointer = MotionEvent.PointerCoords().apply {
                x = density * 90
                y = density * 70
                setAxisValue(MotionEvent.AXIS_VSCROLL, 1f)
            }
            val wheel = MotionEvent.obtain(0, 20, MotionEvent.ACTION_SCROLL, 1,
                arrayOf(MotionEvent.PointerProperties().apply { id = 0 }), arrayOf(pointer),
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0)
            assertTrue(graph.dispatchGenericMotionEvent(wheel))
            wheel.recycle()
            assertEquals(size * 1.12f, graph.unit, .001f)
            assertEquals(90 + (left + 30 - 90) * 1.12f, graph.originX, .001f)
            assertEquals(70 + (bottom + 12 - 70) * 1.12f, graph.originY, .001f)
            requireNotNull(panelContentDescription(body, themedContext.desktopText("重置视图"))).performClick()
            assertEquals(size, graph.unit, .001f)
            assertEquals(left, graph.originX, .001f)
            assertEquals(bottom, graph.originY, .001f)
            assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(field.editText!!.currentTextColor,
                Material3Tokens.SurfaceContainerHigh) >= 4.5)
            // Android 15 uses a physical 32 mm minimum span, even with a density override.
            val wide = (720 * density).toInt()
            graph.layout(0, 0, wide, graph.height)
            fun pinch(time: Long, action: Int, radius: Float) {
                val points = Array(2) { i -> MotionEvent.PointerCoords().apply {
                    x = wide / 2f + density * (if (i == 0) -radius else radius)
                    y = graph.height / 2f
                } }
                val ids = Array(2) { i -> MotionEvent.PointerProperties().apply {
                    id = i
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                } }
                val event = MotionEvent.obtain(100, time, action, 2, ids, points, 0, 0, 1f, 1f, 0, 0,
                    android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                assertTrue(graph.dispatchTouchEvent(event))
                event.recycle()
            }
            drag(MotionEvent.ACTION_DOWN, 260f, graph.height / density / 2)
            pinch(110, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 100f)
            pinch(130, MotionEvent.ACTION_MOVE, 230f)
            pinch(150, MotionEvent.ACTION_MOVE, 265f)
            pinch(165, MotionEvent.ACTION_MOVE, 300f)
            pinch(170, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 300f)
            drag(MotionEvent.ACTION_UP, 60f, graph.height / density / 2)
            assertTrue(graph.unit > size)
            assertEquals(wide / density / 2, graph.originX + graph.unit / 2, .001f)
            assertEquals(WallpaperBezier.Default, graph.curve)
            tool("展开工具").performClick()
            tools.seek(404)
            tool("翻转曲线").performClick()
            assertEquals(WallpaperBezier.Default.flipped(), graph.curve)
            assertEquals(.5, saved.x1, .0001)
            field.editText!!.setText("2,0,3,0")
            tool("应用到草稿").performClick()
            assertTrue(field.editText!!.error != null)
            assertEquals(.5, saved.x1, .0001)
            field.editText!!.setText(custom.encode())
            tool("应用到草稿").performClick()
            assertEquals(custom, graph.curve)
            assertEquals(.5, saved.x1, .0001)
            tool("保存").performClick()
            assertEquals(custom, saved)
        }
    }

    @Test
    fun editedCurveSamples() {
        val curves = listOf(WallpaperBezier(.25,.1,.25,1.0), WallpaperBezier.Default.flipped(),
            WallpaperBezier(0.0,0.0,1.0,1.0), WallpaperBezier(.2,.8,.2+1.0/3,.7),
            WallpaperBezier(1.0/3,0.0,2.0/3,1.0), WallpaperBezier(.8,.1,.2,.9))
        context.openFileOutput("bezier167.csv", Context.MODE_PRIVATE).bufferedWriter().use { out ->
            for (shape in curves) {
                assertTrue(shape.valid())
                val config = WallpaperTransitions(easing = PaperEasing.Bezier, curve = shape)
                for (ms in 0..1000) out.write("${shape.encode()},$ms,${config.progress(context,ms/1000.0).toFloat()}\n")
            }
        }
    }

    @Test
    fun segmentPressFrames() {
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val before = prefs.all["onboarding_complete_v1"] as Boolean?
        try {
            assertTrue(prefs.edit().putBoolean("onboarding_complete_v1", true).commit())
            withMigrationWindow { scenario ->
                scenario.onActivity { activity ->
                    val bytes = java.io.ByteArrayOutputStream()
                    val out = java.io.DataOutputStream(bytes)
                    val density = activity.resources.displayMetrics.density
                    out.writeBytes("QSG1")
                    out.writeFloat(density)
                    with(Material3Tokens) {
                        listOf(SecondaryContainer, OnSecondaryContainer, Primary, OnPrimary).forEach(out::writeInt)
                    }
                    for (hz in listOf(60, 90, 120)) {
                        val group = SettingsSegmentGroup(activity, "Scheme", DesktopColorScheme.Content,
                            DesktopColorScheme.entries, DesktopColorScheme::label, android.view.Gravity.START) {}
                        activity.addContentView(group, ViewGroup.LayoutParams(-1, -2))
                        fun layout() {
                            group.measure(View.MeasureSpec.makeMeasureSpec((720 * density).toInt(), View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                            group.layout(0, 0, group.measuredWidth, group.measuredHeight)
                        }
                        layout()
                        val strip = (group.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
                        val button = strip.getChildAt(1) as android.widget.TextView
                        assertSame(DesktopTypography.uiFace(activity), button.typeface)
                        val box = button.background as android.graphics.drawable.GradientDrawable
                        fun track(name: String) = button.javaClass.getDeclaredField(name).run {
                            isAccessible = true
                            get(button) as SegmentMotion<*>
                        }
                        val corners = track("corners")
                        val width = track("widthMotion")
                        val bounce = track("bounce")
                        val fill = track("backgroundMotion")
                        val ink = track("textMotion")
                        val surface = Bitmap.createBitmap(256, button.height, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(surface)
                        val pixels = java.nio.ByteBuffer.allocate(surface.byteCount)
                        out.writeInt(button.width)
                        button.isPressed = true
                        assertSame(DesktopTypography.uiFace(activity), button.typeface)
                        val originalCorners = requireNotNull(corners.animator)
                        assertEquals(300L, originalCorners.duration)
                        assertEquals(400L, requireNotNull(bounce.animator).duration)
                        assertEquals(200L, requireNotNull(fill.animator).duration)
                        fun seek(ms: Long) {
                            for (track in listOf(width, bounce, fill, ink)) {
                                track.animator?.let { it.currentPlayTime = minOf(it.duration, ms) }
                            }
                        }
                        for (frame in 0..hz / 2) {
                            val ms = (1000L * frame + hz / 2) / hz
                            originalCorners.currentPlayTime = minOf(300L, ms)
                            if (ms == 100L) {
                                seek(100)
                                button.performClick()
                                button.isPressed = false
                                assertTrue(button.isSelected)
                                assertTrue(originalCorners === corners.animator)
                                val family = originalCustomization.fonts.family(DesktopFontRole.Ui)
                                assertSame(DesktopTypography.face(activity, family, 500), button.typeface)
                                val normal = kotlin.math.ceil(button.paint.measureText(button.text.toString())).toInt()
                                out.writeInt(normal + (24 * density).toInt())
                            }
                            seek(if (ms < 100) ms else ms - 100)
                            layout()
                            surface.eraseColor(0)
                            canvas.save()
                            canvas.concat(button.matrix)
                            box.setBounds(0, 0, button.width, button.height)
                            box.draw(canvas)
                            canvas.restore()
                            out.writeInt(ms.toInt())
                            out.writeInt(button.width)
                            out.writeFloat(button.scaleX)
                            out.writeFloat(requireNotNull(box.cornerRadii)[0])
                            out.writeInt(requireNotNull(box.color).defaultColor)
                            out.writeInt(button.currentTextColor)
                            // Compare actual premultiplied pixels before any conversion to straight ARGB.
                            pixels.rewind()
                            surface.copyPixelsToBuffer(pixels)
                            out.write(pixels.array())
                        }
                        (group.parent as ViewGroup).removeView(group)
                    }
                    java.util.zip.GZIPOutputStream(context.openFileOutput("segments-coverage.bin.gz", 0)).use {
                        bytes.writeTo(it)
                    }
                }
            }
        } finally {
            val edit = prefs.edit()
            if (before == null) edit.remove("onboarding_complete_v1") else edit.putBoolean("onboarding_complete_v1", before)
            assertTrue(edit.commit())
        }
    }

    @Test
    fun transitionSegmentLayout() {
        onMain {
            val group = PaperEffectGroup(themedContext, "Overview", PaperEffect.Fade) {}
            val density = group.resources.displayMetrics.density
            val width = (720 * density).toInt()
            fun layout() {
                group.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                group.layout(0, 0, width, group.measuredHeight)
            }
            layout()
            assertEquals(2, group.childCount)
            val top = (group.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
            val bottom = (group.getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup
            assertEquals(5, top.childCount)
            assertEquals(4, bottom.childCount)
            assertEquals(84 * density, group.height.toFloat(), 1.5f)
            val target = top.getChildAt(3)
            val initial = target.width
            val image = Bitmap.createBitmap(width, group.height * 2, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(Material3Tokens.SurfaceContainer)
            group.draw(canvas)
            for (strip in listOf(top, bottom)) {
                for (i in 0 until strip.childCount) {
                    val button = strip.getChildAt(i) as android.widget.TextView
                    val bounds = Rect(0, 0, button.width, button.height)
                    group.offsetDescendantRectToMyCoords(button, bounds)
                    val ink = button.currentTextColor
                    val inkPixels = (bounds.top until bounds.bottom).sumOf { y ->
                        (bounds.left until bounds.right).count { x -> image.getPixel(x, y) == ink }
                    }
                    assertTrue("Missing label ${button.text} in $bounds", inkPixels > 4)
                }
            }
            target.isPressed = true
            layout()
            assertEquals(10 * density, (target.width - initial).toFloat(), 1f)
            assertEquals(.97f, target.scaleX, .0001f)
            canvas.translate(0f, group.height.toFloat())
            group.draw(canvas)
            context.openFileOutput("effects174.png", Context.MODE_PRIVATE).use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test
    fun wallpaperTransitionPreferences() {
        val random = WallpaperTransitions(PaperEffect.Random, PaperEasing.Bezier, setOf(PaperEffect.Iris))
        for (duration in listOf(0, 1000, 5000, 420)) {
            store.save(originalCustomization.copy(wallpaperCrossfadeMs = duration, wallpaperTransitions = random))
            val loaded = store.load()
            assertEquals(duration, loaded.wallpaperCrossfadeMs)
            assertEquals(random, loaded.wallpaperTransitions)
            assertEquals(PaperEffect.Iris, loaded.wallpaperTransitions.pick())
        }
        onMain {
            val settings = panel(mutableListOf())
            renderCategory(settings, "Wallpaper")
            assertEquals(420, store.load().wallpaperCrossfadeMs)
            val label = settings.context.desktopText("壁纸转场") + " · " + settings.context.desktopText("擦除")
            requireNotNull(panelContentDescription(settings, label)).performClick()
            assertEquals(PaperEffect.Wipe, store.load().wallpaperTransitions.effect)
            store.save(store.load().copy(displayMode = DesktopDisplayMode.Desktop,
                overviewPaper = OverviewPaper(enabled = true)))
            val window = panel(mutableListOf())
            renderCategory(window, "Window")
            val title = window.context.desktopText("概览壁纸转场")
            val disc = requireNotNull(panelContentDescription(window, title + " · " + window.context.desktopText("圆形展开")))
            assertTrue(disc.performClick())
            assertTrue(disc.isSelected)
            assertEquals(PaperEffect.Disc, store.load().overviewPaper.effect)
            assertEquals(PaperEffect.Wipe, store.load().wallpaperTransitions.effect)
            assertEquals(random.included, store.load().wallpaperTransitions.included)
            requireNotNull(panelContentDescription(window, window.context.desktopText("恢复默认值，%s").format(title))).performClick()
            assertEquals(PaperEffect.Fade, store.load().overviewPaper.effect)
            assertEquals(PaperEffect.Wipe, store.load().wallpaperTransitions.effect)
        }
    }

    @Test
    fun wallpaperEasingSamples() {
        context.openFileOutput("easing166.csv", Context.MODE_PRIVATE).bufferedWriter().use { stream ->
            for (curve in PaperEasing.entries) for (ms in 0..1000) {
                stream.write("${curve.key},$ms,${curve.sample(context, ms / 1000.0).toFloat()}\n")
            }
        }
    }

    @Test
    fun wallpaperFillModes() {
        val source = Bitmap.createBitmap(24,16,Bitmap.Config.ARGB_8888)
        for (y in 0 until 16) for (x in 0 until 24) {
            source.setPixel(x, y, android.graphics.Color.rgb(10*x, 15*y, 4*(x+y)))
        }
        val modes = WallpaperScaleMode.ordered
        assertEquals((0..6).toList(), modes.map { it.shaderId })
        val frames = Bitmap.createBitmap(96,80*modes.size, Bitmap.Config.ARGB_8888)
        frames.eraseColor(android.graphics.Color.BLACK)
        onMain {
            val unit = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                densityDpi = 160
            })
            val image = WallpaperImageView(unit)
            image.setImageBitmap(source)
            val canvas = Canvas(frames)
            for (mode in modes) {
                val paper = OverviewPaper(enabled = true, scale = mode)
                store.save(originalCustomization.copy(wallpaperScaleMode = mode, overviewPaper = paper))
                val saved = store.load()
                assertEquals(mode, saved.wallpaperScaleMode)
                assertEquals(mode, saved.overviewPaper.scale)
                WallpaperRenderSettings(antiAlias = false, scaleMode = mode).applyToView(image)
                image.measure(View.MeasureSpec.makeMeasureSpec(96, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
                image.layout(0,0,96,80)
                canvas.save()
                canvas.translate(0f, 80f * mode.shaderId)
                canvas.clipRect(0,0,96,80)
                image.draw(canvas)
                canvas.restore()
            }
        }
        for ((name,bitmap) in listOf("input" to source, "frames" to frames)) {
            context.openFileOutput("wallpaper165-$name.png", Context.MODE_PRIVATE).use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test
    fun overviewScreenOverrides() {
        val paper = OverviewPaper(enabled = true, follow = false, perDisplay = true, source = "red")
            .choose("primary", "blue", WallpaperScaleMode.Fit)
            .choose("name:office", mode = WallpaperScaleMode.Stretch)
        store.save(originalCustomization.copy(displayMode = DesktopDisplayMode.Desktop, overviewPaper = paper))
        val restored = DesktopCustomizationStore(context).load().overviewPaper
        assertEquals(paper, restored)
        val images = listOf("red", "blue")
        assertEquals(ScreenPaper("blue", WallpaperScaleMode.Fit), restored.resolve("primary", images))
        assertEquals(ScreenPaper("red", WallpaperScaleMode.Stretch), restored.resolve("name:office", images))
        assertEquals(ScreenPaper("red", WallpaperScaleMode.Fit), restored.resolve("primary", listOf("red")))
        assertEquals(ScreenPaper(null, WallpaperScaleMode.Fit), restored.copy(follow = true).resolve("primary", images))
        onMain {
            val settings = panel(mutableListOf())
            settings.openPage("Window")
            selectChoice(settings, settings.context.desktopText("配置显示器"), 1)
            val rows = ArrayList<View>()
            settings.findViewsWithText(rows, settings.context.desktopText("恢复全局壁纸和缩放"), View.FIND_VIEWS_WITH_TEXT)
            assertTrue(rows.isNotEmpty())
            val reset = generateSequence(rows.first()) { it.parent as? View }.first { it.isClickable }
            assertTrue(reset.performClick())
            assertEquals(paper.screens - "primary", store.load().overviewPaper.screens)
        }
    }

    @Test
    fun overviewWallpaperControlsAndEffects() {
        val paper = OverviewPaper(enabled = true, follow = false, dim = 50, saturation = 0,
            contrast = 125, blur = 27, scale = WallpaperScaleMode.Fit)
        store.save(originalCustomization.copy(displayMode = DesktopDisplayMode.Desktop, overviewPaper = paper))
        val state = DesktopCustomizationStore(context).load()
        assertEquals(paper, state.overviewPaper)
        assertEquals("概览壁纸", SettingsSearch.find(context, "overview wallpaper", state.displayMode).first().anchor)
        onMain {
            val settings = panel(mutableListOf())
            settings.openPage("Window")
            val toggle = requireNotNull(panelContentDescription(settings, themedContext.desktopText("概览壁纸")))
            assertTrue(toggle is SettingsSwitch && toggle.isChecked)
            toggle.performClick()
            assertTrue(!(toggle as SettingsSwitch).isChecked)
            assertEquals(paper.copy(enabled = false), store.load().overviewPaper)
            val image = android.graphics.drawable.ColorDrawable(android.graphics.Color.RED)
            val backdrop = OverviewWallpaper(themedContext,
                state.copy(overviewPaper = paper.copy(follow = true, blur = 0, contrast = 100)), image)
            assertTrue(image === backdrop.image.drawable)
            assertEquals(android.widget.ImageView.ScaleType.FIT_CENTER, backdrop.image.scaleType)
            val spec = View.MeasureSpec.makeMeasureSpec(32, View.MeasureSpec.EXACTLY)
            backdrop.measure(spec, spec)
            backdrop.layout(0, 0, 32, 32)
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            backdrop.draw(Canvas(bitmap))
            val pixel = bitmap.getPixel(16,16)
            assertTrue(android.graphics.Color.red(pixel) in 26..28)
            assertEquals(android.graphics.Color.red(pixel), android.graphics.Color.green(pixel))
            assertEquals(android.graphics.Color.red(pixel), android.graphics.Color.blue(pixel))
        }
    }

    @Test
    fun navTransparentEdgesPreserveWallpaper() {
        onMain {
            val fill = Material3Tokens.SurfaceContainerHigh
            val translucent = androidx.core.graphics.ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLow, 128)
            for (density in listOf(1f, 1.5f, 2.625f, 4f)) {
                val w = (240 * density).toInt()
                val h = (68 * density).toInt()
                val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val painter = SettingsNavCorners(density)
                painter.setRadii(28f * density, 4f * density)
                painter.draw(Canvas(image), Rect(0,0,w,h), fill, translucent)
                assertEquals(0, image.getPixel(0,0))
                assertEquals(0, image.getPixel(w-1,0))
                assertEquals(fill, image.getPixel(w/2,0))
                assertEquals(fill, image.getPixel(0,h/2))
                assertEquals(fill, image.getPixel(w/2,h-1))
                val edge = (0 until w/2).map { android.graphics.Color.alpha(image.getPixel(it,0)) }
                assertTrue(edge.any { it in 1..254 })
                assertTrue(edge.zipWithNext().all { (a,b) -> a <= b })
            }
        }
    }

    @Test
    fun navShapeAndColorFrames() {
        val frames = Bitmap.createBitmap(480, 136 * 102, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frames)
        val timeline = StringBuilder("selected,ms,top,bottom,fill,badge\n")
        onMain {
            val config = Configuration(context.resources.configuration).apply { densityDpi = 320 }
            val theme = ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme)
            Material3Tokens.bind(theme)
            val nav = DesktopNavList(theme, iconSizeDp = 24, onSelected = {})
            val row = nav.javaClass.declaredMethods.single { it.name == "buildRow" }.run {
                isAccessible = true
                invoke(nav, DesktopNavList.Item(1, "账户", R.drawable.ic_account_circle_24, "个人资料"), false, true, false)
                    as ViewGroup
            }
            val state = nav.javaClass.getDeclaredField("rowStates").run {
                isAccessible = true
                (get(nav) as List<*>).single()!!
            }
            fun field(name: String): Any = state.javaClass.getDeclaredField(name).run {
                isAccessible = true
                requireNotNull(get(state))
            }
            val active = state.javaClass.getDeclaredMethod("setActive", Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            val palette = listOf(Material3Tokens.SurfaceContainerLow, Material3Tokens.SurfaceContainerHigh,
                Material3Tokens.SecondaryContainer, Material3Tokens.Primary)
            context.openFileOutput("nav-colors.txt", Context.MODE_PRIVATE).use {
                it.write(palette.joinToString(" ") { c -> "%06x".format(c and 0xffffff) }.toByteArray())
            }
            canvas.drawColor(Material3Tokens.SurfaceContainerLow)
            row.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(136, View.MeasureSpec.EXACTLY))
            row.layout(0, 0, 480, 136)
            row.background.setBounds(0, 0, row.width, row.height)
            var index = 0
            for (select in listOf(true, false)) {
                active.invoke(state, select, true)
                val color = field("colorMotion") as android.animation.ValueAnimator
                val corner = field("cornerMotion") as android.animation.ValueAnimator
                color.pause()
                corner.pause()
                assertEquals(200L, color.duration)
                assertEquals(500L, corner.duration)
                for (ms in 0..500 step 10) {
                    color.currentPlayTime = minOf(ms.toLong(), color.duration)
                    corner.currentPlayTime = ms.toLong()
                    val radii = field("radii") as FloatArray
                    timeline.append("${if (select) 1 else 0},$ms,${radii[0]},${radii[2]},${field("color")},${field("badgeColor")}\n")
                    canvas.save()
                    canvas.translate(0f, 136f * index++)
                    row.background.draw(canvas)
                    canvas.restore()
                }
                color.end()
                corner.end()
            }
        }
        context.openFileOutput("nav.png", Context.MODE_PRIVATE).use {
            assertTrue(frames.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        context.openFileOutput("nav.csv", Context.MODE_PRIVATE).use {
            it.write(timeline.toString().toByteArray())
        }
    }

    @Test
    fun preferenceSliderFrames() {
        val frames = Bitmap.createBitmap(480, 56 * 72, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frames)
        val timeline = StringBuilder("phase,ms,value,height,rotation\n")
        onMain {
            val config = Configuration(context.resources.configuration).apply { densityDpi = 320 }
            val theme = ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme)
            Material3Tokens.bind(theme)
            val strip = SettingsSlider(theme, "test", 25, 0, 100, 5, {}, null, {})
            val native = strip.getChildAt(0) as com.google.android.material.slider.Slider
            strip.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.EXACTLY))
            strip.layout(0, 0, 480, 56)
            val field = DesktopDropdownField(theme)
            val icon = DesktopDropdownField::class.java.getDeclaredField("chevron").run {
                isAccessible = true
                get(field) as View
            }
            fun animator(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).run {
                isAccessible = true
                (get(owner) as android.animation.ValueAnimator).apply { pause() }
            }
            val colors = listOf(Material3Tokens.Primary, Material3Tokens.SecondaryContainer, Material3Tokens.SurfaceContainer)
            context.openFileOutput("slider-colors.txt", Context.MODE_PRIVATE).use {
                it.write(colors.joinToString(" ") { c -> "%06x".format(c and 0xffffff) }.toByteArray())
            }
            canvas.drawColor(Material3Tokens.SurfaceContainer)
            var row = 0
            for (phase in 0..1) {
                val action = if (phase == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_UP
                val event = MotionEvent.obtain(0, 350L * phase, action, 360f, 28f, 0)
                strip.dispatchTouchEvent(event)
                event.recycle()
                field.setMenuVisible(false, false)
                field.setMenuVisible(true)
                val animations = mutableListOf(animator(strip, "heightMotion"), animator(field, "rotationMotion"))
                if (phase == 1) animations.add(animator(strip, "positionMotion"))
                for (ms in 0..350 step 10) {
                    animations.forEach { it.currentPlayTime = minOf(ms.toLong(), it.duration) }
                    timeline.append("$phase,$ms,${native.value},${native.thumbHeight},${icon.rotation}\n")
                    canvas.save()
                    canvas.translate(0f, 56f * row++)
                    canvas.clipRect(0, 0, 480, 56)
                    strip.draw(canvas)
                    canvas.restore()
                }
                animations.forEach { it.end() }
            }
            assertEquals(75f, native.value, 0f)
            assertEquals(30, native.thumbHeight)
            assertEquals(180f, icon.rotation, 0f)
        }
        context.openFileOutput("slider.png", Context.MODE_PRIVATE).use {
            assertTrue(frames.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        context.openFileOutput("slider.csv", Context.MODE_PRIVATE).use {
            it.write(timeline.toString().toByteArray())
        }
    }

    @Test
    fun sliderGesturesAndMenuPlacement() {
        onMain {
            val commits = mutableListOf<Int>()
            val previews = mutableListOf<Int>()
            var display = 40
            val strip = SettingsSlider(themedContext, "test", 40, 0, 100, 5,
                { display = it }, { previews.add(it) }, { commits.add(it) })
            strip.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.EXACTLY))
            strip.layout(0, 0, 1000, 56)
            fun touch(action: Int, x: Float) {
                val event = MotionEvent.obtain(0, 10, action, x, 20f, 0)
                strip.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN, 820f)
            assertEquals(40, display)
            touch(MotionEvent.ACTION_MOVE, 906f)
            assertEquals(50, display)
            assertEquals(listOf(50), previews)
            assertTrue(commits.isEmpty())
            touch(MotionEvent.ACTION_CANCEL, 906f)
            assertEquals(40, display)
            assertEquals(listOf(50, 40), previews)
            assertTrue(commits.isEmpty())
            touch(MotionEvent.ACTION_DOWN, 820f)
            touch(MotionEvent.ACTION_MOVE, 580f)
            touch(MotionEvent.ACTION_UP, 580f)
            assertEquals(listOf(15), commits)
            touch(MotionEvent.ACTION_DOWN, 722f)
            touch(MotionEvent.ACTION_UP, 722f)
            assertEquals(listOf(15, 70), commits)
            val mouse = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
            val point = MotionEvent.PointerCoords().apply {
                x = 400f
                y = 20f
                setAxisValue(MotionEvent.AXIS_VSCROLL, 1f)
            }
            val wheel = MotionEvent.obtain(0, 10, MotionEvent.ACTION_SCROLL, 1, arrayOf(mouse), arrayOf(point),
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0)
            strip.dispatchGenericMotionEvent(wheel)
            wheel.recycle()
            assertEquals(listOf(15, 70, 75), commits)
            val native = strip.getChildAt(0) as com.google.android.material.slider.Slider
            native.requestFocus()
            strip.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            assertEquals(listOf(15, 70, 75, 80), commits)
            strip.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            assertEquals(listOf(15, 70, 75, 80, 85), commits)
            assertEquals(5f, native.stepSize, 0f)
            val info = strip.createAccessibilityNodeInfo()
            assertEquals(85f, info.rangeInfo.current, 0f)
            assertTrue(strip.performAccessibilityAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
            assertEquals(80, commits.last())
            val progress = android.os.Bundle().apply {
                putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 59f)
            }
            assertTrue(strip.performAccessibilityAction(
                android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, progress))
            assertEquals(60, commits.last())
            val screen = Rect(0, 0, 1600, 900)
            assertEquals(Rect(1020, 284, 1400, 604),
                DesktopDropdown.menuBounds(screen, Rect(1120, 200, 1400, 272), 138f, 3, 2f))
            assertEquals(Rect(24, 684, 544, 876),
                DesktopDropdown.menuBounds(screen, Rect(30, 750, 300, 822), 600f, 20, 2f))
        }
    }

    @Test
    fun preferenceSwitchFrames() {
        val frames = Bitmap.createBitmap(104, 64 * 72, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frames)
        val timeline = StringBuilder("checked,ms,left,diameter,effect\n")
        onMain {
            val config = Configuration(context.resources.configuration).apply { densityDpi = 320 }
            val theme = ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme)
            Material3Tokens.bind(theme)
            val toggle = SettingsSwitch(theme)
            toggle.measure(View.MeasureSpec.makeMeasureSpec(78, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(48, View.MeasureSpec.EXACTLY))
            toggle.layout(0, 0, 78, 48)
            val motion = SettingsSwitch::class.java.getDeclaredField("motion").run {
                isAccessible = true
                get(toggle) as SettingsSwitchMotion
            }
            val colors = listOf(Material3Tokens.Primary, Material3Tokens.OnPrimary, Material3Tokens.Outline,
                Material3Tokens.SurfaceContainerHighest, Material3Tokens.SurfaceContainer)
            context.openFileOutput("toggle-colors.txt", Context.MODE_PRIVATE).use {
                it.write(colors.joinToString(" ") { c -> "%06x".format(c and 0xffffff) }.toByteArray())
            }
            canvas.drawColor(Material3Tokens.SurfaceContainer)
            var row = 0
            for (checked in listOf(true, false)) {
                motion.move(checked, false, true)
                val animations = listOf("spatial", "effects").map { name ->
                    SettingsSwitchMotion::class.java.getDeclaredField(name).run {
                        isAccessible = true
                        (get(motion) as android.animation.ValueAnimator).apply { pause() }
                    }
                }
                for (ms in 0..350 step 10) {
                    animations.forEach { it.currentPlayTime = minOf(ms.toLong(), it.duration) }
                    timeline.append("${if (checked) 1 else 0},$ms,${motion.left},${motion.diameter},${motion.effect}\n")
                    canvas.save()
                    canvas.translate(13f, 8f + 64f * row++)
                    toggle.draw(canvas)
                    canvas.restore()
                }
                animations.forEach { it.end() }
                assertEquals(if (checked) 24f else 16f, motion.diameter, 0f)
                assertEquals(if (checked) 24f else 8f, motion.left, 0f)
            }
            toggle.isPressed = true
            assertEquals(28f, motion.diameter, 0f)
            assertEquals(2f, motion.left, 0f)
            toggle.performClick()
            assertEquals(22f, motion.left, 0f)
            toggle.isPressed = false
            assertEquals(24f, motion.diameter, 0f)

            val settings = panel(mutableListOf())
            renderCategory(settings, "Desktop")
            val control = panelContentDescription(settings, "双击打开") as SettingsSwitch
            val reset = requireNotNull(panelContentDescription(settings, "恢复默认值，双击打开"))
            control.isChecked = !DesktopCustomization.Default.doubleClickOpen
            assertEquals(View.VISIBLE, reset.visibility)
            reset.performClick()
            assertEquals(DesktopCustomization.Default.doubleClickOpen, control.isChecked)
            assertEquals(View.GONE, reset.visibility)
        }
        context.openFileOutput("toggle.png", Context.MODE_PRIVATE).use {
            assertTrue(frames.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        context.openFileOutput("toggle.csv", Context.MODE_PRIVATE).use {
            it.write(timeline.toString().toByteArray())
        }
    }

    @Test
    fun bilingualShortcutSearchAndSelection() {
        for (language in DesktopLanguage.entries) {
            val local = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocale(language.locale)
            })
            val alternate = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocale(DesktopLanguage.entries.single { it != language }.locale)
            })
            for (action in DesktopShortcutAction.entries.takeLast(6)) {
                val query = alternate.getString(action.titleRes)
                val first = SettingsSearch.find(local, query, DesktopDisplayMode.Desktop).first()
                assertEquals("Shortcuts", first.page.name)
                assertEquals(local.getString(action.titleRes), first.anchor)
            }
        }
        onMain {
            val panel = panel(mutableListOf())
            val input = panelContentDescription(panel, themedContext.desktopText("搜索设置")) as android.widget.EditText
            val field = input.parent as SettingsSearchField
            val results = SettingsSearch.find(themedContext, "niri", DesktopDisplayMode.Desktop)
            val other = results.indexOfFirst { it.page != results.first().page }
            assertTrue(other > 0)
            input.setText("niri")
            assertTrue(field.clear.isEnabled)
            fun key(code: Int) = input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            assertTrue(key(KeyEvent.KEYCODE_DPAD_UP))
            repeat(other) { assertTrue(key(KeyEvent.KEYCODE_DPAD_DOWN)) }
            assertTrue(key(KeyEvent.KEYCODE_ENTER))
            assertEquals(results[other].page.name, panel.visiblePage())
            assertTrue(input.text.isEmpty())
            assertTrue(!field.clear.isEnabled)
            input.setText("swap")
            assertTrue(field.clear.performClick())
            assertTrue(input.hasFocus())
            assertTrue(input.text.isEmpty())
        }
    }

    @Test
    fun searchFocusAndStateFrames() {
        fun capture(night: Boolean) {
            val config = Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val theme = ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme)
            Material3Tokens.bind(theme)
            val field = SettingsSearchField(theme, {}, { false }, { false })
            val file = if (night) "search159-dark" else "search159-light"
            val fill = field.background as SettingsStateSurface
            val image = Bitmap.createBitmap(180, 56, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            field.measure(View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.EXACTLY))
            field.layout(0, 0, 180, 56)
            fill.setBounds(0, 0, 180, 56)
            val frames = StringBuilder("base,ink,stage,ms,pixel\n")
            val all = Bitmap.createBitmap(180, 56 * 93, Bitmap.Config.ARGB_8888)
            val output = Canvas(all)
            var index = 0
            fun sample(stage: String) {
                val animator = requireNotNull(fill.motion)
                assertEquals(150L, animator.duration)
                animator.pause()
                for (ms in 0..150 step 5) {
                    animator.currentPlayTime = ms.toLong()
                    image.eraseColor(0)
                    fill.draw(canvas)
                    output.drawBitmap(image, 0f, (56 * index++).toFloat(), null)
                    frames.append("${Material3Tokens.SurfaceContainerLowest},${Material3Tokens.OnSurface},")
                    frames.append("$stage,$ms,${image.getPixel(90,28)}\n")
                }
                animator.end()
            }
            fun send(action: Int) {
                val event = MotionEvent.obtain(0, 10, action, 3f, 24f, 0)
                if (action == MotionEvent.ACTION_HOVER_ENTER) {
                    event.source = android.view.InputDevice.SOURCE_MOUSE
                    field.dispatchGenericMotionEvent(event)
                } else field.dispatchTouchEvent(event)
                event.recycle()
            }
            send(MotionEvent.ACTION_HOVER_ENTER)
            sample("hover")
            send(MotionEvent.ACTION_DOWN)
            sample("press")
            assertTrue(field.input.requestFocus())
            sample("focus")
            send(MotionEvent.ACTION_CANCEL)
            fill.draw(canvas)
            assertEquals(Material3Tokens.SurfaceContainerLowest, image.getPixel(90,28))
            context.openFileOutput("$file.csv", Context.MODE_PRIVATE).bufferedWriter().use {
                it.write(frames.toString())
            }
            context.openFileOutput("$file.png", Context.MODE_PRIVATE).use {
                assertTrue(all.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        onMain {
            try {
                capture(false)
                capture(true)
            } finally {
                Material3Tokens.bind(themedContext)
            }
        }
    }

    @Test
    fun searchResolvesIndexedRows() {
        onMain {
            fun hits(query: String) = SettingsSearch.find(context, query, DesktopDisplayMode.Desktop)
            assertEquals("Window", hits("niri").first().page.name)
            assertEquals("终端字号", hits("终端 字号").first().anchor)
            assertEquals("预览圆角", hits("dock preview corner").first().anchor)
            assertEquals(2, hits("DPI").count { it.anchor?.contains("DPI") == true })
            assertTrue(hits("自有应用").none { it.page.name == "MobileApps" })
        }
    }

    @Test
    fun pageTitleAndBodyMoveTogether() {
        onMain {
            val settings = panel(mutableListOf())
            val host = settings.javaClass.getDeclaredField("pageBody").run {
                isAccessible = true
                get(settings) as SettingsPageHost
            }
            val render = settings.javaClass.declaredMethods.single {
                it.name == "renderCategory" && it.parameterCount == 4
            }.apply { isAccessible = true }
            val animation = host.javaClass.getDeclaredField("motion").apply { isAccessible = true }
            val density = settings.resources.displayMetrics.density
            fun layout() {
                val width = (960 * density).toInt()
                val height = (540 * density).toInt()
                settings.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                settings.layout(0, 0, width, height)
            }
            layout()
            val account = DesktopSettingsPanel.Category.Account
            val region = DesktopSettingsPanel.Category.Region
            for (direction in listOf(1, -1)) {
                val from = if (direction == 1) account else region
                val to = if (direction == 1) region else account
                render.invoke(settings, to, true, direction, null)
                val motion = animation.get(host) as android.animation.ValueAnimator
                motion.pause()
                for (ms in 0..220 step 10) {
                    motion.currentPlayTime = ms.toLong()
                    layout()
                    val frame = host.getChildAt(0) as ViewGroup
                    val header = frame.getChildAt(0) as ViewGroup
                    val title = header.getChildAt(1) as android.widget.TextView
                    val body = frame.getChildAt(1) as android.widget.ScrollView
                    val expected = if (ms < 80) from else to
                    assertEquals("title at $ms", settings.context.desktopText(expected.label), title.text.toString())
                    assertTrue(settings.javaClass.getDeclaredField("renderedPage").apply {
                        isAccessible = true
                    }.get(settings) === body)
                    val remaining = if (ms < 80) 1 - ms / 80.0 else 1 - (ms - 80) / 140.0
                    val cube = remaining * remaining * remaining
                    assertEquals((if (ms < 80) cube else 1 - cube).toFloat(), frame.alpha, 0.00001f)
                    val shift = if (ms < 80) 0f else (direction * 28 * density * cube).toFloat()
                    assertEquals(shift, frame.translationY, 0.0001f)
                    assertEquals(header.bottom + (20 * density).toInt(), body.top)
                }
                motion.end()
            }
        }
    }

    @Test
    fun pageMotionFramesAndInterruptions() {
        // Render the production host with a fixed swatch instead of platform-dependent text.
        val config = Configuration(context.resources.configuration).apply { densityDpi = 320 }
        val theme = ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme)
        val frames = Bitmap.createBitmap(128, 160 * 46, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frames)
        canvas.drawColor(0xfffdf7ff.toInt())
        val timeline = StringBuilder("direction,time_ms,alpha,offset_px\n")
        instrumentation.runOnMainSync {
            val host = SettingsPageHost(theme)
            val field = SettingsPageHost::class.java.getDeclaredField("motion").apply { isAccessible = true }
            fun motion() = field.get(host) as android.animation.ValueAnimator
            fun body(color: Int) = android.widget.FrameLayout(theme).apply {
                addView(View(theme).apply { setBackgroundColor(color) },
                    android.widget.FrameLayout.LayoutParams(96, 32, android.view.Gravity.CENTER))
            }
            fun layout() {
                host.measure(View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
                host.layout(0, 0, 128, 160)
            }
            var row = 0
            for (direction in listOf(1, -1)) {
                host.show(1, false) { body(0xff4f378a.toInt()) }
                layout()
                host.show(direction, true) { body(0xff66558e.toInt()) }
                val animator = motion()
                animator.pause()
                for (ms in 0..220 step 10) {
                    animator.currentPlayTime = ms.toLong()
                    layout()
                    assertEquals(1, host.childCount)
                    val child = host.getChildAt(0)
                    timeline.append("$direction,$ms,${child.alpha},${child.translationY}\n")
                    canvas.save()
                    canvas.translate(0f, (row++ * 160).toFloat())
                    host.draw(canvas)
                    canvas.restore()
                }
                animator.end()
            }
            var obsoleteBuilt = false
            host.show(1, true) { obsoleteBuilt = true; body(0) }
            motion().currentPlayTime = 40
            val outgoing = host.getChildAt(0)
            assertEquals(0.125f, outgoing.alpha, 0.00001f)
            host.show(-1, true) { body(0xff66558e.toInt()) }
            assertEquals(0.125f, outgoing.alpha, 0.00001f)
            motion().currentPlayTime = 115
            val entered = host.getChildAt(0)
            val alpha = entered.alpha
            val offset = entered.translationY
            assertTrue(!obsoleteBuilt && entered !== outgoing && offset < 0f)
            host.show(1, true) { body(0xff4f378a.toInt()) }
            assertEquals(alpha, entered.alpha, 0f)
            assertEquals(offset, entered.translationY, 0f)
            motion().end()
            assertEquals(1f, host.getChildAt(0).alpha, 0f)
            assertEquals(0f, host.getChildAt(0).translationY, 0f)
        }
        context.openFileOutput("page-motion.png", Context.MODE_PRIVATE).use {
            assertTrue(frames.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        context.openFileOutput("page-motion.csv", Context.MODE_PRIVATE).use {
            it.write(timeline.toString().toByteArray())
        }
    }

    @Test
    fun builtinMaterialActionPixels() {
        instrumentation.runOnMainSync {
            for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                val config = Configuration(context.resources.configuration)
                config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
                val theme = ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme)
                val actions = listOf(
                    M3.attr.materialButtonTonalStyle to BuiltinMaterialActions.tonal(theme),
                    M3.attr.materialButtonOutlinedStyle to BuiltinMaterialActions.outlined(theme),
                    androidx.appcompat.R.attr.borderlessButtonStyle to BuiltinMaterialActions.text(theme),
                    M3.attr.materialIconButtonStyle to BuiltinMaterialActions.icon(theme, R.drawable.ic_add_24, "添加"),
                )
                for ((attr, actual) in actions) {
                    val reference = MaterialButton(theme, null, attr)
                    if (attr == M3.attr.materialIconButtonStyle) reference.setIconResource(R.drawable.ic_add_24)
                    else {
                        actual.text = "打开"
                        reference.text = actual.text
                    }
                    for (enabled in listOf(true, false)) {
                        fun pixels(button: MaterialButton): Bitmap {
                            button.isEnabled = enabled
                            button.measure(0, 0)
                            button.layout(0, 0, button.measuredWidth, button.measuredHeight)
                            button.jumpDrawablesToCurrentState()
                            val bitmap = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
                            button.draw(Canvas(bitmap))
                            return bitmap
                        }
                        val expected = pixels(reference)
                        val rendered = pixels(actual)
                        assertTrue("style=$attr mode=$mode enabled=$enabled", expected.sameAs(rendered))
                    }
                }
            }
        }
    }

    @Test
    fun stalePanelUpdateKeepsSettingsCommittedByAnotherPanel() {
        val base = originalCustomization.copy(
            displayMode = DesktopDisplayMode.Android,
            monochromeIcons = false,
            keepScreenOn = false,
        )
        store.save(base)
        val changes = ArrayList<DesktopCustomization>()
        val panel = onMain { panel(changes) }

        // Another settings window commits while the first panel still holds its old state.
        store.save(base.copy(keepScreenOn = true, displayMode = DesktopDisplayMode.Desktop))

        onMain {
            val toggle = requireNotNull(panelContentDescription(panel, "全图标纯色模式"))
            assertTrue(toggle is MaterialSwitch)
            toggle.performClick()
        }

        val saved = store.load()
        assertTrue("the panel's own toggle must persist", saved.monochromeIcons)
        assertTrue("settings committed by the other panel must survive the stale transform", saved.keepScreenOn)
        assertEquals(DesktopDisplayMode.Desktop, saved.displayMode)
        assertEquals(DesktopDisplayMode.Desktop, changes.last().displayMode)
        assertEquals(saved.monochromeIcons, changes.last().monochromeIcons)
        assertEquals(saved.keepScreenOn, changes.last().keepScreenOn)
    }

    @Test
    fun sameWidthUsesDisplayModeForNavigation() {
        store.save(originalCustomization.copy(displayMode = DesktopDisplayMode.Desktop))
        onMain {
            val settings = panel(mutableListOf())
            val density = settings.resources.displayMetrics.density
            fun panes(): Int {
                val width = (920 * density).toInt()
                val height = (565 * density).toInt()
                settings.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                settings.layout(0, 0, width, height)
                val body = settings.getChildAt(0) as ViewGroup
                return (0 until body.childCount).count {
                    val pane = body.getChildAt(it)
                    pane.visibility == View.VISIBLE && pane.width > 0 && pane.height > 0
                }
            }
            settings.openPage("Display")
            assertEquals(2, panes())
            assertFalse(settings.handleBack())
            store.save(originalCustomization.copy(displayMode = DesktopDisplayMode.Android))
            settings.applyBuiltinDisplayMode(DesktopDisplayMode.Android)
            assertEquals(1, panes())
            assertEquals("Display", settings.visiblePage())
            assertTrue(settings.handleBack())
            assertEquals(1, panes())
            assertFalse(settings.handleBack())
            settings.openPage("MobileApps")
            assertEquals("MobileApps", settings.visiblePage())
            store.save(originalCustomization.copy(displayMode = DesktopDisplayMode.Desktop))
            settings.applyBuiltinDisplayMode(DesktopDisplayMode.Desktop)
            assertEquals("Desktop", settings.visiblePage())
            assertEquals(2, panes())
        }
    }

    @Test
    fun stalePanelDisplayCallbacksReportLatestModeFromStore() {
        val base = originalCustomization.copy(displayMode = DesktopDisplayMode.Android)
        store.save(base)
        val changes = ArrayList<DesktopCustomization>()
        val panel = onMain { panel(changes) }
        val fontPanel = onMain { panel(changes) }
        onMain {
            renderCategory(panel, "Display")
            renderCategory(fontPanel, "Display")
        }

        // Another settings window switches the desktop profile while this panel stays stale.
        store.save(base.copy(displayMode = DesktopDisplayMode.Desktop))

        onMain { selectChoice(panel, "Windows 桌面 DPI 缩放", 15) }
        assertEquals(
            "DPI callback must carry the store's latest display mode",
            DesktopDisplayMode.Desktop,
            changes.last().displayMode,
        )
        assertEquals(DesktopDisplayMode.Desktop, store.load().displayMode)
        assertEquals(150, GlobalUiScale.scale(context, DesktopDisplayMode.Desktop))

        onMain { selectChoice(fontPanel, "Windows 桌面 文字大小", 8) }
        assertEquals(
            "font callback must carry the store's latest display mode",
            DesktopDisplayMode.Desktop,
            changes.last().displayMode,
        )
        assertEquals(120, GlobalUiScale.font(context, DesktopDisplayMode.Desktop))
    }

    private fun panel(changes: MutableList<DesktopCustomization>): DesktopSettingsPanel =
        DesktopSettingsPanel(
            context = themedContext,
            store = store,
            onCustomizationChanged = { changes.add(it) },
            onPickWallpaper = {},
            onAddDesktopWidget = {},
            onShowAppWidgetPicker = {},
            shortcutStore = DesktopShortcutStore(context),
            onShortcutsChanged = {},
            dialogHost = noDialogs,
            onManageFileApplications = {},
        )

    private fun renderCategory(panel: DesktopSettingsPanel, name: String) {
        val categoryType = Class.forName("io.github.androiddesktop.DesktopSettingsPanel\$Category")
        val category = categoryType.enumConstants.first { (it as Enum<*>).name == name }
        val method = DesktopSettingsPanel::class.java.declaredMethods.first {
            it.name == "renderCategory" && it.parameterCount == 4
        }.apply { isAccessible = true }
        method.invoke(panel, category, false, 1, null)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, 1080, 1920)
    }

    private fun selectChoice(panel: DesktopSettingsPanel, name: String, position: Int) {
        val fields = ArrayList<View>()
        panel.findViewsWithText(fields, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        fields.filterIsInstance<DesktopDropdownField>().single().onItemSelected(position)
    }

    private fun panelContentDescription(panel: View, description: String): View? {
        if (panel.contentDescription?.toString() == description) return panel
        if (panel is ViewGroup) {
            for (index in 0 until panel.childCount) {
                panelContentDescription(panel.getChildAt(index), description)?.let { return it }
            }
        }
        return null
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }
}
