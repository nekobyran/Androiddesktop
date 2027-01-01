package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.net.Uri
import android.provider.Settings
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.MediaStartPanel
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.view.doOnDetach
import android.widget.FrameLayout
import android.widget.AbsListView
import android.widget.GridView
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.CompositePageTransformer
import androidx.viewpager2.widget.MarginPageTransformer
import androidx.viewpager2.widget.ViewPager2
import eightbitlab.com.blurview.BlurView
import eightbitlab.com.blurview.BlurViewFacade
import kotlin.math.abs
import kotlin.math.roundToInt
import io.github.androiddesktop.MainActivity.LauncherListAdapter
import io.github.androiddesktop.MainActivity.LauncherTileView
import io.github.androiddesktop.MainActivity.ResizableLauncherLayout

internal class DesktopActivityLauncherState {
    lateinit var launcherContentHost: FrameLayout
    lateinit var launcherAlphabetScroll: ScrollView
    lateinit var launcherCountView: TextView
    var launcherChromeBlurAnimator: ValueAnimator? = null
    var launcherEffectSource: View? = null
    var launcherScrollBlur: ((Boolean) -> Unit)? = null
    var launcherBlurSuspendedForScroll = false
    var launcherBlurRestoreRunnable: Runnable? = null
    var mobileDrawerBlurView: BlurView? = null
    var launchLens: eightbitlab.com.blurview.CroppedBlurView? = null
    var mobileDrawerBlurController: BlurViewFacade? = null
    var launcherAppsLoading = false
    var launcherAppsRefreshPending = false
    var launcherDataGeneration = 0
        var launcherIconRefreshPosted = false
    var launcherUnifiedResults: GridView? = null
    var launcherUnifiedEmpty: TextView? = null
    var launcherUnifiedAdapter: LauncherUnifiedAdapter? = null
    var launcherUnifiedVisible = false
    val isLauncherContentHostInitialized get() = ::launcherContentHost.isInitialized
    val isLauncherAlphabetScrollInitialized get() = ::launcherAlphabetScroll.isInitialized
    val isLauncherCountViewInitialized get() = ::launcherCountView.isInitialized
}

internal fun MainActivity.DesktopHost.buildLauncherPanel(): View {
    val desktopHost = this
    with(launcherState) {
        with(hostActivity) {
            val panel = ResizableLauncherLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                alpha = 0f
                val effects = customization.surfaces
                fun tint(color: Int, alpha: Int) =
                    ColorUtils.setAlphaComponent(color, (alpha * effects.backgroundOpacity + 50) / 100)
                val surfaceColor = when (customization.launcherSurfaceStyle) {
                    DesktopSurfaceStyle.Gaussian -> tint(Material3Tokens.Surface, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 72 else 196)
                    DesktopSurfaceStyle.Acrylic -> tint(Material3Tokens.SurfaceContainerHigh, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 108 else 220)
                    DesktopSurfaceStyle.Liquid -> Color.TRANSPARENT
                    DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
                    DesktopSurfaceStyle.Solid -> tint(Material3Tokens.SurfaceContainerHigh, 255)
                }
                background = if (customization.displayMode == DesktopDisplayMode.Android) {
                    // 移动抽屉固定高斯，不受桌面模式的 Solid / Transparent 影响；
                    // 半透明底让背后的真实模糊可见，同时保证正文对比度。
                    android.graphics.drawable.ColorDrawable(
                        tint(Material3Tokens.Surface, 96),
                    )
                } else if (launcherIsFullscreen()) {
                    android.graphics.drawable.ColorDrawable(surfaceColor)
                } else {
                    Material3Tokens.surface(
                        surfaceColor,
                        dp(30),
                        ColorUtils.setAlphaComponent(Material3Tokens.Outline, 72),
                        1,
                    )
                }
                val look = regionLook(SurfaceArea.Launcher, customization)
                if (look.image != null) {
                    background = wallpaperLayer(look, surfaceColor, effects.blurEnabled && look.blur, if (launcherIsFullscreen()) 0 else dp(30))
                    clipToOutline = true
                }
                launcherPanelPadding(this)
                isClickable = true
                elevation = if (launcherIsFullscreen()) 0f else dp(30).toFloat()
            }
            panel.layoutParams = launcherPanelLayoutParams()

            val fullscreenLauncher = launcherIsFullscreen()
            val mobileLauncher = customization.displayMode == DesktopDisplayMode.Android
            val wallpaperLauncher = fullscreenLauncher && !mobileLauncher
            val header = FrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
            }
            launcherCountView = text(hostActivity.desktopText("正在读取应用缓存…"), if (layoutMetrics.compactPhone) 10f else 12f, color = Material3Tokens.OnSurfaceVariant).apply {
                visibility = if (fullscreenLauncher) View.GONE else View.VISIBLE
            }
            header.addView(launcherCountView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                leftMargin = dp(6)
            })
            header.addView(ImageButton(this).apply {
                setImageResource(R.drawable.ic_close_24)
                imageTintList = ColorStateList.valueOf(if (wallpaperLauncher) Color.WHITE else Material3Tokens.OnSurface)
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(22))
                setPadding(dp(11), dp(11), dp(11), dp(11))
                contentDescription = hostActivity.desktopText("关闭启动台")
                minimumWidth = dp(44)
                minimumHeight = dp(44)
                alpha = if (wallpaperLauncher) 0.68f else 1f
                AppMotion.installPressFeedback(this)
                setOnClickListener { toggleLauncher(false) }
            }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(2) })
            panel.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply {
                topMargin = dp(if (fullscreenLauncher) 0 else 8)
                bottomMargin = dp(if (wallpaperLauncher) 20 else 8)
            })

            val panelWidthDp = if (fullscreenLauncher) {
                resources.displayMetrics.widthPixels / resources.displayMetrics.density
            } else {
                customization.launcherWindowWidthDp.toFloat()
            }
            val pillWidthDp = if (mobileLauncher) (panelWidthDp * 0.125f).coerceIn(148f, 340f)
                else (panelWidthDp - 96f).coerceIn(160f, if (launcherIsFullscreen()) 320f else 640f)
            val pillFillColor = if (wallpaperLauncher) {
                ColorUtils.setAlphaComponent(Color.WHITE, 26)
            } else {
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 150)
            }
            val pillStrokeColor = if (wallpaperLauncher) {
                ColorUtils.setAlphaComponent(Color.WHITE, 118)
            } else {
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 140)
            }
            val pillTextColor = if (wallpaperLauncher) Color.WHITE else Material3Tokens.OnSurface
            val pillHintColor = if (wallpaperLauncher) {
                ColorUtils.setAlphaComponent(Color.WHITE, 198)
            } else {
                ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 205)
            }

            val searchPill = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = Float.MAX_VALUE
                    setColor(pillFillColor)
                    setStroke(dp(1).coerceAtLeast(1), pillStrokeColor)
                }
                isClickable = true
                contentDescription = hostActivity.desktopText("Launchpad 搜索")
            }
            val searchGroup = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            searchGroup.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_search_24)
                setColorFilter(pillHintColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(if (layoutMetrics.compactPhone) 16 else 17), dp(if (layoutMetrics.compactPhone) 16 else 17)))
            launcherSearchInput = EditText(this).apply {
                setSingleLine(true)
                imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                    android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
                background = null
                hint = hostActivity.desktopText("搜索")
                textSize = if (layoutMetrics.compactPhone) 14f else 15f
                includeFontPadding = false
                minHeight = 0
                minimumHeight = 0
                gravity = Gravity.CENTER
                setTextColor(pillTextColor)
                setHintTextColor(pillHintColor)
                setPadding(dp(6), 0, dp(2), 0)
                maxWidth = dp((pillWidthDp - 46f).toInt().coerceAtLeast(72))
                contentDescription = "androiddesktop-launchpad-search"
                if (launcherQuery.isNotEmpty()) {
                    setText(launcherQuery)
                    setSelection(text?.length ?: 0)
                }
            }
            launcherSearchInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val query = s?.toString().orEmpty()
                    launcherSearchInput.gravity = if (query.isEmpty()) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
                    launcherSearchRunnable?.let { task -> launcherSearchInput.removeCallbacks(task) }
                    val task = Runnable { refreshLauncherApps(query) }
                    launcherSearchRunnable = task
                    launcherSearchInput.postDelayed(task, 24L)
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
            searchGroup.addView(launcherSearchInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            searchPill.addView(searchGroup, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            searchPill.setOnClickListener {
                launcherSearchInput.requestFocus()
                getSystemService(InputMethodManager::class.java)?.showSoftInput(launcherSearchInput, InputMethodManager.SHOW_IMPLICIT)
            }
            // 对照参考做成细条后，胶囊只有 ~22dp 高，这里把整条 header（44dp）也变成搜索热区。
            header.isClickable = true
            header.setOnClickListener {
                launcherSearchInput.requestFocus()
                getSystemService(InputMethodManager::class.java)?.showSoftInput(launcherSearchInput, InputMethodManager.SHOW_IMPLICIT)
            }
            header.addView(searchPill, FrameLayout.LayoutParams(dp(pillWidthDp.toInt()), dp(if (mobileLauncher) 24 else 36), Gravity.CENTER))
            if (customization.displayMode == DesktopDisplayMode.Android) {
                mobileLibrary.bindSearch(launcherSearchInput)
                panel.addView(mobileLibrary.buildControls())
            }
            desktopHost.bindLauncherUnifiedSearch(launcherSearchInput)

            launcherContentHost = FrameLayout(this)
            launcherPagedAdapter = LauncherPagedGridAdapter(
                rowsProvider = { launchGridRows() },
                columnsProvider = { launchGridColumns() },
                surfaceStyleProvider = { customization.launcherSurfaceStyle },
                fullscreenProvider = { launcherIsFullscreen() },
                tileFactory = { app, existing ->
                    (existing as? LauncherTileView)?.also { it.bind(app) } ?: LauncherTileView().apply { bind(app) }
                },
            )
            launcherPager = ViewPager2(this).apply {
                orientation = ViewPager2.ORIENTATION_HORIZONTAL
                offscreenPageLimit = 1
                adapter = launcherPagedAdapter
                (getChildAt(0) as? RecyclerView)?.apply {
                    clipToPadding = false
                    if (mobileLauncher) setPadding(dp(18), dp(6), dp(18), dp(6))
                    overScrollMode = View.OVER_SCROLL_NEVER
                }
                val pageTransformer = CompositePageTransformer().apply {
                    addTransformer(MarginPageTransformer(dp(12)))
                    if (!AppMotion.reducedMotion(hostActivity)) {
                        addTransformer { page, position ->
                            val distance = abs(position).coerceIn(0f, 1f)
                            val scale = 1f - 0.035f * distance
                            page.scaleX = scale
                            page.scaleY = scale
                            page.alpha = 1f - 0.12f * distance
                        }
                    }
                }
                if (mobileLauncher) setPageTransformer(pageTransformer)
                registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageScrollStateChanged(state: Int) {
                        val moving = state != ViewPager2.SCROLL_STATE_IDLE
                        launcherPagedAdapter.setScrolling(moving)
                        if (launcherPager.isShown) desktopHost.onLauncherScrollChanged(moving)
                    }

                    override fun onPageSelected(position: Int) {
                        updateLauncherPageIndicator(position)
                        Log.i("AndroiddesktopLauncher", "pageSelected position=$position pages=${launcherPagedAdapter.itemCount}")
                    }
                })
            }
            launcherListAdapter = LauncherListAdapter()
            launcherList = GridView(this).apply {
                numColumns = if (mobileLauncher) GridView.AUTO_FIT else customization.launcherColumns.coerceIn(1, 12)
                if (mobileLauncher) setColumnWidth(dp(76))
                horizontalSpacing = dp(if (mobileLauncher) 4 else 6)
                verticalSpacing = dp(4)
                stretchMode = GridView.STRETCH_COLUMN_WIDTH
                gravity = Gravity.TOP
                selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                clipToPadding = false
                if (mobileLauncher) setPadding(dp(4), dp(4), dp(4), dp(8))
                else setPadding(0, 0, dp(52), 0)
                adapter = launcherListAdapter
                setOnScrollListener(object : AbsListView.OnScrollListener {
                    override fun onScrollStateChanged(view: AbsListView, state: Int) {
                        if (view.isShown) desktopHost.onLauncherScrollChanged(state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE)
                    }

                    override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) = Unit
                })
            }
            launcherAlphabetNav = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
            launcherAlphabetScroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = false
                background = Material3Tokens.surface(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 148), dp(22))
                addView(launcherAlphabetNav, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            }
            val alphabeticalLayer = FrameLayout(this).apply {
                addView(launcherList, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                addView(launcherAlphabetScroll, FrameLayout.LayoutParams(dp(48), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END).apply {
                    topMargin = dp(6)
                    bottomMargin = dp(6)
                })
            }
            launcherContentHost.addView(launcherPager, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            launcherContentHost.addView(alphabeticalLayer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            desktopHost.installLauncherUnifiedSearch(launcherContentHost)
            panel.addView(launcherContentHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

            launcherPageIndicator = text("", 10f, color = Material3Tokens.OnSurfaceVariant).apply { gravity = Gravity.CENTER }
            panel.addView(launcherPageIndicator, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            if (mobileLauncher) panel.addView(
                text(
                    if (mobileLauncher) hostActivity.desktopText("点击打开 · 长按可添加到 Dock 或拖到桌面") else hostActivity.desktopText("点击打开 · 长按：卸载 / 重命名 / 更换图标 / 添加到 Dock"),
                    if (layoutMetrics.compactPhone) 9f else 10.5f,
                    color = Material3Tokens.OnSurfaceVariant,
                ).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) },
            )
            updateLauncherLayoutMode()
            return panel
        }
    }
}

private fun MainActivity.DesktopHost.launchGridColumns(): Int = with(hostActivity) {
    if (customization.displayMode == DesktopDisplayMode.Android) return customization.launcherColumns
    val width = resources.displayMetrics.widthPixels / resources.displayMetrics.density
    val available = if (launcherIsFullscreen()) width - maxOf(72f, width * 0.20f)
        else minOf(width - 48f, customization.launcherWindowWidthDp.toFloat()) - 108f
    (available / (customization.launcherIconSizeDp + 32)).toInt().coerceIn(1, customization.launcherColumns)
}

private fun MainActivity.DesktopHost.launchGridRows(): Int = with(hostActivity) {
    if (customization.displayMode == DesktopDisplayMode.Android) return customization.launcherRows
    if (!launcherIsFullscreen()) return minOf(3, customization.launcherRows)
    val height = resources.displayMetrics.heightPixels / resources.displayMetrics.density
    val available = height - 126f - (height * 0.14f).coerceIn(96f, 144f)
    (available / (customization.launcherIconSizeDp + 64)).toInt().coerceIn(1, customization.launcherRows)
}

internal fun MainActivity.DesktopHost.launcherPanelLayoutParams(): FrameLayout.LayoutParams {
    with(hostActivity) {
        if (launcherIsFullscreen()) {
            return FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        }
        val availableWidth = resources.displayMetrics.widthPixels - dp(48)
        val availableHeight = resources.displayMetrics.heightPixels - dp(48)
        return FrameLayout.LayoutParams(
            dp(customization.launcherWindowWidthDp).coerceAtMost(availableWidth),
            dp(customization.launcherWindowHeightDp).coerceAtMost(availableHeight),
            Gravity.CENTER,
        )
    }
}

private fun MainActivity.DesktopHost.updateLauncherLayoutMode() {
    with(launcherState) {
        with(hostActivity) {
            if (!isLauncherPagerInitialized || !isLauncherListInitialized) return
            if (launcherUnifiedVisible) {
                restoreLauncherScrollBlur()
                launcherPager.visibility = View.GONE
                launcherList.visibility = View.GONE
                if (isLauncherAlphabetScrollInitialized) launcherAlphabetScroll.visibility = View.GONE
                if (isLauncherPageIndicatorInitialized) {
                    launcherPageIndicator.visibility = View.GONE
                    launcherPageIndicator.text = ""
                }
                return
            }
            launcherUnifiedResults?.visibility = View.GONE
            launcherUnifiedEmpty?.visibility = View.GONE
            val mobile = customization.displayMode == DesktopDisplayMode.Android
            val grid = !mobile && customization.launcherLayoutMode == DesktopLauncherLayoutMode.PagedGrid
            if (grid != (launcherPager.visibility == View.VISIBLE)) restoreLauncherScrollBlur()
            launcherPager.visibility = if (grid) View.VISIBLE else View.GONE
            launcherList.numColumns = if (mobile) GridView.AUTO_FIT else customization.launcherColumns.coerceIn(1, 12)
            if (mobile) launcherList.setColumnWidth(dp(76))
            launcherList.visibility = if (grid) View.GONE else View.VISIBLE
            if (isLauncherAlphabetScrollInitialized) launcherAlphabetScroll.visibility = if (grid || mobile) View.GONE else View.VISIBLE
            if (!grid && !mobile) rebuildLauncherAlphabetNav()
            if (isLauncherPageIndicatorInitialized) launcherPageIndicator.visibility = if (grid) View.VISIBLE else View.GONE
        }
    }
}

internal fun MainActivity.DesktopHost.refreshLauncherApps(query: String = "") {
    with(launcherState) {
        with(hostActivity) {
            launcherQuery = query
            val cached = launchableAppsCache
            if (cached == null) {
                val unifiedShown = renderLauncherUnifiedSearch(emptyList(), query)
                updateLauncherLayoutMode()
                if (!unifiedShown && isLauncherCountViewInitialized) launcherCountView.text = hostActivity.desktopText("正在读取应用缓存…")
                loadLauncherAppsAsync()
                return
            }
            renderLauncherApps(cached, query)
        }
    }
}

internal fun MainActivity.DesktopHost.loadLauncherAppsAsync(refreshAfterCurrentScan: Boolean = false) {
    with(launcherState) {
        with(hostActivity) {
            if (launcherAppsLoading) {
                launcherAppsRefreshPending = launcherAppsRefreshPending || refreshAfterCurrentScan
                return
            }
            if (isFinishing || isDestroyed || launcherStateExecutor.isShutdown) return
            launcherAppsLoading = true
            val firstScreenItemCount = launcherFirstScreenItemCount()
            launcherStateExecutor.execute {
                val started = SystemClock.elapsedRealtimeNanos()
                val cached = launcherRepository.loadCached()
                if (cached.apps.isNotEmpty()) {
                    prepareLauncherFirstScreen(cached.apps, firstScreenItemCount)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) publishLauncherSnapshot(withInternalLauncherApps(cached.apps), cached.records, "cache")
                    }
                    // 需求 04：先让缓存秒开，再立刻用固定线程池并行预取图标（磁盘缓存已存在则直接命中）。
                    iconPreloader.preloadAll(cached.apps)
                }
                val fresh = runCatching { launcherRepository.reconcileAll(cached.records) }
                    .onFailure { Log.e("AndroiddesktopLauncher", "Launcher reconciliation failed", it) }
                    .getOrElse { cached }
                val changed = (cached.records.keys + fresh.records.keys).filter { key ->
                    cached.records[key]?.sourceModifiedMs != fresh.records[key]?.sourceModifiedMs
                }
                iconPreloader.invalidatePackages(changed)
                val profiles = desktopProfileApps.loadSnapshot()
                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                Log.i("AndroiddesktopPerf", "launcherReconcileMs=${"%.2f".format(elapsedMs)} apps=${fresh.apps.size} cached=${cached.apps.size}")
                // 应用列表读取完成后，把新增/变更应用的图标一次性并发预取并落盘。
                iconPreloader.preloadAll(fresh.apps)
                runOnUiThread {
                    launcherAppsLoading = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    applyLauncherProfiles(profiles)
                    publishLauncherSnapshot(withInternalLauncherApps(fresh.apps), fresh.records, "reconcile")
                    if (launcherAppsRefreshPending) {
                        launcherAppsRefreshPending = false
                        loadLauncherAppsAsync()
                    }
                }
            }
        }
    }
}

/**
 * Cold-start hydration uses committed icon files only, on a worker thread.
 * Missing entries stay on the existing asynchronous PackageManager refresh path.
 */
private fun MainActivity.DesktopHost.prepareLauncherFirstScreen(systemApps: List<DesktopApp>, firstScreenItemCount: Int) {
    with(hostActivity) {
        val visibleApps = withInternalLauncherApps(systemApps).filter(::mobileAppVisible)
        val alphabetized = customization.displayMode == DesktopDisplayMode.Android ||
            customization.launcherLayoutMode == DesktopLauncherLayoutMode.AlphabeticalList
        val ordered = if (alphabetized) {
            visibleApps.sortedWith(compareBy<DesktopApp>({ launcherAlphabetKey(it) }, { it.label.lowercase() }))
        } else {
            visibleApps
        }
        val firstScreen = ordered.take(firstScreenItemCount)
        if (firstScreen.isEmpty()) return
        val before = iconCache.size
        iconPreloader.prepareCachedOnly(firstScreen)
        Log.i(
            "AndroiddesktopPerf",
            "launcherIconHydrate requested=${firstScreen.size} loaded=${iconCache.size - before} cached=${iconCache.size}",
        )
    }
}

private fun MainActivity.DesktopHost.launcherFirstScreenItemCount(): Int {
    with(launcherState) {
        with(hostActivity) {
            if (customization.displayMode == DesktopDisplayMode.Android) {
                val spacing = dp(4)
                val columnWidth = dp(76)
                val fallbackWidth = resources.displayMetrics.widthPixels -
                    2 * dp(12) - desktopSafeInsets.left - desktopSafeInsets.right - dp(8)
                val availableWidth = when {
                    isLauncherListInitialized && launcherList.width > 0 ->
                        launcherList.width - launcherList.paddingLeft - launcherList.paddingRight
                    isLauncherContentHostInitialized && launcherContentHost.width > 0 ->
                        launcherContentHost.width - dp(8)
                    else -> fallbackWidth
                }.coerceAtLeast(columnWidth)
                val columns = ((availableWidth + spacing) / (columnWidth + spacing)).coerceAtLeast(1)
                val rowHeight = maxOf(dp(108), dp(72) + (32f * resources.displayMetrics.scaledDensity).roundToInt())
                val fallbackHeight = resources.displayMetrics.heightPixels -
                    dp(150) - desktopSafeInsets.top - desktopSafeInsets.bottom
                val availableHeight = when {
                    isLauncherListInitialized && launcherList.height > 0 -> launcherList.height
                    isLauncherContentHostInitialized && launcherContentHost.height > 0 -> launcherContentHost.height
                    else -> fallbackHeight
                }.coerceAtLeast(rowHeight)
                return columns * (availableHeight / rowHeight).coerceAtLeast(1)
            }
            if (customization.launcherLayoutMode == DesktopLauncherLayoutMode.AlphabeticalList) {
                val fallbackHeight = resources.displayMetrics.heightPixels -
                    dp(150) - desktopSafeInsets.top - desktopSafeInsets.bottom
                val availableHeight = when {
                    isLauncherListInitialized && launcherList.height > 0 -> launcherList.height
                    isLauncherContentHostInitialized && launcherContentHost.height > 0 -> launcherContentHost.height
                    else -> fallbackHeight
                }.coerceAtLeast(dp(64))
                return (availableHeight / dp(64)).coerceAtLeast(1)
            }
            val rows = launchGridRows()
            val columns = launchGridColumns()
            return rows * columns
        }
    }
}

internal fun MainActivity.DesktopHost.publishLauncherSnapshot(
    apps: List<DesktopApp>,
    records: Map<String, LauncherAppRepository.Record>,
    source: String,
) {
    with(launcherState) {
        with(hostActivity) {
            launchableAppsCache = apps
            syncRunningAppLabels(apps)
            ensureDefaultPinnedDockApps()
            launcherRecords = records
            launcherDataGeneration++
            launcherRenderedGeneration = -1
            renderLauncherApps(apps, launcherQuery)
            refreshPinnedDockApps()
            refreshDockLayout()
            if (isDesktopItemHostInitialized) {
                desktopItemHost.refresh()
            }
            prewarmLauncherIcons(apps)
            Log.d("AndroiddesktopLauncher", "launcher snapshot source=$source generation=$launcherDataGeneration apps=${apps.size}")
        }
    }
}

internal fun MainActivity.DesktopHost.renderLauncherApps(allApps: List<DesktopApp>, query: String) {
    with(launcherState) {
        with(hostActivity) {
            if (!isLauncherPagedAdapterInitialized || !isLauncherListAdapterInitialized) return
            val normalized = query.trim().lowercase()
            if (normalized.isEmpty() && launcherRenderedGeneration == launcherDataGeneration &&
                launcherRenderedQuery == normalized
            ) return
            val candidates = allApps.filter(::mobileAppVisible)
            val visible = if (customization.displayMode == DesktopDisplayMode.Android) {
                mobileLibrary.filter(candidates, normalized)
            } else if (normalized.isEmpty()) candidates else candidates.filter { app ->
                app.label.lowercase().contains(normalized) || app.packageName.lowercase().contains(normalized)
            }
            launcherPagedAdapter.submit(visible)
            launcherListAdapter.submit(visible)
            launcherRenderedGeneration = launcherDataGeneration
            launcherRenderedQuery = normalized
            val unifiedShown = renderLauncherUnifiedSearch(visible, query)
            if (!unifiedShown) {
                launcherCountView.text = if (normalized.isEmpty()) hostActivity.desktopText("%d 个可启动应用").format(visible.size)
                    else hostActivity.desktopText("%d / %d 个应用").format(visible.size, candidates.size)
            }
            updateLauncherLayoutMode()
            if (!unifiedShown) {
                if (isLauncherPagerInitialized) launcherPager.setCurrentItem(0, false)
                updateLauncherPageIndicator(0)
            }
        }
    }
}

private fun MainActivity.DesktopHost.updateLauncherPageIndicator(page: Int) {
    with(hostActivity) {
        if (!isLauncherPageIndicatorInitialized || !isLauncherPagedAdapterInitialized) return
        if (launcherState.launcherUnifiedVisible) return
        val pages = launcherPagedAdapter.itemCount
        val selected = page.coerceIn(0, (pages - 1).coerceAtLeast(0))
        launcherPageIndicator.text = if (pages <= 1) "" else (0 until pages).joinToString("  ") { if (it == selected) "●" else "○" }
        launcherPageIndicator.contentDescription = if (pages <= 1) hostActivity.desktopText("单页启动台") else "启动台第 ${selected + 1} 页，共 $pages 页"
    }
}

internal fun MainActivity.DesktopHost.launcherAlphabetKey(app: DesktopApp): Char {
    with(hostActivity) {
        val labelInitial = app.label.trim().firstOrNull()?.uppercaseChar()
        if (labelInitial != null && labelInitial in 'A'..'Z') return labelInitial
        val packageInitial = app.packageName.substringAfterLast('.').firstOrNull()?.uppercaseChar()
        return packageInitial?.takeIf { it in 'A'..'Z' } ?: '#'
    }
}

internal fun MainActivity.DesktopHost.rebuildLauncherAlphabetNav() {
    with(hostActivity) {
        if (!isLauncherAlphabetNavInitialized || !isLauncherListAdapterInitialized || !isLauncherListInitialized) return
        launcherAlphabetNav.removeAllViews()
                val alphabet = launcherListAdapter.alphabet()
        alphabet.forEach { initial ->
            launcherAlphabetNav.addView(text(initial.toString(), 11f, bold = true, color = Material3Tokens.OnSurfaceVariant).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                contentDescription = "跳转到 $initial"
                isClickable = true
                isFocusable = true
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(18))
                AppMotion.installPressFeedback(this)
                setOnClickListener {
                    val position = launcherListAdapter.positionForLetter(initial)
                                        if (position >= 0) {
                        Log.i("AndroiddesktopLauncher", "alphabetJump letter=$initial position=$position")
                        launcherList.smoothScrollToPosition(position)
                    }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
                }
    }
}

internal fun MainActivity.DesktopHost.roundedLauncherIconView(sizeDp: Int): ImageView = with(hostActivity) {
    ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        clipToOutline = false
        background = null
        imageTintList = null
        alpha = 1f
        setPadding(dp(2), dp(2), dp(2), dp(2))
    }
}

internal fun MainActivity.DesktopHost.bindLauncherActions(target: View, app: DesktopApp, launchAnchor: View) {
    with(hostActivity) {
        var lastClickAt = 0L
        var dragTouchX = 0
        var dragTouchY = 0
        val mobile = customization.displayMode == DesktopDisplayMode.Android
        fun menu() {
            if (mobile) showMobileLauncherItemMenu(app, target)
            else showLauncherItemMenu(app, target)
        }
        target.setOnContextClickListener {
            menu()
            true
        }
        run {
            val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
            var downRawX = 0f
            var downRawY = 0f
            var longPressReady = false
            var dragStarted = false
            var touchActive = false
            fun resetGesture() {
                longPressReady = false
                dragStarted = false
                touchActive = false
                target.parent?.requestDisallowInterceptTouchEvent(false)
            }
            target.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        touchActive = true
                        longPressReady = false
                        dragStarted = false
                        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE && event.isButtonPressed(MotionEvent.BUTTON_PRIMARY))
                            target.parent?.requestDisallowInterceptTouchEvent(true)
                        downRawX = event.rawX
                        downRawY = event.rawY
                        val origin = IntArray(2).also(launchAnchor::getLocationOnScreen)
                        dragTouchX = (event.rawX - origin[0]).roundToInt().coerceIn(0, launchAnchor.width)
                        dragTouchY = (event.rawY - origin[1]).roundToInt().coerceIn(0, launchAnchor.height)
                        view.animate().scaleX(MotionTokens.PressScale).scaleY(MotionTokens.PressScale)
                            .setDuration(AppMotion.duration(this, MotionTokens.PressMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if ((longPressReady || (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE &&
                                event.isButtonPressed(MotionEvent.BUTTON_PRIMARY))) && !dragStarted) {
                            val dx = event.rawX - downRawX
                            val dy = event.rawY - downRawY
                            if (dx * dx + dy * dy > touchSlop * touchSlop) {
                                // 长按后继续移动才进入系统拖拽；只长按不移动则保留菜单。
                                dragStarted = startMobileDrawerDrag(
                                    target = target,
                                    app = app,
                                    launchAnchor = launchAnchor,
                                    dragTouchX = dragTouchX,
                                    dragTouchY = dragTouchY,
                                )
                            }
                        }
                        if (dragStarted) return@setOnTouchListener true
                    }
                    MotionEvent.ACTION_UP -> {
                        val showMenu = longPressReady && !dragStarted
                        view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(AppMotion.duration(this, MotionTokens.PressMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                        resetGesture()
                        if (showMenu) {
                            menu()
                            return@setOnTouchListener true
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(AppMotion.duration(this, MotionTokens.PressMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                        resetGesture()
                    }
                }
                false
            }
            target.setOnLongClickListener {
                if (!touchActive) {
                    // 无障碍长按没有后续触摸事件，直接弹出菜单。
                    menu()
                } else {
                    longPressReady = true
                    // GridView 会在移动超过阈值时接管滚动；长按成立后先锁住父级，
                    // 让后续移动用于拖到桌面而不是把抽屉滚走。
                    target.parent?.requestDisallowInterceptTouchEvent(true)
                    target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                true
            }
        }
        target.setOnClickListener {
            if (customization.doubleClickOpen) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastClickAt > 420L) {
                    lastClickAt = now
                    return@setOnClickListener
                }
                lastClickAt = 0L
            }
            openAppFromChrome(app, launchAnchor)

        }
    }
}

private fun MainActivity.DesktopHost.startMobileDrawerDrag(
    target: View,
    app: DesktopApp,
    launchAnchor: View,
    dragTouchX: Int,
    dragTouchY: Int,
): Boolean {
    val started = target.startDragAndDrop(
        ClipData("app", arrayOf("application/vnd.androiddesktop.app"), ClipData.Item(app.instanceKey)),
        object : View.DragShadowBuilder(launchAnchor) {
            override fun onProvideShadowMetrics(size: android.graphics.Point, touch: android.graphics.Point) {
                super.onProvideShadowMetrics(size, touch)
                touch.set(dragTouchX, dragTouchY)
            }
        },
        MobileDrawerDrag(app, launchAnchor.width * .5f - dragTouchX, launchAnchor.height * .5f - dragTouchY, launchAnchor.width),
        0,
    )
    if (started && isLauncherPanelInitialized) {
        if (isLauncherSearchInputInitialized && launcherSearchInput.hasFocus()) {
            hostActivity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(launcherSearchInput.windowToken, 0)
            launcherSearchInput.clearFocus()
        }
        if (customization.displayMode == DesktopDisplayMode.Android) {
            disableMobileDrawerBlurForDrag()
            restoreDesktopChromeAfterLauncher()
        } else {
            applyLauncherBlur(false, animate = false)
            restoreDesktopChromeAfterLauncher()
            dockState.edgeRevealed = true
            updateDockAutoVisibility()
        }
        // 拖拽源必须在整个拖拽期间保持 attached；只把抽屉淡到近乎透明，
        // 真正的关闭交给落点接收后的 ACTION_DRAG_ENDED。
        launcherPanel.animate().cancel()
        AppMotion.cancel(launcherPanel)
        launcherPanel.animate().alpha(0f)
            .setDuration(AppMotion.duration(hostActivity, MotionTokens.PressMs)).start()
    }
    return started
}

private fun MainActivity.DesktopHost.showMobileLauncherItemMenu(app: DesktopApp, anchor: View) {
    with(hostActivity) {
        val builtIn = isHostedToolApp(app)
        val localApp = app.userId == android.os.Process.myUid() / 100_000
        val items = mutableListOf<KotlinDesignActionMenu.Item>()
        items += KotlinDesignActionMenu.Item(1, hostActivity.desktopText("打开"), iconRes = R.drawable.ic_open_24) {
            openAppFromChrome(app, anchor)
        }
        items += KotlinDesignActionMenu.Item(6, hostActivity.desktopText("添加到桌面"), iconRes = R.drawable.ic_desktop_24) {
            hideLauncher(onHidden = { addLauncherAppToDesktop(app) })
        }
        val pinned = app.instanceKey in pinnedDockIdentities
        items += KotlinDesignActionMenu.Item(24, if (pinned) hostActivity.desktopText("从 Dock 移除") else hostActivity.desktopText("添加到 Dock"), iconRes = R.drawable.ic_pin_24) {
            togglePinnedDockApp(app)
        }
        items += mobileLibrary.menuItems(app)
        val customize = buildList {
            if (builtIn && defaultBuiltinDesktopApps().any { it.instanceKey == app.instanceKey }) {
                add(KotlinDesignActionMenu.Item(21, hostActivity.desktopText("重命名"), iconRes = R.drawable.ic_edit_24) {
                    hideLauncher(onHidden = { renameBuiltinApp(app) })
                })
            } else if (!builtIn && localApp) {
                add(KotlinDesignActionMenu.Item(22, hostActivity.desktopText("重命名"), iconRes = R.drawable.ic_edit_24) {
                    hideLauncher(onHidden = { renameLauncherApp(app) })
                })
                add(KotlinDesignActionMenu.Item(23, hostActivity.desktopText("更换图标"), iconRes = R.drawable.ic_wallpaper_24) {
                    pickLauncherIcon(app)
                })
            }
        }
        if (customize.isNotEmpty()) items += KotlinDesignActionMenu.Item(20, hostActivity.desktopText("个性化"), iconRes = R.drawable.ic_edit_24, children = customize)
        if (!builtIn && localApp) {
            items += KotlinDesignActionMenu.Item(8, hostActivity.desktopText("应用信息"), iconRes = R.drawable.ic_info_24) {
                hideLauncher(onHidden = {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${app.packageName}"),
                        ),
                    )
                })
            }
            items += KotlinDesignActionMenu.Item(4, hostActivity.desktopText("卸载"), iconRes = R.drawable.ic_delete_24, destructive = true) {
                hideLauncher(onHidden = { uninstallLauncherApp(app) })
            }
        }
        KotlinDesignActionMenu.show(anchor, items, Gravity.CENTER)
    }
}

private fun MainActivity.DesktopHost.showLauncherItemMenu(app: DesktopApp, anchor: View) {
    with(hostActivity) {
        val builtIn = isHostedToolApp(app)
        val localApp = app.userId == android.os.Process.myUid() / 100_000
        val items = mutableListOf<KotlinDesignActionMenu.Item>()
        items += KotlinDesignActionMenu.Item(6, hostActivity.desktopText("添加到桌面"), iconRes = R.drawable.ic_desktop_24) { addLauncherAppToDesktop(app) }
        items += KotlinDesignActionMenu.Item(1, if (app.instanceKey in pinnedDockIdentities) hostActivity.desktopText("从 Dock 移除") else hostActivity.desktopText("添加到 Dock"), iconRes = R.drawable.ic_pin_24) { togglePinnedDockApp(app) }
        if (builtIn && defaultBuiltinDesktopApps().any { it.instanceKey == app.instanceKey }) {
            items += KotlinDesignActionMenu.Item(2, hostActivity.desktopText("重命名"), iconRes = R.drawable.ic_edit_24) { hideLauncher(onHidden = { renameBuiltinApp(app) }) }
        }
        if (!builtIn && (localApp || launcherRepository.cloneApps().any { it.instanceKey == app.instanceKey })) {
            items += KotlinDesignActionMenu.Item(5, getString(R.string.clone_create), iconRes = R.drawable.ic_copy_24) { hideLauncher(onHidden = { createAppClone(app) }) }
            items += KotlinDesignActionMenu.Item(2, hostActivity.desktopText("重命名"), iconRes = R.drawable.ic_edit_24) { hideLauncher(onHidden = { renameLauncherApp(app) }) }
            if (localApp) {
                items += KotlinDesignActionMenu.Item(3, hostActivity.desktopText("更换图标"), iconRes = R.drawable.ic_wallpaper_24) { pickLauncherIcon(app) }
                items += KotlinDesignActionMenu.Item(4, hostActivity.desktopText("卸载"), iconRes = R.drawable.ic_delete_24, destructive = true) { uninstallLauncherApp(app) }
            }
        }
        KotlinDesignActionMenu.show(anchor, items, Gravity.CENTER)
    }
}

/**
 * 启动台长按「添加到桌面」：已经在桌面根层时只提示、不重复添加；
 * 否则放进桌面网格的第一个空格子。
 */
internal fun MainActivity.DesktopHost.addLauncherAppToDesktop(app: DesktopApp) {
    with(hostActivity) {
        if (!isDesktopItemHostInitialized) return
        val exists = desktopItemStore.load().any { record ->
            record.parentFolderId == null && record.kind == DesktopItemKind.App &&
                record.packageName == app.packageName && record.userId == app.userId
        }
        if (exists) {
            DesktopFeedback.show(rootLayer, "「${app.label}」已在桌面")
            return
        }
        if (customization.displayMode == DesktopDisplayMode.Android) {
            desktopItemHost.acceptAppDrop(app, 0f, 0f)
            return
        }
        val position = desktopItemHost.firstFreeDesktopCell()
        if (position == null) {
            DesktopFeedback.show(rootLayer, "桌面已满，无法添加「${app.label}」", longDuration = true)
            return
        }
        val id = desktopItemStore.addApp(app, null, position.first, position.second)
        desktopItemHost.refresh(animate = true, popId = id)
        DesktopFeedback.show(rootLayer, "已添加到桌面：${app.label}")
    }
}

internal fun MainActivity.DesktopHost.showDesktopItemProperties(record: DesktopItemRecord) {
    with(hostActivity) {
        val icon = desktopItemStore.iconDrawable(record.id) ?: if (record.kind == DesktopItemKind.App) {
            val app = resolveAppIdentity(DesktopCoreNative.desktopAppIdentity(record.packageName, record.userId))
            app?.let { resolveLauncherIconFast(it) }
        } else {
            androidx.appcompat.content.res.AppCompatResources.getDrawable(this, DesktopFileIcons.iconRes(record.filePath.orEmpty()))
        }
        DesktopItemProperties(
            context = this,
            host = this,
            record = record,
            icon = icon,
            onChooseIcon = { image ->
                val targetProfile = desktopItemStore.profile
                officeFilePicker.open(hostActivity.desktopText("选择图标"), BuiltinMediaKind.Image.extensions) { source ->
                    runCatching {
                        image.setImageDrawable(desktopItemStore.saveIcon(record.id, source.uri, targetProfile))
                        if (isDesktopItemHostInitialized && desktopItemStore.profile == targetProfile) {
                            desktopItemHost.refresh()
                            desktopItemHost.refreshIcons()
                        }
                    }.onFailure { showDesktopFileError(it) }
                }
            },
            onOpenLocation = { path ->
                val windowId = windowSeq
                addWindow(fileManagerApp(), DisplayMode.PlaceholderSurface, hostActivity.desktopText("打开项目位置"), allowDuplicate = true)
                val panel = fileManagerPanels[windowId]
                if (panel == null) showDesktopFileError(IllegalStateException(hostActivity.desktopText("无法打开文件管理器窗口")))
                else panel.openLocation(path)
            },
            onSave = { name, done ->
                val path = record.filePath
                if (record.kind != DesktopItemKind.File || path == null || path.startsWith("/asw/") || name == record.title) {
                    if (name != record.title) desktopItemStore.rename(record.id, name)
                    desktopItemHost.refresh()
                    done(Result.success(Unit))
                } else if (name == java.io.File(path).name) {
                    desktopItemStore.rename(record.id, name)
                    desktopItemHost.refresh()
                    done(Result.success(Unit))
                } else {
                    fileManagerController.resolveDroppedEntry(path) { resolved ->
                        resolved.fold(onSuccess = { entry ->
                            fileManagerController.rename(entry, name) { renamed ->
                                renamed.onSuccess {
                                    val nextPath = java.io.File(java.io.File(path).parentFile, name).absolutePath
                                    desktopItemStore.retargetFile(path, nextPath, record.id, name)
                                    desktopItemHost.refresh()
                                }
                                done(renamed)
                            }
                        }, onFailure = { done(Result.failure(it)) })
                    }
                }
            },
        ).show()
    }
}

private fun MainActivity.DesktopHost.createAppClone(app: DesktopApp) {
    with(hostActivity) {
        val count = launcherRepository.cloneApps().count { it.packageName == app.packageName }
        val defaultLabel = getString(R.string.clone_default_name, launcherRecords[app.packageName]?.label ?: app.label, count + 1)
        val field = createDesktopMaterialTextField(this, getString(R.string.clone_name), defaultLabel)
        showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = getString(R.string.clone_create_title, app.label),
            message = getString(R.string.clone_create_message), content = field.layout,
            negativeAction = DesktopMaterialDialogAction("cancel", hostActivity.desktopText("取消")),
            positiveAction = DesktopMaterialDialogAction("create", hostActivity.desktopText("创建"), dismissAfterClick = false) { handle ->
                val label = field.input.text?.toString()?.trim().orEmpty().ifEmpty { defaultLabel }
                handle.setActionEnabled("create", false); handle.setActionEnabled("cancel", false)
                field.input.isEnabled = false
                DesktopFeedback.show(rootLayer, getString(R.string.clone_creating))
                appCloneController.create(app, label) { result ->
                        if (isFinishing || isDestroyed) return@create
                        handle.dismiss()
                        result.fold(onSuccess = { cloned ->
                            val originals = launchableAppsCache.orEmpty().filter { it.userId == android.os.Process.myUid() / 100_000 && !it.packageName.startsWith("io.github.androiddesktop.internal.") }
                            publishLauncherSnapshot(withInternalLauncherApps(originals), launcherRecords, "clone-created")
                            openAppInDesktopWindow(cloned, null, builtIn = false)
                        }, onFailure = { error ->
                            showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                                title = getString(R.string.clone_create_failed), message = error.message,
                                positiveAction = DesktopMaterialDialogAction("close", hostActivity.desktopText("关闭")), preferredHeightDp = 320,
                            ))
                        })
                }
            }, preferredWidthDp = 460, preferredHeightDp = 380,
        ))
    }
}

internal fun MainActivity.DesktopHost.showAppLaunchFailureDialog(app: DesktopApp) {
    with(hostActivity) {
        showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "${app.label}应用启动失败",
                message = hostActivity.desktopText("Androiddesktop 无法创建该应用窗口。请检查特权授权或应用状态后重试。"),
                positiveAction = DesktopMaterialDialogAction("close", hostActivity.desktopText("关闭")),
                preferredWidthDp = 440,
                preferredHeightDp = 260,
            ),
        )
    }
}

private fun MainActivity.DesktopHost.renameBuiltinApp(app: DesktopApp) {
    with(hostActivity) {
        val defaultApp = defaultBuiltinDesktopApps().first { it.instanceKey == app.instanceKey }
        val field = createDesktopMaterialTextField(this, hostActivity.desktopText("名称（留空恢复默认）"), app.label)
        showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = hostActivity.desktopText("重命名应用"), content = field.layout,
            negativeAction = DesktopMaterialDialogAction("cancel", hostActivity.desktopText("取消")),
            positiveAction = DesktopMaterialDialogAction("save", hostActivity.desktopText("保存")) {
                val newLabel = field.input.text?.toString().orEmpty().trim().ifBlank { defaultApp.label }
                val oldLabel = launcherRepository.labelOverride(app.packageName).ifBlank { defaultApp.label }
                listOf(DesktopItemStore.PROFILE_MOBILE, DesktopItemStore.PROFILE_DESKTOP).forEach { profile ->
                    val store = if (desktopItemStore.profile == profile) desktopItemStore else DesktopItemStore(this, profile)
                    store.renameFollowingApp(app.packageName, app.userId, oldLabel, newLabel)
                }
                launcherRepository.setLabelOverride(app.packageName, field.input.text?.toString().orEmpty())
                windowApps.entries.toList().forEach { (id, running) ->
                    val mediaPanel = mediaPanels[id]
                    if (running.instanceKey == app.instanceKey && running.label == oldLabel &&
                        id !in officePanels && (mediaPanel == null || mediaPanel is MediaStartPanel)) {
                        updateBuiltinWindowTitle(id, newLabel)
                    }
                }
                val originals = launchableAppsCache.orEmpty().filter {
                    it.userId == android.os.Process.myUid() / 100_000 && !isHostedToolApp(it)
                }
                publishLauncherSnapshot(withInternalLauncherApps(originals), launcherRecords, "builtin-renamed")
                refreshDockApps()
            }, preferredWidthDp = 420, preferredHeightDp = 250,
        ))
    }
}

private fun MainActivity.DesktopHost.renameLauncherApp(app: DesktopApp) {
    with(hostActivity) {
        val field = createDesktopMaterialTextField(this, hostActivity.desktopText("名称"), app.label)
        field.input.contentDescription = "重命名 ${app.label}"
        showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = hostActivity.desktopText("重命名启动台项目"),
                content = field.layout,
                negativeAction = DesktopMaterialDialogAction("cancel", hostActivity.desktopText("取消")),
                positiveAction = DesktopMaterialDialogAction("save", hostActivity.desktopText("保存")) {
                    if (app.userId != android.os.Process.myUid() / 100_000) {
                        val name = field.input.text?.toString()?.trim().orEmpty().ifEmpty { app.label }
                        appCloneController.rename(app, name) { renamed ->
                                if (isFinishing || isDestroyed) return@rename
                                if (renamed.isSuccess) {
                                    val originals = launchableAppsCache.orEmpty().filter { it.userId == android.os.Process.myUid() / 100_000 && !it.packageName.startsWith("io.github.androiddesktop.internal.") }
                                    publishLauncherSnapshot(withInternalLauncherApps(originals), launcherRecords, "clone-renamed")
                                } else DesktopFeedback.show(rootLayer, renamed.exceptionOrNull()?.message ?: hostActivity.desktopText("重命名失败"), longDuration = true)
                        }
                        return@DesktopMaterialDialogAction
                    }
                    launcherRepository.setLabelOverride(app.packageName, field.input.text?.toString().orEmpty())
                    val record = launcherRecords[app.packageName]
                    if (record != null) publishLauncherSnapshot(
                        withInternalLauncherApps(launcherRecords.values.map(launcherRepository::appWithOverrides).sortedBy { it.label.lowercase() }),
                        launcherRecords,
                        "rename",
                    )
                },
                preferredWidthDp = 420,
                preferredHeightDp = 250,
            ),
        )
    }
}

private fun MainActivity.DesktopHost.pickLauncherIcon(app: DesktopApp) {
    with(hostActivity) {
        val targetPackage = app.packageName
        toggleLauncher(false)
        officeFilePicker.open(hostActivity.desktopText("选择应用图标"), BuiltinMediaKind.Image.extensions) { source ->
            CoreIoDispatcher.execute {
                val result = runCatching { launcherRepository.setIconOverride(targetPackage, source.uri) }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    result.onSuccess {
                        iconPreloader.invalidatePackages(listOf(targetPackage))
                        if (isLauncherPagedAdapterInitialized) launcherPagedAdapter.notifyDataSetChanged()
                        if (isLauncherListAdapterInitialized) launcherListAdapter.notifyDataSetChanged()
                        refreshPinnedDockApps()
                        refreshDockLayout()
                    }.onFailure {
                        DesktopFeedback.show(rootLayer, "无法保存应用图标：${it.message.orEmpty()}", longDuration = true)
                    }
                }
            }
        }
    }
}

private fun MainActivity.DesktopHost.uninstallLauncherApp(app: DesktopApp) {
    with(hostActivity) {
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}")))
    }
}

internal fun MainActivity.DesktopHost.ensureLauncherPanel() {
    with(hostActivity) {
        if (isLauncherPanelInitialized && launcherPanel.parent != null) return
        launcherPanel = buildLauncherPanel()
        rootLayer.addView(launcherPanel)
        applyDesktopSafeInsets()
        launchableAppsCache?.let { renderLauncherApps(it, launcherQuery) }
    }
}

internal fun MainActivity.DesktopHost.launcherIsFullscreen(): Boolean = with(hostActivity) {
    customization.displayMode == DesktopDisplayMode.Android ||
            customization.launcherPresentation == DesktopLauncherPresentation.Fullscreen
}

internal fun MainActivity.DesktopHost.mobileHomeGestureAllowed(): Boolean = with(hostActivity) {
    !desktopWindowModeActive() &&
            !desktopItemHost.isMobileSelectionActive() &&
            !hasDismissibleDesktopOverlay() &&
            columnViews.values.none { it.isShown }
}

internal fun MainActivity.DesktopHost.openMobileSearch() {
    toggleLauncher(true)
    launcherSearchInput.post {
        if (launcherSearchInput.isShown && launcherSearchInput.requestFocus()) {
            launcherSearchInput.selectAll()
            hostActivity.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(launcherSearchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }
}

internal fun MainActivity.DesktopHost.beginMobileDrawerGesture() {
    with(launcherState) {
        with(hostActivity) {
            ensureLauncherPanel()
            AppMotion.cancel(launcherPanel)
            launcherPanel.animate().cancel()
            launcherPanel.bringToFront()
            launcherPanel.visibility = View.VISIBLE
            launcherPanel.alpha = 1f
            launcherPanel.scaleX = 1f
            launcherPanel.scaleY = 1f
            launcherContentHost.animate().cancel()
            launcherContentHost.scaleX = 1f
            launcherContentHost.scaleY = 1f
            refreshLauncherApps(launcherSearchInput.text?.toString().orEmpty())
            applyLauncherBlur(true)
            setMobileDrawerProgress(0f)
        }
    }
}

internal fun MainActivity.DesktopHost.setMobileDrawerProgress(progress: Float) {
    with(launcherState) {
        with(hostActivity) {
            launcherPanel.translationY = (1f - progress) * rootLayer.height
            launcherContentHost.alpha = ((progress - 0.4f) / 0.4f).coerceIn(0f, 1f)
        }
    }
}

internal fun MainActivity.DesktopHost.finishMobileDrawerGesture(progress: Float, velocity: Float, open: Boolean) {
    with(launcherState) {
        with(hostActivity) {
            val target = if (open) 1f else 0f
            val velocityDivisor = maxOf(2f, kotlin.math.abs(0.5f * velocity / 1000f))
            val travel = maxOf(0.2f, kotlin.math.abs(target - progress))
            val settleDuration = maxOf(100L, (1200f / velocityDivisor * travel).toLong())
            val animator = ValueAnimator.ofFloat(progress, target).apply {
                duration = AppMotion.duration(hostActivity, settleDuration)
                interpolator = MotionTokens.DmsEmphasizedDecel
                addUpdateListener { setMobileDrawerProgress(it.animatedValue as Float) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { canceled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (canceled) return
                        launcherPanel.translationY = 0f
                        launcherContentHost.alpha = 1f
                        if (!open) {
                            launcherPanel.visibility = View.GONE
                            applyLauncherBlur(false)
                        }
                    }
                })
            }
            AppMotion.start(launcherPanel, animator)
        }
    }
}

internal fun MainActivity.DesktopHost.toggleLauncher(forceVisible: Boolean? = null) {
    with(launcherState) {
        with(hostActivity) {
            val started = SystemClock.elapsedRealtimeNanos()
            val currentlyVisible = isLauncherPanelInitialized && launcherPanel.visibility == View.VISIBLE
            val show = forceVisible ?: !currentlyVisible
            if (show) {
                ensureLauncherPanel()
                launcherPanel.bringToFront()
                Log.i("AndroiddesktopLauncher", "zOrderOnShow index=${rootLayer.indexOfChild(launcherPanel)} childCount=${rootLayer.childCount}")
                toggleStartMenu(false)
                toggleToolsPanel(false)
                toggleScalePanel(false)
                toggleConsolePanel(false)
                refreshLauncherApps(launcherSearchInput.text?.toString().orEmpty())
                applyLauncherBlur(true)
                if (launcherIsFullscreen()) {
                    launcherChromeSuppressed = true
                    setDesktopChromeSuppressed(true)
                }
                AppMotion.showLaunchpad(
                    launcherPanel, launcherIsFullscreen(),
                    transparent = customization.launcherSurfaceStyle == DesktopSurfaceStyle.Transparent,
                )

                launcherPanel.postOnAnimation {
                    val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                    Log.i("AndroiddesktopPerf", "launcherFirstVisibleFrameMs=${"%.2f".format(elapsedMs)} cached=${launchableAppsCache != null}")
                    launcherPanel.postDelayed({
                        if (customization.launcherLayoutMode == DesktopLauncherLayoutMode.AlphabeticalList && isLauncherAlphabetScrollInitialized) {
                            val location = IntArray(2)
                            launcherAlphabetScroll.getLocationOnScreen(location)
                            val itemHeight = launcherAlphabetNav.getChildAt(0)?.height ?: 0
                            Log.i(
                                "AndroiddesktopLauncher",
                                "alphabetNav x=${location[0]} y=${location[1]} width=${launcherAlphabetScroll.width} height=${launcherAlphabetScroll.height} itemHeight=$itemHeight count=${launcherAlphabetNav.childCount}",
                            )
                        }
                    }, 220L)
                }
            } else if (!show) {
                hideLauncher()
            }
        }
    }
}

internal fun MainActivity.DesktopHost.hideLauncher(onHidden: () -> Unit = {}, onCancelled: () -> Unit = {}) {
    with(hostActivity) {
        restoreDesktopChromeAfterLauncher()
        if (isLauncherPanelInitialized && launcherPanel.visibility == View.VISIBLE) {
            if (isLauncherSearchInputInitialized && launcherSearchInput.hasFocus()) {
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(launcherSearchInput.windowToken, 0)
                launcherSearchInput.clearFocus()
            }
            AppMotion.hideLaunchpad(launcherPanel, launcherIsFullscreen(), onCancelled) {
                applyLauncherBlur(false)
                onHidden()
            }
        } else {
            applyLauncherBlur(false)
            onHidden()
        }
    }
}

private fun MainActivity.DesktopHost.restoreDesktopChromeAfterLauncher() {
    with(hostActivity) {
        if (!launcherChromeSuppressed) return
        launcherChromeSuppressed = false
        if (isDesktopItemLayerInitialized) desktopItemLayer.visibility = View.VISIBLE
        if (voyageWorkbench?.isOpen() != true) setDesktopChromeSuppressed(false)
    }
}

private fun MainActivity.DesktopHost.ensureMobileDrawerBlurView(): BlurView? {
    with(launcherState) {
        with(hostActivity) {
            if (customization.displayMode != DesktopDisplayMode.Android ||
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            ) return null
            if (!isRootLayerInitialized || !isDesktopBlurTargetInitialized) return null
            val current = mobileDrawerBlurView
            if (current != null && current.parent === rootLayer) return current
            val blur = BlurView(this).apply {
                visibility = View.GONE
                alpha = 0f
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val controller = blur.setupWith(desktopBlurTarget)
                .setOverlayColor(Color.TRANSPARENT)
                .setBlurEnabled(false)
            controller.setBlurRadius(dp(WindowAppearanceStore(this).region(SurfaceArea.Launcher, customization).radiusDp).toFloat())
            mobileDrawerBlurController = controller
            val params = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            val panelIndex = if (isLauncherPanelInitialized && launcherPanel.parent === rootLayer) {
                rootLayer.indexOfChild(launcherPanel)
            } else {
                -1
            }
            if (panelIndex >= 0) rootLayer.addView(blur, panelIndex, params) else rootLayer.addView(blur, params)
            mobileDrawerBlurView = blur
            return blur
        }
    }
}

private fun MainActivity.DesktopHost.hideMobileDrawerBlurView() {
    with(launcherState) {
        mobileDrawerBlurController?.setBlurEnabled(false)
        mobileDrawerBlurView?.let { blur ->
            blur.animate().cancel()
            blur.visibility = View.GONE
            blur.alpha = 0f
        }
    }
}

private fun MainActivity.DesktopHost.cancelLauncherBlurRestore() {
    with(launcherState) {
        launcherBlurRestoreRunnable?.let { launcherPanel.removeCallbacks(it) }
        launcherBlurRestoreRunnable = null
    }
}

internal fun MainActivity.DesktopHost.restoreLauncherScrollBlur() {
    with(launcherState) {
        cancelLauncherBlurRestore()
        if (!launcherBlurSuspendedForScroll) return
        launcherBlurSuspendedForScroll = false
        if (launcherPanel.visibility == View.VISIBLE) launcherScrollBlur?.invoke(true)
    }
}

private fun MainActivity.DesktopHost.onLauncherScrollChanged(moving: Boolean) {
    with(launcherState) {
        if (!customization.launcherScrollBlurSuspensionEnabled) {
            restoreLauncherScrollBlur()
            return
        }
        val setBlur = launcherScrollBlur ?: return
        cancelLauncherBlurRestore()
        if (moving) {
            if (launcherBlurSuspendedForScroll || launcherPanel.visibility != View.VISIBLE) return
            launcherBlurAnimator?.cancel()
            launcherBlurAnimator = null
            launcherChromeBlurAnimator?.cancel()
            launcherChromeBlurAnimator = null
            setBlur(false)
            launcherBlurSuspendedForScroll = true
        } else if (launcherBlurSuspendedForScroll) {
            val restore = Runnable { restoreLauncherScrollBlur() }
            launcherBlurRestoreRunnable = restore
            launcherPanel.postDelayed(restore, 700L)
        }
    }
}

private fun MainActivity.DesktopHost.clearLauncherScrollBlur() {
    cancelLauncherBlurRestore()
    launcherState.launcherScrollBlur = null
    launcherState.launcherBlurSuspendedForScroll = false
}

private fun MainActivity.DesktopHost.disableMobileDrawerBlurForDrag() {
    if (customization.displayMode != DesktopDisplayMode.Android) return
    clearLauncherScrollBlur()
    with(launcherState) {
        with(hostActivity) {
            launcherBlurAnimator?.cancel()
            launcherBlurAnimator = null
            launcherChromeBlurAnimator?.cancel()
            launcherChromeBlurAnimator = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                launcherEffectSource?.setRenderEffect(null)
                launcherEffectSource = null
                desktopBlurTarget.alpha = 1f
            } else {
                hideMobileDrawerBlurView()
            }
            applyLauncherChromeBlur(null)
        }
    }
}


internal fun MainActivity.DesktopHost.applyLauncherBlur(enabled: Boolean, animate: Boolean = true) {
    with(launcherState) {
        with(hostActivity) {
            if (!isDesktopBlurTargetInitialized) return

            clearLauncherScrollBlur()
            // Allocate the visible page and its neighbours before the first drag,
            // not on each transition between dragging and settling.
            if (isLauncherPagerInitialized) {
                launcherPagedAdapter.cachePages(launcherPager.getChildAt(0) as RecyclerView,
                    enabled && launcherPager.visibility == View.VISIBLE)
            }

            launcherBlurAnimator?.cancel()
            launcherBlurAnimator = null
            launcherChromeBlurAnimator?.cancel()
            launcherChromeBlurAnimator = null
            val mobile = customization.displayMode == DesktopDisplayMode.Android
            val launcherStyle = customization.launcherSurfaceStyle
            val look = WindowAppearanceStore(this).region(SurfaceArea.Launcher, customization)
            val wantsBlur = enabled && customization.surfaces.blurEnabled && look.blur && look.image == null
            // 顶栏 / Dock 是 desktopBlurTarget 的兄弟视图，必须单独模糊，否则会锐利地浮在模糊背板之上。
            refreshLauncherBlurChromeViews()
            if (!mobile) hideMobileDrawerBlurView()
            if (Build.VERSION.SDK_INT >= 31) launcherEffectSource?.setRenderEffect(null)
            launcherEffectSource = null
            launchLens?.let { (it.parent as ViewGroup).removeView(it) }
            launchLens = null
            if (wantsBlur && !mobile && (Build.VERSION.SDK_INT < 31 ||
                    launcherStyle == DesktopSurfaceStyle.Liquid)) {
                val target = desktopBlurTarget
                val parent = target.parent as ViewGroup
                val glass = eightbitlab.com.blurview.CroppedBlurView(this)
                val windowGlass = !launcherIsFullscreen() && launcherStyle == DesktopSurfaceStyle.Liquid
                if (launcherStyle == DesktopSurfaceStyle.Liquid) {
                    glass.lensRadius = dp(if (windowGlass) 30 else 34).toFloat()
                }
                glass.setupWith(target, 1f, launcherStyle == DesktopSurfaceStyle.Acrylic)
                    .setBlurRadius(dp(look.radiusDp).toFloat())
                if (windowGlass) {
                    val panel = launcherPanel
                    glass.elevation = panel.elevation
                    val track = ViewTreeObserver.OnPreDrawListener {
                        glass.translationX = panel.translationX
                        glass.translationY = panel.translationY
                        glass.scaleX = panel.scaleX
                        glass.scaleY = panel.scaleY
                        glass.alpha = panel.alpha
                        true
                    }
                    panel.viewTreeObserver.addOnPreDrawListener(track)
                    rootLayer.addView(glass, rootLayer.indexOfChild(panel),
                        FrameLayout.LayoutParams(panel.layoutParams as FrameLayout.LayoutParams))
                    val resize = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                        glass.layoutParams = FrameLayout.LayoutParams(panel.layoutParams as FrameLayout.LayoutParams)
                    }
                    panel.addOnLayoutChangeListener(resize)
                    glass.doOnDetach {
                        panel.removeOnLayoutChangeListener(resize)
                        panel.viewTreeObserver.removeOnPreDrawListener(track)
                    }
                } else {
                    parent.addView(glass, parent.indexOfChild(target) + 1, FrameLayout.LayoutParams(-1, -1))
                }
                launchLens = glass
                return
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                if (mobile) {
                    // Android 12 以下没有 RenderEffect，复用项目已有的 BlurView 做真实高斯。
                    if (wantsBlur) {
                        val blur = ensureMobileDrawerBlurView()
                        if (blur != null) {
                            mobileDrawerBlurController?.setBlurEnabled(true)
                            launcherScrollBlur = { active -> mobileDrawerBlurController?.setBlurEnabled(active) }
                            blur.visibility = View.VISIBLE
                            blur.alpha = 1f
                        }
                    } else {
                        hideMobileDrawerBlurView()
                    }
                    desktopBlurTarget.alpha = 1f
                    applyLauncherChromeBlur(null)
                    return
                }
                desktopBlurTarget.alpha = if (wantsBlur) 0.90f else 1f
                applyLauncherChromeBlur(null)
                return
            }
            if (!wantsBlur) {
                desktopBlurTarget.alpha = 1f
                applyLauncherChromeBlur(null)
                return
            }
            val styleScale = if (mobile) 1f else if (launcherStyle == DesktopSurfaceStyle.Acrylic) 1.35f else 1f
            val wallpaperOnly = customization.surfaces.wallpaperOnly
            // The launcher must sample desktop icons along with the wallpaper.
            val source = desktopBlurTarget
            launcherEffectSource = source
            val radius = (dp(look.radiusDp).toFloat() * styleScale).coerceAtLeast(1f)
            desktopBlurTarget.alpha = 1f
            if (wallpaperOnly) applyLauncherChromeBlur(null)
            fun backdrop(amount: Float) = RenderEffect.createBlurEffect(amount, amount, Shader.TileMode.CLAMP)
            // 只切换当前背板效果，保留翻页缓存和图标滚动策略。
            launcherScrollBlur = { active ->
                source.setRenderEffect(if (active) backdrop(radius) else null)
                if (!wallpaperOnly) applyLauncherChromeBlur(if (active) radius else null)
            }
            if (AppMotion.reducedMotion(this) || !animate) {
                source.setRenderEffect(backdrop(radius))
                if (!wallpaperOnly) applyLauncherChromeBlur(radius)
                return
            }
            // 背板、顶栏图标和 Dock 共用同一条半径曲线；之前背板瞬间到全半径、
            // chrome 才渐变，切换时会看到图标与背景的模糊不同步。
            val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = AppMotion.duration(hostActivity, 220L)
                interpolator = MotionTokens.EaseOut
                addUpdateListener { valueAnimator ->
                    val fraction = valueAnimator.animatedValue as Float
                    val currentRadius = (radius * fraction).coerceAtLeast(0f)
                    source.setRenderEffect(
                        currentRadius.takeIf { it > 0f }?.let {
                            backdrop(it)
                        },
                    )
                    if (!wallpaperOnly) applyLauncherChromeBlur(currentRadius)
                }
            }
            launcherChromeBlurAnimator = animator
            animator.start()
        }
    }
}

private fun MainActivity.DesktopHost.prewarmLauncherIcons(apps: List<DesktopApp>) {
    with(hostActivity) {
        val pageSize = (launchGridRows() * launchGridColumns()).coerceAtLeast(1)
        val head = apps.take((pageSize * 3).coerceAtLeast(24))
        if (head.isEmpty()) return
        // 需求 04：用并发预取器优先跑首屏图标，再全量补齐。
        iconPreloader.preloadAll(head)
        iconPreloader.preloadAll(apps)
        launcherExecutor.execute {
            var loaded = 0
            head.forEach { app ->
                val key = iconPreloader.cacheKey(app)
                if (iconCache.containsKey(key)) return@forEach
                if (loadLauncherIconBlocking(app) != null) loaded++
            }
            Log.i("AndroiddesktopPerf", "launcherIconPrewarm requested=${head.size} loaded=$loaded cached=${iconCache.size}")
            if (loaded > 0) scheduleLauncherIconRefresh()
        }
    }
}

/** Blocking icon load shared by the launcher, the Dock and the background prewarm. */
private fun MainActivity.DesktopHost.loadLauncherIconBlocking(app: DesktopApp): Drawable? {
    with(hostActivity) {
        if (app.packageName.isEmpty() || isHostedToolApp(app)) return null
        return iconPreloader.loadBlocking(app)
    }
}

internal fun MainActivity.DesktopHost.applyIconTheme(reload: Boolean = false) {
    iconPreloader.selectTheme(customization.iconTheme, reload)
    dockSharedIconBitmaps.clear()
    val candidates = launchableAppsCache.orEmpty() + windowApps.values
    iconPreloader.preloadAll(candidates.distinctBy { it.instanceKey }.filterNot { isHostedToolApp(it) })
    scheduleLauncherIconRefresh()
}

/** Coalesce icon arrivals and leave moving pages intact until the pager settles. */
internal fun MainActivity.DesktopHost.scheduleLauncherIconRefresh() {
    with(launcherState) {
        with(hostActivity) {
            runOnUiThread {
                if (isFinishing || isDestroyed || launcherIconRefreshPosted) return@runOnUiThread
                launcherIconRefreshPosted = true
                rootLayer.postOnAnimation {
                    launcherIconRefreshPosted = false
                    if (isFinishing || isDestroyed) return@postOnAnimation
                    val keys = iconPreloader.takeChanges()
                    if (isLauncherPagedAdapterInitialized) launcherPagedAdapter.refreshIcons(keys)
                    if (isLauncherListAdapterInitialized) launcherListAdapter.notifyDataSetChanged()
                    if (launcherUnifiedVisible) launcherUnifiedAdapter?.notifyDataSetChanged()
                    refreshChangedDockIcons(keys)
                    desktopSystemUi?.refreshRunningIcons(keys)
                    windowApps.forEach { (id, app) ->
                        if (app.instanceKey in keys) {
                            (columnViews[id] as? BorderlessDesktopWindow)?.refreshTitleIcon { resolveAppIcon(app) }
                        }
                    }
                    voyageWorkbench?.refreshIcons()
                    if (isDesktopItemHostInitialized) desktopItemHost.refreshIcons()
                }
            }
        }
    }
}

/** 全图标纯色模式的统一出口：按当前资源返回独立实例，共享缓存中的图标像素。 */
private fun MainActivity.DesktopHost.monochromeIcon(key: String, source: Drawable, tint: Int = Material3Tokens.Primary): Drawable = with(hostActivity) { MonochromeIconTint.appIcon(key, source, tint, resources) ?: source }

internal fun MainActivity.DesktopHost.resolveLauncherIconFast(app: DesktopApp, tint: Int = Material3Tokens.Primary): Drawable {
    with(hostActivity) {
        val key = iconPreloader.cacheKey(app)
        iconCache[key]?.let { return monochromeIcon(key, it, tint) }
        // 需求 07：自有应用统一用纯 SVG 矢量图标（Material 3 动态配色）。
        SvgAppIconRenderer.drawableFor(app.packageName)?.let { svg ->
            iconCache[key] = svg
            return monochromeIcon(key, svg, tint)
        }
        val fallback = DefaultAppIconDrawable(app.label, app.glyph, app.packageName)
        if (android.os.Build.VERSION.SDK_INT >= 26 && PinnedShortcutStore.isShortcut(app.packageName)) {
            launcherExecutor.execute {
                runCatching { pinnedShortcutStore.icon(app) }.onSuccess { drawable ->
                    if (drawable != null) {
                        iconPreloader.publishShortcut(key, drawable)
                        scheduleLauncherIconRefresh()
                    }
                }.onFailure { android.util.Log.w("DesktopShortcut", "Shortcut icon unavailable", it) }
            }
            return fallback
        }
        if (app.packageName.isEmpty() || isFileManagerApp(app) || isSettingsApp(app)) {
            return monochromeIcon(key, fallback, tint)
        }
        if (isFinishing || isDestroyed) return monochromeIcon(key, fallback, tint)
        launcherExecutor.execute {
            if (loadLauncherIconBlocking(app) != null) scheduleLauncherIconRefresh()
        }
        return monochromeIcon(key, fallback, tint)
    }
}

internal fun MainActivity.DesktopHost.resolveAppIcon(app: DesktopApp, tint: Int = Material3Tokens.Primary): Drawable {
    with(hostActivity) {
        // 需求 04：统一走快路径（图标内存缓存 → SVG → 磁盘缓存 → 异步预热），不再同步查询 PackageManager。
        return resolveLauncherIconFast(app, tint)
    }
}

private fun MainActivity.DesktopHost.resolveLauncherPackage(vararg candidates: String): String = with(hostActivity) {
    candidates.firstOrNull { candidate ->
            runCatching { packageManager.getLaunchIntentForPackage(candidate) != null }.getOrDefault(false)
        } ?: candidates.firstOrNull().orEmpty()
}
