package com.sparrow

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.net.TrafficStats
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.provider.Settings
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

private val Ink = Color(0xFFE6F2F8)
private val Muted = Color(0xFF8DA3B5)
private val Green = Color(0xFF39E0B0)
private val Cyan = Color(0xFF35C8FF)
private val Mint = Color(0xFF12352F)
private val Paper = Color(0xFF060D16)
private val Panel = Color(0xFF101B29)
private val PanelAlt = Color(0xFF0B1520)
private val Orange = Color(0xFFFFB547)

data class InstalledApp(
    val name: String,
    val packageNames: Set<String>,
    val systemPackageNames: Set<String>,
    val icon: Drawable,
    val uid: Int,
    val category: String,
    val foregroundMillis: Long,
    val weeklyLaunches: Int
) {
    val isSystem: Boolean get() = systemPackageNames.isNotEmpty()
}

private data class TrafficSample(
    val receivedRate: Long,
    val sentRate: Long,
    val available: Boolean
)

private data class StorageSpace(val totalBytes: Long, val availableBytes: Long) {
    val usedBytes: Long get() = (totalBytes - availableBytes).coerceAtLeast(0L)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val legacyRootEnabled = preferences.getString(FIREWALL_MODE, null) == ROOT_MODE &&
            preferences.getBoolean(FIREWALL_ENABLED, false)
        if (preferences.getString(FIREWALL_MODE, null) != VPN_MODE) {
            preferences.edit()
                .putString(FIREWALL_MODE, VPN_MODE)
                .apply()
        }
        if (legacyRootEnabled) {
            preferences.edit().putBoolean(FIREWALL_ENABLED, false).apply()
            try {
                startForegroundService(
                    Intent(this, RootFirewallService::class.java)
                        .setAction(RootFirewallService.ACTION_REMOVE_LEGACY_FIREWALL)
                )
            } catch (failure: Exception) {
                preferences.edit()
                    .putString(
                        VPN_ERROR,
                        "Could not start cleanup of old root firewall rules. Rebooting clears in-memory rules: " +
                            (failure.message ?: "service unavailable")
                    )
                    .apply()
            }
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Green,
                onPrimary = Color.White,
                background = Paper,
                surface = Panel,
                onSurface = Ink
            )) {
                SparrowScreen(this)
            }
        }
    }

    companion object {
        const val PREFERENCES = "sparrow_settings"
        const val FIREWALL_ENABLED = "firewall_enabled"
        const val BLOCKED_PACKAGES = "blocked_packages"
        const val KNOWN_PACKAGES = "known_packages"
        const val VPN_ERROR = "vpn_error"
        const val VPN_REQUEST_ID = "vpn_request_id"
        const val VPN_COMPLETED_ID = "vpn_completed_id"
        const val ROUTER_ADMIN_URL = "router_admin_url"
        const val FIREWALL_MODE = "firewall_mode"
        const val ROOT_MODE = "root"
        const val VPN_MODE = "vpn"
    }
}

@Composable
private fun SparrowScreen(activity: Activity) {
    val preferences = remember {
        activity.getSharedPreferences(MainActivity.PREFERENCES, Activity.MODE_PRIVATE)
    }
    var activeTab by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf(emptyList<InstalledApp>()) }
    var blocked by remember {
        mutableStateOf(
            preferences.getStringSet(MainActivity.BLOCKED_PACKAGES, emptySet())
                .orEmpty().toSet()
        )
    }
    var firewallEnabled by remember {
        mutableStateOf(preferences.getBoolean(MainActivity.FIREWALL_ENABLED, false))
    }
    var message by remember { mutableStateOf(preferences.getString(MainActivity.VPN_ERROR, null)) }
    var confirmEnable by remember { mutableStateOf(false) }
    var pendingSystemBlock by remember { mutableStateOf<InstalledApp?>(null) }
    var vpnConsentPending by remember { mutableStateOf(false) }
    var vpnPermissionGranted by remember { mutableStateOf(VpnService.prepare(activity) == null) }
    var usageAccessGranted by remember { mutableStateOf(hasUsageAccess(activity)) }
    var refreshApps by remember { mutableIntStateOf(0) }
    var dailyTraffic by remember {
        mutableStateOf(preferences.getLong(DAILY_TRAFFIC_BYTES, 0L))
    }
    var traffic by remember { mutableStateOf(TrafficSample(0L, 0L, false)) }
    var storage by remember { mutableStateOf(readStorageSpace()) }
    val graph = remember { mutableStateListOf<Float>() }

    fun applyVpn(action: String) {
        val requestId = preferences.getLong(MainActivity.VPN_REQUEST_ID, 0L) + 1L
        preferences.edit()
            .putStringSet(MainActivity.BLOCKED_PACKAGES, blocked)
            .putLong(MainActivity.VPN_REQUEST_ID, requestId)
            .remove(MainActivity.VPN_ERROR)
            .apply()
        message = null
        try {
            activity.startForegroundService(
                Intent(activity, AppBlockVpnService::class.java).setAction(action)
            )
        } catch (error: Exception) {
            message = "Could not start Sparrow's VPN: ${error.message ?: "service unavailable"}"
            preferences.edit()
                .putBoolean(MainActivity.FIREWALL_ENABLED, false)
                .putString(MainActivity.VPN_ERROR, message)
                .apply()
            firewallEnabled = false
        }
    }

    fun saveBlockedPackages(nextBlocked: Set<String>) {
        blocked = nextBlocked
        preferences.edit().putStringSet(MainActivity.BLOCKED_PACKAGES, nextBlocked).apply()
        if (firewallEnabled) applyVpn(AppBlockVpnService.ACTION_APPLY)
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        vpnPermissionGranted = result.resultCode == Activity.RESULT_OK
        if (vpnPermissionGranted && vpnConsentPending) {
            vpnConsentPending = false
            applyVpn(AppBlockVpnService.ACTION_APPLY)
        } else if (vpnConsentPending) {
            vpnConsentPending = false
            message = "VPN permission was not approved; app blocking is off."
        }
    }

    fun requestVpnConsent() {
        vpnConsentPending = true
        val consentIntent = VpnService.prepare(activity)
        if (consentIntent == null) {
            vpnPermissionGranted = true
            vpnConsentPending = false
            applyVpn(AppBlockVpnService.ACTION_APPLY)
        } else {
            vpnPermissionLauncher.launch(consentIntent)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            message = "Notifications are disabled; Android may hide Sparrow's ongoing VPN notification."
        }
        requestVpnConsent()
    }

    val usageSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        usageAccessGranted = hasUsageAccess(activity)
        refreshApps++
    }

    LaunchedEffect(refreshApps) {
        val previouslyBlocked = blocked
        val loaded = withContext(Dispatchers.IO) {
            loadInstalledApps(activity, preferences, usageAccessGranted)
        }
        apps = loaded.first
        blocked = loaded.second
        if (firewallEnabled && (loaded.second - previouslyBlocked).isNotEmpty()) {
            applyVpn(AppBlockVpnService.ACTION_APPLY)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            refreshApps++
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            firewallEnabled = preferences.getBoolean(MainActivity.FIREWALL_ENABLED, false)
            message = preferences.getString(MainActivity.VPN_ERROR, null)
            blocked = preferences.getStringSet(MainActivity.BLOCKED_PACKAGES, emptySet())
                .orEmpty().toSet()
            delay(500)
        }
    }

    LaunchedEffect(Unit) {
        var previousReceived = -1L
        var previousSent = -1L
        while (true) {
            val sample = withContext(Dispatchers.IO) {
                TrafficStats.getTotalRxBytes() to TrafficStats.getTotalTxBytes()
            }
            val available = sample.first >= 0L && sample.second >= 0L
            val receivedDelta = if (available && previousReceived >= 0L && sample.first >= previousReceived) {
                sample.first - previousReceived
            } else 0L
            val sentDelta = if (available && previousSent >= 0L && sample.second >= previousSent) {
                sample.second - previousSent
            } else 0L
            traffic = TrafficSample(receivedDelta, sentDelta, available)
            if (available) dailyTraffic = recordDailyTraffic(preferences, sample.first, sample.second)
            graph.add((receivedDelta + sentDelta).toFloat())
            if (graph.size > 48) graph.removeAt(0)
            previousReceived = sample.first
            previousSent = sample.second
            delay(1_000)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            storage = withContext(Dispatchers.IO) { readStorageSpace() }
            usageAccessGranted = hasUsageAccess(activity)
            delay(15_000)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Paper) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SparrowLogo(Modifier.size(42.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("sparrow", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = Ink)
                    Text("YOUR DATA, UNDER CONTROL", fontSize = 9.sp, color = Muted, letterSpacing = 1.1.sp)
                }
                Text(
                    if (firewallEnabled) "GUARD ON" else "GUARD OFF",
                    color = if (firewallEnabled) Green else Muted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                    .background(PanelAlt, RoundedCornerShape(14.dp)).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TabButton("Phone", activeTab == 0, Modifier.weight(1f)) { activeTab = 0 }
                TabButton("Tools", activeTab == 1, Modifier.weight(1f)) { activeTab = 1 }
                TabButton("Broadband", activeTab == 2, Modifier.weight(1f)) { activeTab = 2 }
            }
            if (message != null) {
                Text(
                    message.orEmpty(),
                    color = Color(0xFFFF7B86),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                )
            }
            when (activeTab) {
                0 -> PhoneDashboard(
                    apps = apps,
                    blocked = blocked,
                    enabled = firewallEnabled,
                    usageAccessGranted = usageAccessGranted,
                    vpnPermissionGranted = vpnPermissionGranted,
                    traffic = traffic,
                    dailyTraffic = dailyTraffic,
                    storage = storage,
                    graph = graph,
                    onRequestUsageAccess = {
                        try {
                            usageSettingsLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        } catch (error: ActivityNotFoundException) {
                            message = "Android usage access settings are unavailable."
                        }
                    },
                    onFirewallChange = { enable ->
                        if (enable) confirmEnable = true
                        else applyVpn(AppBlockVpnService.ACTION_STOP)
                    },
                    onAppChange = { app, isAllowed ->
                        val nextBlocked = if (isAllowed) blocked - app.packageNames
                        else blocked + app.packageNames
                        if (app.isSystem && !isAllowed) pendingSystemBlock = app
                        else saveBlockedPackages(nextBlocked)
                    }
                )
                1 -> DeviceToolsDashboard(activity, apps)
                else -> BroadbandDashboard(activity, preferences)
            }
        }
    }

    if (confirmEnable) {
        AlertDialog(
            onDismissRequest = { confirmEnable = false },
            title = { Text("Enable app blocking?") },
            text = {
                Text(
                    "Sparrow starts with all installed apps blocked. Apps you allow will bypass its local VPN. " +
                        "This includes system apps; some device features may stop working until you allow them. " +
                        "Core Android UIDs below 10000 cannot be blocked. Android permits only one active VPN."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnable = false
                    if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        requestVpnConsent()
                    }
                }) { Text("Continue") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnable = false }) { Text("Cancel") }
            }
        )
    }

    pendingSystemBlock?.let { app ->
        AlertDialog(
            onDismissRequest = { pendingSystemBlock = null },
            title = { Text("Block system app traffic?") },
            text = {
                Text("Blocking ${app.name} may interrupt Android or device features that depend on it.")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingSystemBlock = null
                    saveBlockedPackages(blocked + app.packageNames)
                }) { Text("Block app") }
            },
            dismissButton = {
                TextButton(onClick = { pendingSystemBlock = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun PhoneDashboard(
    apps: List<InstalledApp>,
    blocked: Set<String>,
    enabled: Boolean,
    usageAccessGranted: Boolean,
    vpnPermissionGranted: Boolean,
    traffic: TrafficSample,
    dailyTraffic: Long,
    storage: StorageSpace,
    graph: List<Float>,
    onRequestUsageAccess: () -> Unit,
    onFirewallChange: (Boolean) -> Unit,
    onAppChange: (InstalledApp, Boolean) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { UsageCard(traffic, dailyTraffic, storage, graph) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("VPN app blocking", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (!vpnPermissionGranted) "Android approval required"
                        else if (enabled) "Only allowed apps bypass Sparrow"
                        else "Installed apps are blocked when you enable the guard",
                        color = Muted,
                        fontSize = 10.sp
                    )
                }
                Switch(checked = enabled, onCheckedChange = onFirewallChange)
            }
        }
        if (!usageAccessGranted) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth().background(PanelAlt, RoundedCornerShape(14.dp)).padding(12.dp)
                ) {
                    Text("Enable frequent-use ordering", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Text(
                        "Grant Usage Access so Sparrow can sort the app grid by launches over the last 7 days. " +
                            "Usage data stays on this device.",
                        color = Muted,
                        fontSize = 10.sp
                    )
                    TextButton(onClick = onRequestUsageAccess) {
                        Text("Open Usage Access settings", color = Cyan)
                    }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("All installed apps", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Frequent first · ${apps.size} apps · all blockable apps start blocked",
                        color = Muted,
                        fontSize = 10.sp
                    )
                    Text("Switch on = allow network · core UIDs are tracked only", color = Muted, fontSize = 9.sp)
                }
                Text(if (enabled) "GUARD ON" else "GUARD OFF", color = if (enabled) Green else Muted, fontSize = 9.sp)
            }
        }
        if (apps.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Loading installed apps…", color = Muted, fontSize = 12.sp)
            }
        } else {
            items(apps, key = { it.uid }) { app ->
                val isAllowed = app.uid < FIRST_APPLICATION_UID ||
                    app.packageNames.any { it !in blocked }
                AppGridTile(
                    app = app,
                    allowed = isAllowed,
                    enabled = enabled,
                    onChange = { onAppChange(app, it) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun UsageCard(
    traffic: TrafficSample,
    dailyTraffic: Long,
    storage: StorageSpace,
    graph: List<Float>
) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(17.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("TODAY'S DATA TRAFFIC", color = Muted, fontSize = 10.sp, letterSpacing = 1.1.sp)
                Spacer(Modifier.height(5.dp))
                Text(
                    if (traffic.available) formatBytes(dailyTraffic) else "Unavailable",
                    color = Color.White,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold
                )
                Text("Measured while Sparrow is running · resets at midnight", color = Muted, fontSize = 9.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("● LIVE", color = Green, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(if (traffic.available) "↓ ${formatBytes(traffic.receivedRate)}/s" else "↓ —", color = Ink, fontSize = 10.sp)
                Text(if (traffic.available) "↑ ${formatBytes(traffic.sentRate)}/s" else "↑ —", color = Muted, fontSize = 10.sp)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(72.dp).padding(top = 8.dp)) {
            for (index in 1..3) {
                val y = size.height * index / 4
                drawLine(Color(0xFF203746), Offset(0f, y), Offset(size.width, y), 1f)
            }
            if (graph.size > 1) {
                val maxValue = (graph.maxOrNull() ?: 1f).coerceAtLeast(1f)
                val path = Path()
                graph.forEachIndexed { index, value ->
                    val x = size.width * index / (graph.lastIndex)
                    val y = size.height - (value / maxValue * size.height * .85f)
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Green, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("PHONE STORAGE", color = Muted, fontSize = 9.sp, letterSpacing = .8.sp)
                Text(
                    "${formatBytes(storage.usedBytes)} used of ${formatBytes(storage.totalBytes)}",
                    color = Ink,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text("${formatBytes(storage.availableBytes)} available", color = Muted, fontSize = 9.sp)
            }
            Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                val fraction = if (storage.totalBytes > 0) {
                    (storage.usedBytes.toFloat() / storage.totalBytes).coerceIn(0f, 1f)
                } else 0f
                Canvas(Modifier.fillMaxSize()) {
                    drawArc(
                        Color(0xFF203746),
                        0f,
                        360f,
                        false,
                        style = Stroke(width = 4.dp.toPx())
                    )
                    drawArc(
                        Cyan,
                        -90f,
                        fraction * 360f,
                        false,
                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }
        }
    }
}

@Composable
private fun AppGridTile(
    app: InstalledApp,
    allowed: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.height(88.dp)
            .background(Panel, RoundedCornerShape(14.dp))
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AndroidView(
            factory = { context ->
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = app.name
                }
            },
            update = { it.setImageDrawable(app.icon) },
            modifier = Modifier.size(31.dp)
        )
        Spacer(Modifier.width(7.dp))
        Column(Modifier.weight(1f)) {
            Text(app.name, color = Ink, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(
                when {
                    app.uid < FIRST_APPLICATION_UID -> "CORE UID · TRACKED ONLY"
                    enabled && !allowed -> "BLOCKED"
                    allowed -> "ALLOWED"
                    else -> "WILL BE BLOCKED"
                },
                color = if (enabled && !allowed) Orange else if (allowed) Green else Muted,
                fontSize = 8.sp
            )
            Text(
                if (app.weeklyLaunches > 0 || app.foregroundMillis > 0) {
                    "7d · ${app.weeklyLaunches} opens"
                } else app.category,
                color = Muted,
                fontSize = 8.sp,
                maxLines = 1
            )
        }
        Switch(
            checked = allowed,
            onCheckedChange = onChange,
            enabled = !enabled && app.uid >= FIRST_APPLICATION_UID,
            modifier = Modifier.size(width = 42.dp, height = 28.dp)
        )
    }
}

@Composable
private fun TabButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .background(if (selected) Panel else Color.Transparent, RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (selected) Ink else Muted, fontSize = 11.sp)
    }
}

@Composable
private fun SparrowLogo(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawCircle(Green)
        val path = Path().apply {
            moveTo(size.width * .22f, size.height * .68f)
            cubicTo(size.width * .42f, size.height * .12f, size.width * .79f, size.height * .21f, size.width * .79f, size.height * .21f)
            cubicTo(size.width * .65f, size.height * .39f, size.width * .54f, size.height * .53f, size.width * .22f, size.height * .68f)
        }
        drawPath(path, Color.White, style = Stroke(width = size.width * .08f, cap = StrokeCap.Round))
    }
}

private suspend fun loadInstalledApps(
    activity: Activity,
    preferences: android.content.SharedPreferences,
    canReadUsage: Boolean
): Pair<List<InstalledApp>, Set<String>> = withContext(Dispatchers.IO) {
    val packageManager = activity.packageManager
    val installed = packageManager.getInstalledApplications(0)
        .filter { it.uid != activity.applicationInfo.uid }
    val packages = installed.map { it.packageName }.toSet()
    val blockablePackages = installed.filter { it.uid >= FIRST_APPLICATION_UID }
        .map { it.packageName }.toSet()
    val savedBlocked = preferences.getStringSet(MainActivity.BLOCKED_PACKAGES, null)
    val oldAllowed = preferences.getStringSet("allowed_packages", null)
    val oldSystemBlocked = preferences.getStringSet("blocked_system_packages", emptySet()).orEmpty()
    val known = preferences.getStringSet(MainActivity.KNOWN_PACKAGES, null)
    val newlyInstalled = if (known == null) emptySet() else blockablePackages - known
    val nextBlocked = when {
        savedBlocked != null -> (savedBlocked intersect blockablePackages) + newlyInstalled
        oldAllowed != null -> installed.filter {
            it.uid >= FIRST_APPLICATION_UID &&
                if ((it.flags and ApplicationInfo.FLAG_SYSTEM) != 0) {
                    it.packageName in oldSystemBlocked
                } else {
                    it.packageName !in oldAllowed
                }
        }.map { it.packageName }.toSet()
        else -> blockablePackages
    }
    preferences.edit()
        .putStringSet(MainActivity.BLOCKED_PACKAGES, nextBlocked)
        .putStringSet(MainActivity.KNOWN_PACKAGES, packages)
        .apply()

    val usageByPackage = if (canReadUsage) {
        val manager = activity.getSystemService(UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        manager.queryUsageStats(UsageStatsManager.INTERVAL_WEEKLY, end - WEEK_MILLIS, end)
            .orEmpty()
            .associate { it.packageName to it.totalTimeInForeground }
    } else emptyMap()
    val launchesByPackage = if (canReadUsage) {
        val manager = activity.getSystemService(UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        val events = manager.queryEvents(end - WEEK_MILLIS, end)
        val event = UsageEvents.Event()
        val launches = mutableMapOf<String, Int>()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val isLaunch = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (isLaunch) launches[event.packageName] = (launches[event.packageName] ?: 0) + 1
        }
        launches
    } else emptyMap()

    val grouped = installed.groupBy { it.uid }.map { (uid, sameUidApps) ->
        val systemPackages = sameUidApps
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
            .map { it.packageName }
            .toSet()
        val category = sameUidApps.map(::appCategory).firstOrNull { it != "Other" }
            ?: if (systemPackages.isNotEmpty()) "System" else "Other"
        val icon = try {
            packageManager.getApplicationIcon(sameUidApps.first())
        } catch (_: Exception) {
            packageManager.defaultActivityIcon
        }
        InstalledApp(
            name = sameUidApps.map { packageManager.getApplicationLabel(it).toString() }
                .distinct().sorted().joinToString(" · "),
            packageNames = sameUidApps.map { it.packageName }.toSet(),
            systemPackageNames = systemPackages,
            icon = icon,
            uid = uid,
            category = category,
            foregroundMillis = sameUidApps.sumOf { usageByPackage[it.packageName] ?: 0L },
            weeklyLaunches = sameUidApps.sumOf { launchesByPackage[it.packageName] ?: 0 }
        )
    }.sortedWith(
        compareByDescending<InstalledApp> { it.weeklyLaunches }
            .thenByDescending { it.foregroundMillis }
            .thenBy { it.name.lowercase(Locale.ROOT) }
    )
    grouped to nextBlocked
}

private fun hasUsageAccess(activity: Activity): Boolean {
    val appOps = activity.getSystemService(AppOpsManager::class.java)
    return appOps.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        activity.packageName
    ) == AppOpsManager.MODE_ALLOWED
}

private fun readStorageSpace(): StorageSpace {
    val stats = StatFs(Environment.getDataDirectory().path)
    return StorageSpace(stats.totalBytes, stats.availableBytes.coerceAtMost(stats.totalBytes))
}

private fun recordDailyTraffic(
    preferences: android.content.SharedPreferences,
    received: Long,
    sent: Long
): Long {
    val today = LocalDate.now().toString()
    val oldDay = preferences.getString(DAILY_TRAFFIC_DAY, null)
    val previousReceived = preferences.getLong(DAILY_LAST_RECEIVED, -1L)
    val previousSent = preferences.getLong(DAILY_LAST_SENT, -1L)
    val total = if (oldDay != today) {
        0L
    } else {
        val rxDelta = if (previousReceived >= 0L && received >= previousReceived) received - previousReceived else 0L
        val txDelta = if (previousSent >= 0L && sent >= previousSent) sent - previousSent else 0L
        (preferences.getLong(DAILY_TRAFFIC_BYTES, 0L) + rxDelta + txDelta).coerceAtLeast(0L)
    }
    preferences.edit()
        .putString(DAILY_TRAFFIC_DAY, today)
        .putLong(DAILY_TRAFFIC_BYTES, total)
        .putLong(DAILY_LAST_RECEIVED, received)
        .putLong(DAILY_LAST_SENT, sent)
        .apply()
    return total
}

private fun appCategory(info: ApplicationInfo): String = when (info.category) {
    ApplicationInfo.CATEGORY_GAME -> "Games"
    ApplicationInfo.CATEGORY_AUDIO -> "Audio"
    ApplicationInfo.CATEGORY_VIDEO -> "Video"
    ApplicationInfo.CATEGORY_IMAGE -> "Images"
    ApplicationInfo.CATEGORY_SOCIAL -> "Social"
    ApplicationInfo.CATEGORY_NEWS -> "News"
    ApplicationInfo.CATEGORY_MAPS -> "Maps"
    ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Productivity"
    else -> "Other"
}

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.ROOT, if (value >= 100) "%.0f %s" else "%.1f %s", value, units[unit])
}

private const val FIRST_APPLICATION_UID = 10_000
private const val WEEK_MILLIS = 7L * 24L * 60L * 60L * 1000L
private const val DAILY_TRAFFIC_DAY = "daily_traffic_day"
private const val DAILY_TRAFFIC_BYTES = "daily_traffic_bytes"
private const val DAILY_LAST_RECEIVED = "daily_last_received"
private const val DAILY_LAST_SENT = "daily_last_sent"
