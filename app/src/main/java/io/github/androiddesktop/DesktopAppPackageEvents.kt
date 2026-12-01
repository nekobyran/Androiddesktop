package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/** In-process notification of a completed installer session; system package broadcasts remain authoritative. */
internal object DesktopAppPackageEvents {
    private const val ACTION_INSTALL_SUCCEEDED = "io.github.androiddesktop.action.INSTALL_SUCCEEDED"
    private const val EXTRA_PACKAGE = "io.github.androiddesktop.extra.INSTALLED_PACKAGE"

    fun installSucceededFilter(): IntentFilter = IntentFilter(ACTION_INSTALL_SUCCEEDED)

    fun installedPackage(intent: Intent): String? =
        intent.getStringExtra(EXTRA_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() }

    fun notifyInstallSucceeded(context: Context, packageName: String?) {
        context.sendBroadcast(
            Intent(ACTION_INSTALL_SUCCEEDED)
                .setPackage(context.packageName)
                .putExtra(EXTRA_PACKAGE, packageName),
        )
    }
}
