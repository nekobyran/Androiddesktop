package io.github.androiddesktop

import android.app.Activity
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

/** Independent application launcher hosted on the remote virtual display. */
class RemoteExtendedDesktopActivity : Activity() {
    companion object {
        const val EXTRA_DISPLAY_ID = "remote_display_id"
        private const val STATE_CONFIRMED = "display_confirmed"
    }

    private var confirmed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val expected = intent.getIntExtra(EXTRA_DISPLAY_ID, Display.INVALID_DISPLAY)
        @Suppress("DEPRECATION")
        val actual = (if (Build.VERSION.SDK_INT >= 30) display?.displayId else windowManager.defaultDisplay.displayId)
            ?: Display.INVALID_DISPLAY
        if (actual != expected || expected == Display.INVALID_DISPLAY) {
            RemoteDesktopGateway.extendedDesktopReady(expected, actual)
            finish()
            return
        }
        setContentView(createDesktop(expected))
        confirmed = savedInstanceState?.getBoolean(STATE_CONFIRMED) == true ||
            RemoteDesktopGateway.extendedDesktopReady(expected, actual)
        if (!confirmed) finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_CONFIRMED, confirmed)
        super.onSaveInstanceState(outState)
    }

    private fun createDesktop(displayId: Int): LinearLayout {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, 0))
        }
        val title = TextView(this).apply {
            setText(R.string.remote_extended_title)
            textSize = 24f
            setTextColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0))
        }
        val hint = TextView(this).apply {
            setText(R.string.remote_extended_hint)
            textSize = 14f
            setTextColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0))
        }
        root.addView(title)
        root.addView(hint)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
        if (apps.isEmpty()) {
            root.addView(TextView(this).apply { setText(R.string.remote_extended_no_apps) })
        } else {
            val initialWidth = (resources.displayMetrics.widthPixels - 2 * padding).coerceAtLeast(0)
            val gridManager = GridLayoutManager(this, (initialWidth / dp(160)).coerceIn(1, 8))
            val grid = RecyclerView(this).apply {
                layoutManager = gridManager
                adapter = AppGridAdapter(apps, displayId)
                clipToPadding = false
                addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                    val spanCount = (view.width / dp(160)).coerceIn(1, 8)
                    if (spanCount != gridManager.spanCount) {
                        view.post {
                            if (spanCount != gridManager.spanCount) gridManager.spanCount = spanCount
                        }
                    }
                }
            }
            root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        return root
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class AppGridAdapter(
        private val apps: List<ResolveInfo>,
        private val displayId: Int,
    ) : RecyclerView.Adapter<AppGridAdapter.Holder>() {
        inner class Holder(val card: MaterialCardView, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(card)

        override fun getItemCount(): Int = apps.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val card = MaterialCardView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(132)).apply {
                    setMargins(dp(6), dp(6), dp(6), dp(6))
                }
                radius = dp(20).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                isClickable = true
                isFocusable = true
                setCardBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow, 0))
            }
            val icon = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            val label = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                textSize = 14f
                setTextColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0))
            }
            val content = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                })
            }
            card.addView(content)
            return Holder(card, icon, label)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val app = apps[position]
            holder.icon.setImageDrawable(DesktopAppearance.icon(app.loadIcon(packageManager)))
            holder.label.text = app.loadLabel(packageManager)
            holder.card.setOnClickListener { launchApplication(displayId, app.activityInfo.packageName) }
        }
    }

    private fun launchApplication(displayId: Int, targetPackage: String) {
        val appContext = applicationContext
        Thread({
            val result = runCatching { PrivilegedCoreClient(appContext).launch(displayId, targetPackage) }
            runOnUiThread {
                val error = result.exceptionOrNull()?.message ?: result.getOrNull()?.takeUnless { it.success }?.response
                if (error != null) {
                    DesktopFeedback.show(window.decorView, getString(R.string.remote_extended_launch_error, error), longDuration = true)
                }
            }
        }, "remote-extended-launch").apply { isDaemon = true; start() }
    }
}
