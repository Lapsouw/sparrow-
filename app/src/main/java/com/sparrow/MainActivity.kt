package com.sparrow

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

data class InstalledApp(val name: String, val packageName: String, val uid: Int)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF39E0B0),
                background = Color(0xFF060D16),
                surface = Color(0xFF101B29),
                onSurface = Color(0xFFE6F2F8)
            )) {
                SparrowScreen()
            }
        }
    }

    companion object {
        const val PREFERENCES = "sparrow_settings"
        const val FIREWALL_ENABLED = "firewall_enabled"
        const val BLOCKED_PACKAGES = "blocked_packages"
        const val VPN_ERROR = "vpn_error"
        const val VPN_REQUEST_ID = "vpn_request_id"
        const val VPN_COMPLETED_ID = "vpn_completed_id"
    }
}

@Composable
private fun SparrowScreen() {
    val context = LocalContext.current
    val activity = context as Activity
    val preferences = remember {
        context.getSharedPreferences(MainActivity.PREFERENCES, Activity.MODE_PRIVATE)
    }
    var apps by remember { mutableStateOf(emptyList<InstalledApp>()) }
    var blocked by remember {
        mutableStateOf(
            preferences.getStringSet(MainActivity.BLOCKED_PACKAGES, emptySet())
                .orEmpty().toSet()
        )
    }
    var enabled by remember {
        mutableStateOf(preferences.getBoolean(MainActivity.FIREWALL_ENABLED, false))
    }
    var message by remember { mutableStateOf(preferences.getString(MainActivity.VPN_ERROR, null)) }
    var pendingStart by remember { mutableStateOf(false) }

    fun applyVpn(action: String) {
        val requestId = preferences.getLong(MainActivity.VPN_REQUEST_ID, 0L) + 1
        preferences.edit()
            .putLong(MainActivity.VPN_REQUEST_ID, requestId)
            .putStringSet(MainActivity.BLOCKED_PACKAGES, blocked)
            .remove(MainActivity.VPN_ERROR)
            .apply()
        message = null
        try {
            context.startForegroundService(
                Intent(context, AppBlockVpnService::class.java).setAction(action)
            )
        } catch (error: Exception) {
            message = "Could not start Sparrow's VPN: ${error.message ?: "service unavailable"}"
            preferences.edit()
                .putBoolean(MainActivity.FIREWALL_ENABLED, false)
                .putString(MainActivity.VPN_ERROR, message)
                .apply()
            enabled = false
        }
    }

    val vpnPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingStart) {
            pendingStart = false
            applyVpn(AppBlockVpnService.ACTION_APPLY)
        } else if (pendingStart) {
            pendingStart = false
            message = "VPN permission was not approved; app blocking is off."
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        pendingStart = true
        val intent = VpnService.prepare(activity)
        if (intent == null) {
            pendingStart = false
            applyVpn(AppBlockVpnService.ACTION_APPLY)
        } else {
            vpnPermission.launch(intent)
        }
    }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            context.packageManager.getInstalledApplications(0)
                .asSequence()
                .filter { it.packageName != context.packageName && it.uid >= FIRST_APP_UID }
                .map {
                    InstalledApp(
                        name = context.packageManager.getApplicationLabel(it).toString(),
                        packageName = it.packageName,
                        uid = it.uid
                    )
                }
                .sortedBy { it.name.lowercase() }
                .toList()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            enabled = preferences.getBoolean(MainActivity.FIREWALL_ENABLED, false)
            message = preferences.getString(MainActivity.VPN_ERROR, null)
            blocked = preferences.getStringSet(MainActivity.BLOCKED_PACKAGES, emptySet())
                .orEmpty().toSet()
            delay(500)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF060D16)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 24.dp)) {
            Text("sparrow", color = Color(0xFFE6F2F8), fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                "APP NETWORK CONTROLS",
                color = Color(0xFF8DA3B5),
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 3.dp, bottom = 20.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (enabled) "VPN blocking enabled" else "VPN blocking disabled",
                        color = Color(0xFFE6F2F8),
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Only apps marked blocked are routed to Sparrow.",
                        color = Color(0xFF8DA3B5),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { shouldEnable ->
                        if (shouldEnable) {
                            if (
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                android.content.pm.PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                pendingStart = true
                                val intent = VpnService.prepare(activity)
                                if (intent == null) {
                                    pendingStart = false
                                    applyVpn(AppBlockVpnService.ACTION_APPLY)
                                } else {
                                    vpnPermission.launch(intent)
                                }
                            }
                        } else {
                            applyVpn(AppBlockVpnService.ACTION_STOP)
                        }
                    }
                )
            }
            if (message != null) {
                Text(message.orEmpty(), color = Color(0xFFFF7B86), fontSize = 12.sp)
            }
            Text(
                "Installed apps",
                color = Color(0xFFE6F2F8),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 14.dp, bottom = 8.dp)
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(apps, key = { it.packageName }) { app ->
                    val isBlocked = app.packageName in blocked
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(app.name, color = Color(0xFFE6F2F8), fontSize = 14.sp)
                            Text(app.packageName, color = Color(0xFF8DA3B5), fontSize = 10.sp)
                        }
                        Switch(
                            checked = !isBlocked,
                            enabled = !enabled,
                            onCheckedChange = { allowed ->
                                val sameUidPackages = apps
                                    .filter { it.uid == app.uid }
                                    .map { it.packageName }
                                    .toSet()
                                blocked = if (allowed) blocked - sameUidPackages
                                else blocked + sameUidPackages
                                preferences.edit()
                                    .putStringSet(MainActivity.BLOCKED_PACKAGES, blocked)
                                    .apply()
                            }
                        )
                    }
                }
            }
        }
    }
}

private const val FIRST_APP_UID = 10_000
