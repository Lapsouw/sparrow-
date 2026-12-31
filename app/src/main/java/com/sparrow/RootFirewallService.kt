package com.sparrow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.util.concurrent.TimeUnit

class RootFirewallService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        if (intent?.action != ACTION_REMOVE_LEGACY_FIREWALL) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        Thread({
            val preferences = getSharedPreferences(MainActivity.PREFERENCES, MODE_PRIVATE)
            try {
                runAsRoot(removeLegacyRulesScript())
                preferences.edit().remove(MainActivity.VPN_ERROR).apply()
            } catch (failure: Exception) {
                Log.e(TAG, "Could not remove legacy Sparrow root firewall rules.", failure)
                preferences.edit()
                    .putString(
                        MainActivity.VPN_ERROR,
                        "Legacy firewall cleanup needs root approval. Rebooting also clears old in-memory rules: " +
                            (failure.message ?: "root access unavailable")
                    )
                    .apply()
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
        }, "SparrowLegacyCleanup").start()
        return START_NOT_STICKY
    }

    private fun runAsRoot(script: String) {
        val process = try {
            ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        } catch (failure: Exception) {
            throw IllegalStateException("Root manager not found; old firewall rules could not be removed.", failure)
        }
        if (!process.waitFor(ROOT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw IllegalStateException("Root firewall cleanup timed out. Approve Sparrow in your root manager.")
        }
        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        if (process.exitValue() != 0) {
            throw IllegalStateException(output.ifBlank { "Root firewall cleanup failed." })
        }
    }

    private fun removeLegacyRulesScript(): String = """
        set -eu
        for ipt in iptables ip6tables; do
          command -v "${'$'}ipt" >/dev/null 2>&1 || { echo "Firewall tool not found: ${'$'}ipt"; exit 1; }
          while "${'$'}ipt" -t filter -D OUTPUT -j $LEGACY_CHAIN 2>/dev/null; do :; done
          "${'$'}ipt" -t filter -F $LEGACY_CHAIN 2>/dev/null || true
          "${'$'}ipt" -t filter -X $LEGACY_CHAIN 2>/dev/null || true
        done
    """.trimIndent()

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Legacy firewall cleanup",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Sparrow legacy firewall cleanup")
            .setContentText("Removing rules from the previous Sparrow version")
            .setOngoing(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_REMOVE_LEGACY_FIREWALL = "com.sparrow.action.REMOVE_LEGACY_FIREWALL"
        private const val TAG = "SparrowLegacyCleanup"
        private const val CHANNEL_ID = "sparrow_legacy_cleanup"
        private const val NOTIFICATION_ID = 42
        private const val LEGACY_CHAIN = "SPARROW"
        private const val ROOT_TIMEOUT_SECONDS = 60L
    }
}
