package com.sparrow

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val ToolInk = Color(0xFFE6F2F8)
private val ToolMuted = Color(0xFF8DA3B5)
private val ToolCyan = Color(0xFF35C8FF)
private val ToolOrange = Color(0xFFFFB547)
private val ToolPanel = Color(0xFF101B29)
private val ToolPanelAlt = Color(0xFF0B1520)

private data class StorageFile(
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val modifiedMillis: Long
) {
    val typeLabel: String
        get() = mimeType.substringAfter('/', "Unknown").replaceFirstChar { it.uppercase() }
}

private enum class StorageSort(val label: String) {
    Important("Important"),
    Type("Type"),
    Largest("Largest"),
    Newest("Newest")
}

@Composable
fun DeviceToolsDashboard(activity: Activity, apps: List<InstalledApp>) {
    var selectedTool by remember { mutableStateOf("Storage") }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)
                .background(ToolPanelAlt, RoundedCornerShape(14.dp)).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("Storage", "Battery", "Cloud & email").forEach { label ->
                Surface(
                    modifier = Modifier.weight(1f).clickable { selectedTool = label },
                    shape = RoundedCornerShape(11.dp),
                    color = if (selectedTool == label) ToolPanel else Color.Transparent
                ) {
                    Text(
                        label,
                        modifier = Modifier.padding(vertical = 11.dp),
                        color = if (selectedTool == label) ToolInk else ToolMuted,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        when (selectedTool) {
            "Storage" -> StorageCleanupDashboard(activity)
            "Battery" -> BatteryDashboard(activity, apps)
            else -> CloudCleanupDashboard(activity)
        }
    }
}

@Composable
private fun StorageCleanupDashboard(activity: Activity) {
    val preferences = remember { activity.getSharedPreferences(MainActivity.PREFERENCES, Activity.MODE_PRIVATE) }
    var treeUri by remember {
        mutableStateOf(preferences.getString(STORAGE_TREE_URI, null)?.let(Uri::parse))
    }
    var files by remember { mutableStateOf(emptyList<StorageFile>()) }
    var favoriteUris by remember {
        mutableStateOf(preferences.getStringSet(STORAGE_FAVORITES, emptySet()).orEmpty().toSet())
    }
    var sort by remember { mutableStateOf(StorageSort.Important) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<StorageFile?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                activity.contentResolver.takePersistableUriPermission(uri, flags)
                treeUri = uri
                preferences.edit().putString(STORAGE_TREE_URI, uri.toString()).apply()
                error = null
                refresh++
            } catch (failure: SecurityException) {
                error = "Folder access could not be saved: ${failure.message ?: "permission denied"}"
            }
        }
    }

    LaunchedEffect(treeUri, refresh) {
        val selectedTree = treeUri ?: return@LaunchedEffect
        loading = true
        try {
            files = withContext(Dispatchers.IO) { scanSelectedTree(activity, selectedTree) }
            error = null
        } catch (failure: Exception) {
            error = "Could not scan this folder: ${failure.message ?: "provider unavailable"}"
        } finally {
            loading = false
        }
    }

    val visibleFiles = remember(files, sort, favoriteUris, query) {
        val filtered = files.filter {
            query.isBlank() || it.name.contains(query, ignoreCase = true) ||
                it.mimeType.contains(query, ignoreCase = true)
        }
        when (sort) {
            StorageSort.Important -> filtered.sortedWith(
                compareByDescending<StorageFile> { it.uri.toString() in favoriteUris }
                    .thenByDescending { it.sizeBytes }
            )
            StorageSort.Type -> filtered.sortedWith(
                compareBy<StorageFile> { it.typeLabel }.thenByDescending { it.sizeBytes }
            )
            StorageSort.Largest -> filtered.sortedByDescending { it.sizeBytes }
            StorageSort.Newest -> filtered.sortedByDescending { it.modifiedMillis }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 20.dp, end = 20.dp, bottom = 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        item {
            ToolHeader(
                "STORAGE CLEANUP",
                "Choose a folder; Sparrow only scans files you explicitly grant access to."
            )
        }
        item {
            TextButton(onClick = { folderPicker.launch(treeUri) }) {
                Text(if (treeUri == null) "Choose a folder to scan" else "Choose a different folder", color = ToolCyan)
            }
        }
        if (treeUri != null) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Filter by filename or file type") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    StorageSort.entries.forEach { option ->
                        TextButton(onClick = { sort = option }, modifier = Modifier.weight(1f)) {
                            Text(option.label, color = if (sort == option) ToolCyan else ToolMuted, fontSize = 9.sp)
                        }
                    }
                }
            }
            item {
                Text(
                    when {
                        loading -> "Scanning selected folder…"
                        files.isEmpty() -> "No files found in the selected folder."
                        else -> "${visibleFiles.size} files · ${formatBytes(files.sumOf { it.sizeBytes })} scanned"
                    },
                    color = ToolMuted,
                    fontSize = 10.sp
                )
            }
        }
        error?.let { problem ->
            item { Text(problem, color = Color(0xFFFF7B86), fontSize = 11.sp) }
        }
        items(visibleFiles, key = { it.uri.toString() }) { file ->
            val important = file.uri.toString() in favoriteUris
            Column(
                Modifier.fillMaxWidth().background(ToolPanel, RoundedCornerShape(14.dp)).padding(12.dp)
            ) {
                Text(file.name, color = ToolInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                Text(
                    "${file.typeLabel} · ${formatBytes(file.sizeBytes)} · " +
                        if (file.modifiedMillis > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(file.modifiedMillis))
                        else "Date unknown",
                    color = ToolMuted,
                    fontSize = 9.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        favoriteUris = if (important) favoriteUris - file.uri.toString()
                        else favoriteUris + file.uri.toString()
                        preferences.edit().putStringSet(STORAGE_FAVORITES, favoriteUris).apply()
                    }) {
                        Text(if (important) "★ Important" else "☆ Mark important", color = ToolCyan, fontSize = 10.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { pendingDelete = file }) {
                        Text("Delete", color = ToolOrange, fontSize = 10.sp)
                    }
                }
            }
        }
        item {
            Text(
                "Sparrow never auto-deletes files. Review each item and confirm deletion individually.",
                color = ToolMuted,
                fontSize = 10.sp
            )
        }
    }

    pendingDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete this file?") },
            text = { Text("${file.name} · ${formatBytes(file.sizeBytes)}. This removes it from the selected folder.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    try {
                        if (!DocumentsContract.deleteDocument(activity.contentResolver, file.uri)) {
                            error = "The storage provider did not delete ${file.name}."
                        } else {
                            favoriteUris = favoriteUris - file.uri.toString()
                            preferences.edit().putStringSet(STORAGE_FAVORITES, favoriteUris).apply()
                            refresh++
                        }
                    } catch (failure: Exception) {
                        error = "Could not delete ${file.name}: ${failure.message ?: "provider refused the request"}"
                    }
                }) { Text("Delete file") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun BatteryDashboard(activity: Activity, apps: List<InstalledApp>) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 20.dp, end = 20.dp, bottom = 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        item {
            ToolHeader(
                "BATTERY MANAGEMENT",
                "Use Android's per-app battery controls to restrict background work. Sparrow cannot force-stop apps."
            )
        }
        item {
            ToolCard(
                "Sparrow battery settings",
                "Allowing Sparrow to run without battery optimization may reduce VPN interruptions, but increases battery use."
            ) {
                openSettings(
                    activity,
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${activity.packageName}")
                )
            }
        }
        item {
            ToolCard("Battery optimization exceptions", "Review Android's list of apps allowed to run without Doze.") {
                openSettings(activity, Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
        }
        item {
            ToolCard("System battery settings", "Review battery usage and system power-saving options.") {
                openSettings(activity, Settings.ACTION_BATTERY_SAVER_SETTINGS)
            }
        }
        item {
            Text(
                "Android does not let ordinary apps read complete per-app battery drain. Manage each app's restrictions in Android settings.",
                color = ToolMuted,
                fontSize = 10.sp
            )
        }
        items(apps, key = { "battery-${it.uid}" }) { app ->
            Row(
                Modifier.fillMaxWidth().background(ToolPanel, RoundedCornerShape(13.dp)).padding(11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(app.name, color = ToolInk, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                TextButton(onClick = {
                    val packageName = app.packageNames.firstOrNull() ?: return@TextButton
                    openSettings(
                        activity,
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                }) { Text("Manage", color = ToolCyan, fontSize = 10.sp) }
            }
        }
    }
}

@Composable
private fun CloudCleanupDashboard(activity: Activity) {
    Column(Modifier.fillMaxSize()) {
        Text(
            "Cloud & email cleanup",
            color = ToolInk,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )
        GmailCleanupDashboard(Modifier.weight(1f))
        ToolCard(
            "Google Drive storage",
            "Review large files, backups, and Drive trash in Google's storage manager."
        ) {
            openWebPage(activity, "https://drive.google.com/drive/quota")
        }
    }
}

@Composable
fun BroadbandDashboard(
    activity: Activity,
    preferences: android.content.SharedPreferences
) {
    var address by remember {
        mutableStateOf(preferences.getString(MainActivity.ROUTER_ADMIN_URL, "http://192.168.0.1").orEmpty())
    }
    var error by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 20.dp, end = 20.dp, bottom = 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ToolHeader(
                "HOME BROADBAND",
                "Open your router's administration page. Sparrow does not collect router credentials."
            )
        }
        item {
            OutlinedTextField(
                value = address,
                onValueChange = { address = it; error = null },
                label = { Text("Router address") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            TextButton(onClick = {
                val normalized = if (
                    address.trim().startsWith("http://", true) ||
                    address.trim().startsWith("https://", true)
                ) address.trim() else "http://${address.trim()}"
                val uri = Uri.parse(normalized)
                if (
                    uri.host.isNullOrBlank() ||
                    uri.scheme !in setOf("http", "https") ||
                    !uri.userInfo.isNullOrBlank() ||
                    !uri.query.isNullOrBlank() ||
                    !uri.fragment.isNullOrBlank()
                ) {
                    error = "Enter an HTTP or HTTPS router address without credentials or URL tokens."
                } else {
                    try {
                        preferences.edit().putString(MainActivity.ROUTER_ADMIN_URL, normalized).apply()
                        activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        error = null
                    } catch (_: ActivityNotFoundException) {
                        error = "No browser is available to open the router admin page."
                    }
                }
            }) { Text("Open router admin page", color = ToolCyan) }
        }
        error?.let { item { Text(it, color = Color(0xFFFF7B86), fontSize = 11.sp) } }
        item {
            Text(
                "Router-wide usage and device quotas require a router-specific integration and are not universally available.",
                color = ToolMuted,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
private fun ToolHeader(title: String, description: String) {
    Column(Modifier.fillMaxWidth().background(ToolPanel, RoundedCornerShape(19.dp)).padding(16.dp)) {
        Text(title, color = ToolCyan, fontSize = 10.sp, letterSpacing = 1.1.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(description, color = ToolMuted, fontSize = 11.sp)
    }
}

@Composable
private fun ToolCard(title: String, description: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(ToolPanel, RoundedCornerShape(14.dp)).padding(14.dp)) {
        Text(title, color = ToolInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        Text(description, color = ToolMuted, fontSize = 10.sp)
        TextButton(onClick = onClick) { Text("Open", color = ToolCyan) }
    }
}

private fun openSettings(activity: Activity, action: String, uri: Uri? = null) {
    val intent = if (uri == null) Intent(action) else Intent(action, uri)
    try {
        activity.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        android.widget.Toast.makeText(
            activity,
            "This Android settings page is unavailable.",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
}

private fun openWebPage(activity: Activity, url: String) {
    try {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        android.widget.Toast.makeText(
            activity,
            "No browser is available to open this page.",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
}

private suspend fun scanSelectedTree(activity: Activity, treeUri: Uri): List<StorageFile> =
    withContext(Dispatchers.IO) {
        val resolver = activity.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(rootId to 0)
        val files = mutableListOf<StorageFile>()
        var visited = 0
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        while (queue.isNotEmpty() && visited < MAX_SCANNED_FILES) {
            val (parentId, depth) = queue.removeFirst()
            if (depth > MAX_DIRECTORY_DEPTH) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modifiedColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (cursor.moveToNext() && visited < MAX_SCANNED_FILES) {
                    visited++
                    val documentId = cursor.getString(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Unnamed file"
                    val mime = cursor.getString(mimeColumn) ?: "application/octet-stream"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        queue.add(documentId to depth + 1)
                    } else {
                        files += StorageFile(
                            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
                            name = name,
                            mimeType = mime,
                            sizeBytes = if (sizeColumn < 0 || cursor.isNull(sizeColumn)) 0L
                            else cursor.getLong(sizeColumn).coerceAtLeast(0L),
                            modifiedMillis = if (modifiedColumn < 0 || cursor.isNull(modifiedColumn)) 0L
                            else cursor.getLong(modifiedColumn)
                        )
                    }
                }
            }
        }
        files
    }

private const val STORAGE_TREE_URI = "storage_tree_uri"
private const val STORAGE_FAVORITES = "storage_favorites"
private const val MAX_SCANNED_FILES = 5_000
private const val MAX_DIRECTORY_DEPTH = 20
