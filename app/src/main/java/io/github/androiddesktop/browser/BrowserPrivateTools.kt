package io.github.androiddesktop.browser

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.text.InputType
import android.view.View
import android.webkit.WebView
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.github.androiddesktop.AppWindowDialog
import io.github.androiddesktop.MaterialSurfaceControls
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

/** Trusted native UI only. Neither shell messages nor third-party plugin calls carry secrets. */
internal class BrowserPrivateTools(
    private val anchor: View,
    private val plugins: BrowserPlugins,
    private val current: () -> WebView?,
    private val revision: () -> String?,
    private val status: (String) -> Unit,
    private val refresh: () -> Unit,
    private val showPage: () -> Unit,
) {
    private val context = anchor.context
    private val vault = BrowserPasswordVault
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: ((ActivityResult) -> Unit)? = null
    private val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<ComponentActivity>().firstOrNull()
    private val launcher = activity?.activityResultRegistry?.register(
        "browser-tools-" + UUID.randomUUID(), ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = pending
        pending = null
        if (result.resultCode == Activity.RESULT_OK && anchor.isAttachedToWindow) callback?.invoke(result)
    }

    private fun launch(intent: Intent, block: (ActivityResult) -> Unit) {
        if (launcher == null || pending != null) return status("当前无法打开系统工具")
        pending = block
        try {
            launcher.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            pending = null
            status("设备缺少对应的系统工具")
        }
    }

    fun media(video: Boolean) {
        val type = if (video) "video/" else "image/"
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type + "*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        launch(intent) { result ->
            val uri = result.data?.data ?: return@launch
            if (!plugins.active(BrowserFeature.Home)) return@launch
            try {
                val resolver = context.contentResolver
                if (uri.scheme != "content" || resolver.getType(uri)?.startsWith(type) != true) {
                    return@launch status("请选择对应格式的图片或视频")
                }
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                plugins.prefs.edit().putBoolean("plugin.video", video).putString("plugin.media", uri.toString()).apply()
                refresh()
                status("主页背景已更新")
            } catch (_: SecurityException) {
                status("文件未授权长期访问，请重新选择")
            }
        }
    }

    fun origin() = current()?.url?.let(vault::origin)

    fun cookies() {
        val site = origin() ?: return status("请先打开要导入的 HTTPS 网站")
        val token = revision()
        fun valid() = plugins.active(BrowserFeature.Cookies) && site == origin() && token == revision()
        launch(BrowserCookieImport.pickerIntent()) { result ->
            val uri = result.data?.data ?: return@launch
            if (!valid() || uri.scheme != "content") return@launch status("页面或文件已失效")
            BrowserCookieImport.preview(context, uri, site) { parsed ->
                val preview = parsed.getOrElse { return@preview status("无法解析，请使用不超过 2 MiB 的 cookies.txt 或 JSON 文件") }
                if (!valid() || preview.count == 0) {
                    preview.cancel()
                    return@preview status("没有可导入的本站安全 Cookie，已过期 ${preview.expired}，已过滤 ${preview.rejected}")
                }
                AppWindowDialog(context).setTitle("导入到 ${preview.domain}")
                    .setMessage("将写入 ${preview.count} 条 Cookie，可能替换本站登录状态。已过期 ${preview.expired}，已过滤 ${preview.rejected}。请只使用自己信任的文件。")
                    .setOnCancelListener { preview.cancel() }
                    .setNegativeButton("取消") { _, _ -> preview.cancel() }
                    .setPositiveButton("一键导入") { _, _ ->
                        if (!valid()) {
                            preview.cancel()
                            status("页面已变化，未导入")
                        } else preview.confirm { written ->
                            written.onSuccess {
                                status("Cookie 已导入 ${it.imported} 条，失败 ${it.failed} 条。刷新网页后生效")
                            }.onFailure { status("Cookie 导入失败") }
                        }
                    }.show()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun authenticate(action: () -> Unit) {
        val manager = context.getSystemService(KeyguardManager::class.java)
        val intent = manager?.createConfirmDeviceCredentialIntent("网站密码簿", "请验证设备身份")
            ?: return status("请先在系统设置中启用安全锁屏")
        launch(intent) {
            if (plugins.active(BrowserFeature.Passwords)) action()
        }
    }

    private fun <T> runVault(work: () -> T, success: (T) -> Unit) {
        worker.execute {
            val result = runCatching(work)
            anchor.post {
                if (plugins.active(BrowserFeature.Passwords) && anchor.isAttachedToWindow) {
                    result.onSuccess(success).onFailure { status("无法操作加密密码簿，请检查设备安全设置和账号名称") }
                }
            }
        }
    }

    fun passwords() = authenticate { listAccounts(origin()) }

    private fun listAccounts(site: String?) {
        runVault({ vault.list(context, site) }) { entries ->
            val labels = entries.map { it.origin + "  ·  " + it.username }.toMutableList()
            if (site != null) {
                labels.add("保存本站账号")
                labels.add("管理所有网站")
            }
            if (labels.isEmpty()) return@runVault status("密码簿为空，请在 HTTPS 网站打开密码簿保存账号")
            AppWindowDialog(context).setTitle(site ?: "所有网站的密码")
                .setItems(labels.toTypedArray()) { _, index ->
                    when {
                        index < entries.size -> accountActions(entries[index])
                        site != null && index == entries.size -> edit(site, null)
                        else -> listAccounts(null)
                    }
                }.setNegativeButton("关闭", null).show()
        }
    }

    private fun accountActions(entry: BrowserPasswordVault.Entry) {
        val dialog = AppWindowDialog(context).setTitle(entry.origin).setMessage(entry.username)
            .setNegativeButton("更新密码") { _, _ -> edit(entry.origin, entry.username) }
            .setNeutralButton("删除") { _, _ ->
                AppWindowDialog(context).setTitle("删除这个账号？").setMessage(entry.origin + "  ·  " + entry.username)
                    .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                        runVault({ vault.delete(context, entry.origin, entry.username) }) { status("已删除账号") }
                    }.show()
            }
        if (entry.origin == origin()) dialog.setPositiveButton("填入本站") { _, _ -> fill(entry) }
        dialog.show()
    }

    private fun edit(site: String, previous: String?) {
        val name = MaterialSurfaceControls.inputField(context, "账号")
        val secret = MaterialSurfaceControls.inputField(context, "密码",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        name.editText?.setText(previous)
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            addView(name)
            addView(secret)
        }
        val dialog = AppWindowDialog(context).setTitle(site).setView(form)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val user = name.editText?.text.toString().trim()
            val password = secret.editText?.text.toString()
            if (user.isBlank() || password.isEmpty()) {
                secret.error = "请填写账号和密码"
                return@setOnClickListener
            }
            if (!plugins.active(BrowserFeature.Passwords)) return@setOnClickListener dialog.dismiss()
            runVault({
                if (previous == null) require(vault.list(context, site).none { it.username == user })
                vault.save(context, site, user, password, previous)
            }) {
                secret.editText?.text?.clear()
                dialog.dismiss()
                status("已保存到本站密码簿")
            }
        }
    }

    private fun fill(entry: BrowserPasswordVault.Entry) {
        if (!plugins.active(BrowserFeature.Passwords)) return
        val token = revision()
        val page = current() ?: return
        if (origin() != entry.origin) return status("网站已变化，未填入")
        runVault({ vault.decrypt(context, entry.origin, entry.username) }) { secret ->
            if (secret == null || current() !== page || token != revision() || origin() != entry.origin) {
                return@runVault status("页面或账号已变化，未填入")
            }
            showPage()
            val script = """
                (() => {
                  if (window !== top || location.origin !== ${JSONObject.quote(entry.origin)}) return false
                  const fields = [...document.querySelectorAll('input[type=password]')].filter(
                    p => p.getClientRects().length && !p.disabled && !p.readOnly && p.autocomplete !== 'new-password')
                  if (fields.length !== 1) return false
                  const pass = fields[0]
                  if (pass.form && new URL(pass.form.action, location.href).origin !== location.origin) return false
                  const user = (pass.form || document).querySelector('input[autocomplete=username],input[type=email],input[type=text]')
                  if (user && user.getClientRects().length && !user.readOnly) user.value = ${JSONObject.quote(entry.username)}
                  pass.value = ${JSONObject.quote(secret)}
                  for (const field of [user, pass]) field?.dispatchEvent(new Event('input', { bubbles:true }))
                  return true
                })()
            """.trimIndent()
            page.evaluateJavascript(script) { if (it != "true") status("未找到唯一的本站登录表单，未填入") }
        }
    }

    fun dispose() {
        pending = null
        launcher?.unregister()
        worker.shutdownNow()
    }
}
