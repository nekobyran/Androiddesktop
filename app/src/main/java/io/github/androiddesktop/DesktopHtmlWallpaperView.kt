package io.github.androiddesktop

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.content.MutableContextWrapper
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.io.File

/**
 * HTML 文件壁纸：WebView 全屏加载，透明背景，禁用滚动与一切交互。
 *
 * 适用场景是用户自备的动态壁纸页（CSS 动画 / Canvas / WebGL）。
 * - 透明背景：宿主壁纸层仍能看到下层的纯色/模糊底。
 * - 交互禁用：所有触摸事件在 [onTouchEvent] 里被吞掉，滚动条与外溢滚动同时关闭。
 * - 硬件纹理按目标帧率输出；暂停时保留页面，断开虚拟显示输出。
 * - 不使用进程级 `WebView.pauseTimers`，避免影响浏览器等其他 WebView。
 */
class DesktopHtmlWallpaperView(context: Context) : FrameLayout(context) {

    private val webContext = MutableContextWrapper(context)
    private val webView = WebView(webContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val outputView = TextureView(context).apply { isOpaque = false }
    private var sourceUri: Uri? = null
    private var importedFile: File? = null
    private var active = false
    private var renderSettings = WallpaperRenderSettings.Default
    private var settingsApplied = false
    private var disposed = false
    private var hardwareFailed = false
    private var outputLease: OutputLease? = null
    private var renderer: DesktopHtmlWallpaperRenderer? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var displayWidth = 0
    private var displayHeight = 0
    private var displayDensity = 0
    private var requestedDensity = 0
    private var resizeRequest = 0L

    init {
        setBackgroundColor(Color.TRANSPARENT)
        webView.apply {
            setBackgroundColor(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnTouchListener { _, _ -> true }
            setOnLongClickListener { true }
            configure()
        }
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        outputView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                outputLease = OutputLease(surface)
                startHardwareIfReady()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                requestResize(width, height, resources.displayMetrics.densityDpi)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                val lease = outputLease?.takeIf { it.texture === surface } ?: return true
                outputLease = null
                stopHardware(reattachWebView = !disposed)
                lease.textureDestroyed()
                return false
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        addView(outputView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun startHardwareIfReady() {
        val lease = outputLease ?: return
        val width = outputView.width
        val height = outputView.height
        if (disposed || hardwareFailed || !active || renderer != null || width <= 0 || height <= 0) return
        lease.rendererStarted()
        val created = DesktopHtmlWallpaperRenderer(
            lease.texture, width, height, renderSettings.targetFps, active,
            object : DesktopHtmlWallpaperRenderer.Listener {
                override fun onInputReady(source: DesktopHtmlWallpaperRenderer, input: Surface, width: Int, height: Int) {
                    mainHandler.post {
                        if (disposed || renderer !== source || outputLease !== lease) return@post
                        inputSurface = input
                        try {
                            attachDisplay(input, width, height, resources.displayMetrics.densityDpi)
                            requestResize(outputView.width, outputView.height, resources.displayMetrics.densityDpi)
                        } catch (error: RuntimeException) {
                            failHardware("虚拟显示初始化", error)
                        }
                    }
                }

                override fun onInputResized(source: DesktopHtmlWallpaperRenderer, width: Int, height: Int, request: Long) {
                    mainHandler.post {
                        if (disposed || renderer !== source || request != resizeRequest) return@post
                        try {
                            applyDisplayResize(width, height, requestedDensity)
                        } catch (error: RuntimeException) {
                            failHardware("虚拟显示尺寸调整", error)
                        }
                    }
                }

                override fun onError(source: DesktopHtmlWallpaperRenderer, operation: String, error: RuntimeException) {
                    mainHandler.post {
                        if (!disposed && renderer === source) failHardware(operation, error)
                    }
                }

                override fun onClosed(source: DesktopHtmlWallpaperRenderer) {
                    mainHandler.post { lease.rendererClosed() }
                }
            },
        )
        renderer = created
        try {
            created.start()
        } catch (error: RuntimeException) {
            failHardware("渲染线程启动", error)
        }
    }

    private fun attachDisplay(input: Surface, width: Int, height: Int, density: Int) {
        val manager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        // A private presentation is own-content-only and does not capture the user's display.
        val display = manager.createVirtualDisplay(
            "androiddesktop-html-wallpaper", width, height, density, input,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
        ) ?: throw IllegalStateException("无法创建 HTML 壁纸虚拟显示")
        virtualDisplay = display
        val window = Presentation(context, display.display)
        presentation = window
        window.setOnDismissListener {
            if (!disposed && presentation === window) {
                failHardware("虚拟显示窗口关闭", IllegalStateException("HTML 壁纸的显示窗口意外关闭"))
            }
        }
        requireNotNull(window.window).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setFormat(PixelFormat.TRANSLUCENT)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        }
        (webView.parent as? ViewGroup)?.removeView(webView)
        webContext.setBaseContext(window.context)
        window.setContentView(webView)
        window.show()
        displayWidth = width
        displayHeight = height
        displayDensity = density
        if (active) {
            webView.onResume()
        } else {
            webView.onPause()
            display.setSurface(null)
        }
        renderer?.setActive(active)
        injectRenderCss()
    }

    private fun requestResize(width: Int, height: Int, density: Int) {
        val current = renderer ?: return
        if (width <= 0 || height <= 0 || density <= 0) return
        requestedDensity = density
        current.resize(width, height, ++resizeRequest)
    }

    private fun applyDisplayResize(width: Int, height: Int, density: Int) {
        val oldDisplay = virtualDisplay ?: return
        val input = inputSurface ?: return
        if (width == displayWidth && height == displayHeight && density == displayDensity) return
        if (Build.VERSION.SDK_INT >= 31) {
            oldDisplay.resize(width, height, density)
            if (active) oldDisplay.setSurface(input)
            displayWidth = width
            displayHeight = height
            displayDensity = density
        } else {
            // Android 7–11 cancel Presentation when its display metrics change. Reparent the
            // existing WebView onto a new display instead of resizing the old one in place.
            detachPresentation()
            oldDisplay.setSurface(null)
            oldDisplay.release()
            virtualDisplay = null
            attachDisplay(input, width, height, density)
        }
    }

    private fun detachPresentation() {
        val previous = presentation ?: return
        presentation = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        previous.dismiss()
    }

    private fun stopHardware(reattachWebView: Boolean) {
        resizeRequest++
        try {
            detachPresentation()
        } catch (error: RuntimeException) {
            Log.e(TAG, "释放 HTML 壁纸显示窗口失败", error)
        }
        try {
            virtualDisplay?.release()
        } catch (error: RuntimeException) {
            Log.e(TAG, "释放 HTML 壁纸虚拟显示失败", error)
        }
        virtualDisplay = null
        inputSurface = null
        displayWidth = 0
        displayHeight = 0
        displayDensity = 0
        val previous = renderer
        renderer = null
        previous?.close()
        webContext.setBaseContext(context)
        if (reattachWebView && webView.parent == null) {
            addView(webView, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            if (active) webView.onResume()
            injectRenderCss()
        }
    }

    private fun failHardware(operation: String, error: RuntimeException) {
        if (disposed || hardwareFailed) return
        hardwareFailed = true
        Log.e(TAG, "HTML 壁纸硬件限帧失败：$operation", error)
        stopHardware(reattachWebView = true)
        outputView.visibility = View.GONE
        DesktopFeedback.show(this, "HTML 壁纸硬件限帧失败，已切换普通渲染（$operation）", true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        outputView.post {
            if (!disposed) requestResize(outputView.width, outputView.height, resources.displayMetrics.densityDpi)
        }
    }

    /** TextureView transfers ownership on destruction; release only after the GL thread stops. */
    private class OutputLease(val texture: SurfaceTexture) {
        private var rendererClosed = true
        private var destroyed = false

        fun rendererStarted() { rendererClosed = false }

        fun rendererClosed() {
            rendererClosed = true
            if (destroyed) texture.release()
        }

        fun textureDestroyed() {
            destroyed = true
            if (rendererClosed) texture.release()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun WebView.configure() {
        val ws = settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.allowFileAccess = true
        ws.allowContentAccess = true
        ws.mediaPlaybackRequiresUserGesture = false
        ws.loadWithOverviewMode = true
        ws.useWideViewPort = true
        ws.builtInZoomControls = false
        ws.displayZoomControls = false
        ws.setSupportZoom(false)
        ws.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
        if (Build.VERSION.SDK_INT >= 26) ws.safeBrowsingEnabled = true
        // 壁纸页面不发起导航：任何跳转都留在当前页，避免点到链接把壁纸换成网页。
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
            // 页面加载完成后再注入 CSS/节流脚本，避免打在 about:blank 上丢失。
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!disposed) injectRenderCss()
            }
        }
    }

    /** 载入 HTML 源；content:// 会先复制到私有缓存目录再加载，避免 WebView 拒绝该 scheme。 */
    fun setSource(uri: Uri?) {
        if (uri == sourceUri) return
        sourceUri = uri
        if (uri == null) {
            webView.loadUrl("about:blank")
            return
        }
        val target = when (uri.scheme?.lowercase()) {
            "http", "https" -> uri.toString()
            "file" -> uri.toString()
            else -> importToCache(uri)?.let { "file://${it.absolutePath}" }
        }
        if (target == null) {
            Log.w(TAG, "HTML 壁纸无法解析 uri=$uri")
            webView.loadUrl("about:blank")
            return
        }
        webView.loadUrl(target)
        if (active) webView.onResume()
    }

    /**
     * 应用渲染参数：CSS 注入实现缩放模式（object-fit），纹理输出限制帧率，
     * 模糊用宿主层 RenderEffect（API 31+）。antiAlias 在 WebView 层无底层 paint
     * 句柄，平台不支持，仅用 image-rendering 做近似。
     */
    fun setRenderSettings(renderSettings: WallpaperRenderSettings) {
        val normalized = renderSettings.sanitized()
        if (normalized == this.renderSettings && settingsApplied) return
        this.renderSettings = normalized
        settingsApplied = true
        renderer?.setTargetFps(normalized.targetFps)
        injectRenderCss()
    }

    private fun injectRenderCss() {
        val objectFit = when (renderSettings.scaleMode) {
            WallpaperScaleMode.Crop -> "cover"
            WallpaperScaleMode.Fit -> "contain"
            WallpaperScaleMode.Stretch -> "fill"
            else -> "none"
        }
        val backgroundStyle = when (renderSettings.scaleMode) {
            WallpaperScaleMode.Tile -> "background-repeat:repeat;background-size:auto;"
            WallpaperScaleMode.TileVertically -> "background-repeat:repeat-y;background-size:100% auto;"
            WallpaperScaleMode.TileHorizontally -> "background-repeat:repeat-x;background-size:auto 100%;"
            WallpaperScaleMode.Pad -> "background-repeat:no-repeat;background-size:auto;"
            else -> ""
        }
        // antiAlias 在 HTML 层平台不支持（无底层 paint 句柄）。
        val imageRendering = if (renderSettings.antiAlias) "auto" else "pixelated"
        // 模糊套在宿主层而非 body，避免 filter 建立包含块让 object-fit 失效。
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val radiusPx = renderSettings.blurRadiusDp * resources.displayMetrics.density
            setRenderEffect(
                if (radiusPx > 0f)
                    android.graphics.RenderEffect.createBlurEffect(radiusPx, radiusPx, android.graphics.Shader.TileMode.CLAMP)
                else null,
            )
        }
        val fps = renderSettings.targetFps.coerceIn(WallpaperRenderSettings.MIN_FPS, WallpaperRenderSettings.MAX_FPS)
        // Avoid double-throttling JavaScript while the whole output is already paced.
        val rafInterval = if (presentation != null) 0.0 else 1000.0 / fps
        val script = """
            (function(){
              var id='__ad_wallpaper_style';
              var s=document.getElementById(id);
              if(!s){s=document.createElement('style');s.id=id;document.head.appendChild(s);}
              s.textContent='html,body{width:100%;height:100%;margin:0;overflow:hidden;$backgroundStyle}'+
                'img,video,canvas,body>*{width:100%;height:100%;object-fit:$objectFit;image-rendering:$imageRendering;}';
              window.__adRafInterval=$rafInterval;
              if(!window.__adRafThrottled){
                window.__adRafThrottled=true;
                var nativeRaf=window.requestAnimationFrame.bind(window);
                var nativeCancel=window.cancelAnimationFrame.bind(window);
                var pending=new Map(), nextId=-1, scheduled=0, paused=${!active};
                var last=0;
                function pump(t){
                  scheduled=0;
                  if(t-last>=window.__adRafInterval){
                    last=t;
                    var ids=Array.from(pending.keys());
                    ids.forEach(function(id){
                      var cb=pending.get(id);
                      if(!cb) return;
                      pending.delete(id);
                      try{cb(t);}catch(error){setTimeout(function(){throw error;},0);}
                    });
                  }
                  if(!paused && pending.size && !scheduled) scheduled=nativeRaf(pump);
                }
                window.__adRafSetPaused=function(value){
                  paused=!!value;
                  if(paused){
                    if(scheduled){nativeCancel(scheduled);scheduled=0;}
                  }else if(pending.size && !scheduled){
                    scheduled=nativeRaf(pump);
                  }
                };
                window.requestAnimationFrame=function(cb){
                  var id=nextId--;
                  pending.set(id,cb);
                  if(!paused && !scheduled) scheduled=nativeRaf(pump);
                  return id;
                };
                window.cancelAnimationFrame=function(id){
                  if(id>=0){nativeCancel(id);return;}
                  pending.delete(id);
                  if(!pending.size && scheduled){nativeCancel(scheduled);scheduled=0;}
                };
              }
              if(window.__adRafSetPaused) window.__adRafSetPaused(${!active});
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    /** 壁纸可见时恢复该 WebView，并重新打开本实例 rAF gate。 */
    fun play() {
        if (disposed) return
        active = true
        val display = virtualDisplay
        val input = inputSurface
        if (display != null && input != null) {
            try {
                display.setSurface(input)
            } catch (error: RuntimeException) {
                failHardware("恢复虚拟显示", error)
            }
        }
        renderer?.setActive(true)
        webView.onResume()
        injectRenderCss()
        startHardwareIfReady()
    }

    /** 壁纸不可见时暂停该 WebView，并取消本实例已调度的宿主 rAF。 */
    fun pause() {
        if (disposed) return
        active = false
        setRafPaused(true)
        webView.onPause()
        renderer?.setActive(false)
        try {
            virtualDisplay?.setSurface(null)
        } catch (error: RuntimeException) {
            failHardware("暂停虚拟显示", error)
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        active = false
        webView.onPause()
        stopHardware(reattachWebView = false)
        removeView(outputView)
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.removeAllViews()
        webView.destroy()
        importedFile?.delete()
        importedFile = null
        sourceUri = null
    }

    private fun setRafPaused(paused: Boolean) {
        webView.evaluateJavascript(
            "if (window.__adRafSetPaused) window.__adRafSetPaused($paused);",
            null,
        )
    }

    /** 壁纸是展示层，不允许任何触摸落到 WebView。 */
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    private fun importToCache(uri: Uri): File? {
        // 表达式体不允许 return，这里用块体显式返回，读不到输入流时直接 null。
        return try {
            val dir = File(context.cacheDir, "wallpaper/html").apply { mkdirs() }
            val target = File(dir, "wallpaper-${System.currentTimeMillis()}.html")
            val input = context.contentResolver.openInputStream(uri)
            if (input == null) {
                null
            } else {
                input.use { stream ->
                    target.outputStream().use { output -> stream.copyTo(output) }
                }
                importedFile?.delete()
                importedFile = target
                target
            }
        } catch (error: Exception) {
            Log.w(TAG, "HTML 壁纸复制失败 uri=$uri", error)
            null
        }
    }

    private companion object {
        const val TAG = "AndroiddesktopHtmlWallpaper"
    }
}
