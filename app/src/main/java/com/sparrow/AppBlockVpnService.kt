package com.sparrow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileInputStream
import java.util.concurrent.Executors

class AppBlockVpnService : VpnService() {
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var tunnel: ParcelFileDescriptor? = null
    @Volatile private var reader: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        when (intent?.action ?: ACTION_APPLY) {
            ACTION_STOP -> executor.execute { stopVpn(startId) }
            ACTION_APPLY -> executor.execute { applyConfiguration(startId) }
            else -> {
                reportError(startId, "Unknown Sparrow VPN action.")
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun applyConfiguration(startId: Int) {
        val preferences = getSharedPreferences(MainActivity.PREFERENCES, MODE_PRIVATE)
        var established: ParcelFileDescriptor? = null
        try {
            val installed = packageManager.getInstalledApplications(0)
                .filter { it.uid != applicationInfo.uid && it.uid >= FIRST_APPLICATION_UID }
            val requestedPackages = preferences.getStringSet(MainActivity.BLOCKED_PACKAGES, null)
                ?: migrateBlockedPackages(preferences, installed)
            val blockedPackages = installed.groupBy { it.uid }
                .filterValues { sameUidApps ->
                    sameUidApps.all { it.packageName in requestedPackages }
                }
                .values.flatten()
                .map { it.packageName }
                .distinct()

            if (blockedPackages.isEmpty()) {
                closeTunnel()
            } else {
                val builder = Builder()
                    .setSession("Sparrow app blocking")
                    .setMtu(VPN_MTU)
                    .addAddress(VPN_IPV4_ADDRESS, 32)
                    .addAddress(VPN_IPV6_ADDRESS, 128)
                    .addRoute("0.0.0.0", 0)
                    .addRoute("::", 0)
                blockedPackages.forEach(builder::addAllowedApplication)

                established = builder.establish()
                    ?: throw IllegalStateException(
                        "Android did not establish the VPN. Approve Sparrow's VPN request and retry."
                    )
                val previous = tunnel
                tunnel = established
                startPacketSink(established)
                try {
                    previous?.close()
                } catch (error: Exception) {
                    Log.w(TAG, "Could not close the replaced VPN tunnel.", error)
                }
            }
            preferences.edit()
                .putBoolean(MainActivity.FIREWALL_ENABLED, true)
                .putLong(
                    MainActivity.VPN_COMPLETED_ID,
                    preferences.getLong(MainActivity.VPN_REQUEST_ID, 0L)
                )
                .remove(MainActivity.VPN_ERROR)
                .apply()
            if (blockedPackages.isEmpty()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
        } catch (error: Exception) {
            try {
                established?.close()
            } catch (closeError: Exception) {
                Log.w(TAG, "Could not close failed VPN configuration.", closeError)
            }
            val active = tunnel != null
            Log.e(TAG, "Could not apply Sparrow app-blocking VPN configuration.", error)
            preferences.edit()
                .putBoolean(MainActivity.FIREWALL_ENABLED, active)
                .putLong(
                    MainActivity.VPN_COMPLETED_ID,
                    preferences.getLong(MainActivity.VPN_REQUEST_ID, 0L)
                )
                .putString(MainActivity.VPN_ERROR, error.message ?: "VPN setup failed.")
                .apply()
            if (!active) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
        }
    }

    private fun stopVpn(startId: Int) {
        val preferences = getSharedPreferences(MainActivity.PREFERENCES, MODE_PRIVATE)
        closeTunnel()
        preferences.edit()
            .putBoolean(MainActivity.FIREWALL_ENABLED, false)
            .putLong(
                MainActivity.VPN_COMPLETED_ID,
                preferences.getLong(MainActivity.VPN_REQUEST_ID, 0L)
            )
            .remove(MainActivity.VPN_ERROR)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }

    private fun migrateBlockedPackages(
        preferences: android.content.SharedPreferences,
        installed: List<ApplicationInfo>
    ): Set<String> {
        val oldAllowed = preferences.getStringSet("allowed_packages", null)
        val blockedSystem = preferences.getStringSet("blocked_system_packages", emptySet()).orEmpty()
        val blocked = if (oldAllowed == null) {
            installed.map { it.packageName }.toSet()
        } else {
            installed.groupBy { it.uid }.values
                .filter { sameUidApps ->
                    sameUidApps.all { app ->
                        if ((app.flags and ApplicationInfo.FLAG_SYSTEM) != 0) {
                            app.packageName in blockedSystem
                        } else {
                            app.packageName !in oldAllowed
                        }
                    }
                }
                .flatten()
                .map { it.packageName }
                .toSet()
        }
        preferences.edit().putStringSet(MainActivity.BLOCKED_PACKAGES, blocked).apply()
        return blocked
    }

    private fun reportError(startId: Int, message: String) {
        getSharedPreferences(MainActivity.PREFERENCES, MODE_PRIVATE).edit()
            .putString(MainActivity.VPN_ERROR, message)
            .putLong(
                MainActivity.VPN_COMPLETED_ID,
                getSharedPreferences(MainActivity.PREFERENCES, MODE_PRIVATE)
                    .getLong(MainActivity.VPN_REQUEST_ID, 0L)
            )
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }

    private fun startPacketSink(descriptor: ParcelFileDescriptor) {
        val nextReader = Thread({ discardPackets(descriptor) }, "SparrowVpnDrop").apply {
            isDaemon = true
            start()
        }
        reader = nextReader
    }

    private fun discardPackets(descriptor: ParcelFileDescriptor) {
        try {
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val packet = ByteArray(VPN_MTU)
                val pollDescriptor = StructPollfd().apply {
                    fd = descriptor.fileDescriptor
                    events = OsConstants.POLLIN.toShort()
                }
                while (tunnel === descriptor) {
                    if (Os.poll(arrayOf(pollDescriptor), POLL_TIMEOUT_MILLIS) == 0) continue
                    val events = pollDescriptor.revents.toInt()
                    if ((events and OsConstants.POLLIN) == 0) {
                        if ((events and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)) != 0) {
                            break
                        }
                        continue
                    }
                    if (input.read(packet) < 0) break
                }
            }
        } catch (error: Exception) {
            if (tunnel === descriptor) {
                Log.e(TAG, "Sparrow VPN packet sink stopped unexpectedly.", error)
                getSharedPreferences(MainActivity.PREFERENCES, MODE_PRIVATE).edit()
                    .putBoolean(MainActivity.FIREWALL_ENABLED, false)
                    .putString(
                        MainActivity.VPN_ERROR,
                        "The VPN packet filter stopped unexpectedly. Restart app blocking to recover."
                    )
                    .apply()
                closeTunnel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun closeTunnel() {
        val previous = tunnel
        tunnel = null
        reader?.interrupt()
        reader = null
        try {
            previous?.close()
        } catch (error: Exception) {
            Log.w(TAG, "Could not close the previous VPN tunnel.", error)
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Sparrow app blocking", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, AppBlockVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Sparrow app blocking")
            .setContentText("Blocked apps are isolated from network access")
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "Stop",
                    stopIntent
                ).build()
            )
            .build()
    }

    override fun onRevoke() {
        getSharedPreferences(MainActivity.PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(MainActivity.FIREWALL_ENABLED, false)
            .putString(MainActivity.VPN_ERROR, "Android revoked Sparrow's VPN permission.")
            .apply()
        closeTunnel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onRevoke()
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    override fun onDestroy() {
        closeTunnel()
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_APPLY = "com.sparrow.action.APPLY_VPN"
        const val ACTION_STOP = "com.sparrow.action.STOP_VPN"
        private const val TAG = "SparrowAppBlockVpn"
        private const val CHANNEL_ID = "sparrow_app_blocking"
        private const val NOTIFICATION_ID = 43
        private const val FIRST_APPLICATION_UID = 10_000
        private const val VPN_MTU = 1500
        private const val POLL_TIMEOUT_MILLIS = 500
        private const val VPN_IPV4_ADDRESS = "10.111.222.1"
        private const val VPN_IPV6_ADDRESS = "fd00:111:222::1"
    }
}

class AppBlockVpnBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val preferences = context.getSharedPreferences(MainActivity.PREFERENCES, Context.MODE_PRIVATE)
        if (!preferences.getBoolean(MainActivity.FIREWALL_ENABLED, false)) return
        try {
            context.startForegroundService(
                Intent(context, AppBlockVpnService::class.java)
                    .setAction(AppBlockVpnService.ACTION_APPLY)
            )
        } catch (error: Exception) {
            Log.e(TAG, "Could not restart Sparrow's VPN after boot.", error)
            preferences.edit()
                .putString(
                    MainActivity.VPN_ERROR,
                    "Android did not allow the VPN to restart after reboot: ${error.message ?: "service unavailable"}."
                )
                .apply()
        }
    }

    companion object {
        private const val TAG = "SparrowVpnBootReceiver"
    }
}
