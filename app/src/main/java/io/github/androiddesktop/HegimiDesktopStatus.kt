package io.github.androiddesktop

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

/** Worker-thread snapshot. Fields listed in unknownFields carry type defaults, not denials. */
internal class HegimiDesktopStatus(context: Context) {
    private val app = context.applicationContext

    fun probe(): JSONObject {
        val snapshot = JSONObject()
        val unknown = JSONArray()

        fun <T : Any> read(key: String, fallback: T, query: () -> T?): T? {
            val value = try {
                query()
            } catch (error: Exception) {
                if (error is InterruptedException) Thread.currentThread().interrupt()
                null
            } catch (_: LinkageError) {
                null
            }
            if (value == null) unknown.put(key)
            snapshot.put(key, value ?: fallback)
            return value
        }

        val ready = read("coreReady", false) { PrivilegedCoreClient.pingExisting(app) }
        snapshot.put("coreState", when (ready) {
            true -> "ready"
            false -> "not_ready"
            null -> "probe_failed"
        })
        // DesktopCustomizationStore.load() migrates preferences, including unrelated settings.
        val defaultChannel = DesktopCustomization.Default.privilegeChannel.name
        read("preferredChannel", defaultChannel) {
            val prefs = app.getSharedPreferences("androiddesktop.customization.v1", Context.MODE_PRIVATE)
            val stored = prefs.getString("privilege_channel", defaultChannel)
            DesktopPrivilegeChannel.entries.firstOrNull { it.name == stored }?.name
        }

        // Match ShizukuCoreBridge.status without registering sticky listeners or hiding RPC errors.
        val alive = read("shizukuAlive", false) { Shizuku.pingBinder() }
        val granted = read("shizukuGranted", false) {
            when (alive) {
                null -> null
                false -> false
                true -> !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        }
        read("shizukuPrivileged", false) {
            if (granted != true) granted
            else {
                val uid = Shizuku.getUid()
                if (uid < 0) null else uid == 0 || uid == android.os.Process.SHELL_UID
            }
        }
        read("rootAuthorizationRecorded", false) { RootCoreBridge.isAuthorized(app) }
        read("adbConnected", false) { AndroidAdbBridge.isAlreadyConnected() }
        read("locked", false) { app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked }
        read("overlayGranted", false) { Settings.canDrawOverlays(app) }
        read("backgroundSession", false) { DesktopSessionService.requested }
        return snapshot.put("unknownFields", unknown)
    }
}
