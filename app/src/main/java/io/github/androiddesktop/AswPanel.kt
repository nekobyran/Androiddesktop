package io.github.androiddesktop

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

class AswPanel(
    context: Context,
    private val runtime: AswRuntime,
    private val onOpen: (AswSession) -> Unit,
    private val onRegister: (AswApp) -> Unit,
    private val onPickInstaller: ((Uri) -> Unit) -> Unit,
) : LinearLayout(context) {
    private val path = TextInputEditText(context)
    private val status = TextView(context)
    private val apps = LinearLayout(context)
    private var selectedInstaller: String? = null
    private lateinit var chooseInstaller: MaterialButton
    private lateinit var installButton: MaterialButton

    init {
        orientation = VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(10))
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        addView(ScrollView(context).apply {
            isFillViewport = true
            addView(content, android.widget.FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(TextView(context).apply {
            text = "Windows 应用"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
        })
        content.addView(TextView(context).apply {
            text = "所有运行环境共享应用数据；长按应用窗口可打开键盘。"
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 12f
        })
        content.addView(RadioGroup(context).apply {
            orientation = HORIZONTAL
            runtime.availableEngines().forEach { engine ->
                addView(MaterialRadioButton(context).apply {
                    id = View.generateViewId()
                    text = when (engine) {
                        AswEngine.WINE -> "Wine"
                        AswEngine.HANGOVER -> "Wine (Hangover)"
                        AswEngine.PROTON -> "Proton"
                    }
                    isChecked = engine == runtime.selectedEngine()
                    setOnClickListener { runtime.selectEngine(engine) }
                })
            }
        })
        content.addView(MaterialButton(context).apply {
            text = "安装所选运行环境"
            setOnClickListener {
                isEnabled = false
                status.text = "正在下载并安装运行环境，请稍候…"
                runtime.installRuntime { result ->
                    isEnabled = true
                    status.text = if (result.success) "运行环境安装并验证完成" else result.output
                }
            }
        })
        path.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { selectedInstaller = null }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        content.addView(TextInputLayout(context).apply {
            hint = "EXE / MSI 文件路径或下载地址"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            addView(path.apply { setSingleLine(true) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        chooseInstaller = BuiltinMaterialActions.outlined(context).apply {
            text = "选择安装文件"
            setIconResource(R.drawable.ic_folder_24)
            setOnClickListener { onPickInstaller { uri -> importInstaller(uri) } }
        }
        content.addView(chooseInstaller)
        content.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            installButton = MaterialButton(context).apply {
                text = "安装应用"
                setOnClickListener { install() }
            }
            addView(installButton)
            addView(BuiltinMaterialActions.text(context).apply {
                text = "刷新应用"
                setOnClickListener { refresh() }
            })
        })
        content.addView(status.apply { setTextColor(Material3Tokens.OnSurfaceVariant); textSize = 12f })
        apps.orientation = VERTICAL
        content.addView(apps, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        refresh()
    }

    private fun importInstaller(uri: Uri) {
        chooseInstaller.isEnabled = false
        installButton.isEnabled = false
        path.isEnabled = false
        status.text = "正在导入安装文件…"
        runtime.stageInstaller(uri) { result ->
            if (!isAttachedToWindow) return@stageInstaller
            chooseInstaller.isEnabled = true
            installButton.isEnabled = true
            path.isEnabled = true
            result.onSuccess { (name, stagedPath) ->
                path.setText(name)
                selectedInstaller = stagedPath
                status.text = "已选择：$name"
            }.onFailure { error ->
                status.text = error.message ?: "导入安装文件失败"
            }
        }
    }

    private fun install() {
        val value = selectedInstaller ?: path.text?.toString()?.trim().orEmpty()
        if (value.isEmpty()) { status.text = "请输入安装文件路径或下载地址"; return }
        if (value.startsWith("https://") || value.startsWith("http://")) {
            status.text = "正在下载安装文件…"
            runtime.download(value) { file, error -> if (file == null) status.text = error else launch(file) }
        } else launch(value)
    }

    private fun launch(file: String) {
        val known = runtime.installedApps().mapTo(HashSet()) { it.path }
        status.text = "正在启动 Windows 应用；首次运行会先初始化共享 Windows 环境（仅一次）。"
        runtime.launch(file) { session, error ->
            if (session == null) status.text = error ?: "启动失败" else {
                status.text = "应用已启动；安装完成后自动刷新应用列表并添加桌面图标。"
                session.onExit { code ->
                    refresh()
                    status.text = if (code == 0) "应用已退出，列表已刷新。" else "应用已退出（代码 $code），列表已刷新。"
                    // 只有安装器成功退出才视为安装完成；异常结束不自动加图标，手动按钮仍可用。
                    if (code == 0) Thread({
                        val added = runtime.launcherForNewInstall(known)
                        if (added != null) post {
                            onRegister(added)
                            status.text = "应用已退出；已添加桌面图标：${added.name}"
                        }
                    }, "asw-detect").apply { isDaemon = true }.start()
                }
                onOpen(session)
            }
        }
    }

    fun refresh() {
        apps.removeAllViews()
        val found = runtime.installedApps()
        if (found.isEmpty()) apps.addView(TextView(context).apply {
            text = "还没有已安装应用"
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(12), 0, dp(12))
        })
        found.forEach { app ->
            apps.addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = app.name
                    setTextColor(Material3Tokens.OnSurface)
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(MaterialButton(context).apply { text = "打开"; setOnClickListener { launch(app.path) } })
                addView(BuiltinMaterialActions.tonal(context).apply {
                    text = "添加到桌面"
                    setOnClickListener { onRegister(app) }
                })
            })
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
