package com.sparrow

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private const val GMAIL_SCOPE = "https://mail.google.com/"
private const val GMAIL_API = "https://gmail.googleapis.com/gmail/v1/users/me"
private val MailPanel = androidx.compose.ui.graphics.Color(0xFF101B29)
private val MailMuted = androidx.compose.ui.graphics.Color(0xFF8DA3B5)
private val MailAccent = androidx.compose.ui.graphics.Color(0xFF35C8FF)

private data class GmailMessage(
    val id: String,
    val from: String,
    val subject: String,
    val snippet: String,
    val internalDate: Long,
    val sizeBytes: Long,
    val starred: Boolean
)

private enum class MailSort(val label: String) {
    Newest("Newest"),
    Oldest("Oldest"),
    Largest("Largest"),
    Sender("Sender"),
    Subject("Subject"),
    Starred("Starred")
}

@Composable
fun GmailCleanupDashboard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val preferences = remember {
        context.getSharedPreferences(MainActivity.PREFERENCES, Activity.MODE_PRIVATE)
    }
    var accountEmail by remember {
        mutableStateOf(preferences.getString(GMAIL_ACCOUNT, null))
    }
    var accessToken by remember { mutableStateOf<String?>(null) }
    var messages by remember { mutableStateOf(emptyList<GmailMessage>()) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var sort by remember { mutableStateOf(MailSort.Newest) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var refreshRequest by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf(false) }

    val accountPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val selected = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        } else {
            null
        }
        if (selected.isNullOrBlank()) {
            error = "No Google account was selected."
        } else {
            accountEmail = selected
            accessToken = null
            preferences.edit().putString(GMAIL_ACCOUNT, selected).apply()
            messages = emptyList()
            selectedIds = emptySet()
            error = null
            refreshRequest++
        }
    }

    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            refreshRequest++
        } else {
            loading = false
            error = "Gmail access was not approved. Sparrow has not read or changed your mail."
        }
    }

    LaunchedEffect(refreshRequest, accountEmail) {
        val account = accountEmail ?: return@LaunchedEffect
        if (refreshRequest == 0) return@LaunchedEffect
        loading = true
        error = null
        status = "Loading message list and metadata. Large mailboxes can take several minutes."
        try {
            val token = withContext(Dispatchers.IO) {
                GoogleAuthUtil.getToken(
                    context,
                    Account(account, "com.google"),
                    "oauth2:$GMAIL_SCOPE"
                )
            }
            accessToken = token
            val fetched = fetchAllGmailMessages(token) { completed, total ->
                status = "Fetched details for $completed of $total messages…"
            }
            messages = fetched
            selectedIds = emptySet()
            status = "Loaded ${fetched.size} messages. Message bodies are not downloaded."
        } catch (recoverable: UserRecoverableAuthException) {
            loading = false
            status = null
            consentLauncher.launch(recoverable.intent)
        } catch (failure: Exception) {
            error = "Could not load Gmail: ${failure.message ?: "Google authorization or Gmail API error"}"
            status = null
        } finally {
            loading = false
        }
    }

    val visibleMessages = remember(messages, sort) {
        when (sort) {
            MailSort.Newest -> messages.sortedByDescending { it.internalDate }
            MailSort.Oldest -> messages.sortedBy { it.internalDate }
            MailSort.Largest -> messages.sortedByDescending { it.sizeBytes }
            MailSort.Sender -> messages.sortedBy { it.from.lowercase(Locale.ROOT) }
            MailSort.Subject -> messages.sortedBy { it.subject.lowercase(Locale.ROOT) }
            MailSort.Starred -> messages.sortedWith(
                compareByDescending<GmailMessage> { it.starred }.thenByDescending { it.internalDate }
            )
        }
    }

    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("GMAIL CLEANUP", color = MailAccent, fontSize = 10.sp, letterSpacing = 1.2.sp)
            Text(
                "Choose an account, review messages, then permanently delete only the messages you select.",
                color = MailMuted,
                fontSize = 11.sp
            )
            Text(
                "Sparrow fetches message metadata (sender, subject, date, size, and snippet), not full message bodies. Deletion is permanent and cannot be undone in Gmail.",
                color = MailMuted,
                fontSize = 10.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val picker = AccountManager.newChooseAccountIntent(
                            null,
                            null,
                            arrayOf("com.google"),
                            true,
                            "Select the Google account Sparrow may access",
                            null,
                            null,
                            null
                        )
                        accountPicker.launch(picker)
                    },
                    enabled = !loading
                ) {
                    Text(if (accountEmail == null) "Select Gmail account" else "Change account")
                }
                if (accountEmail != null) {
                    OutlinedButton(
                        onClick = { refreshRequest++ },
                        enabled = !loading
                    ) { Text("Fetch all mail") }
                }
            }
            accountEmail?.let { Text("Account: $it", color = MailMuted, fontSize = 11.sp) }
            if (loading) {
                Text(status.orEmpty(), color = MailAccent, fontSize = 11.sp)
            } else if (status != null) {
                Text(status.orEmpty(), color = MailMuted, fontSize = 11.sp)
            }
            error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFFF7B86), fontSize = 11.sp) }
            if (messages.isNotEmpty()) {
                Text("${visibleMessages.size} messages · ${selectedIds.size} selected", color = MailMuted, fontSize = 11.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    MailSort.entries.forEach { option ->
                        TextButton(onClick = { sort = option }) {
                            Text(
                                option.label,
                                color = if (sort == option) MailAccent else MailMuted,
                                fontSize = 9.sp
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = {
                        selectedIds = if (selectedIds.size == messages.size) emptySet()
                        else messages.map { it.id }.toSet()
                    }) {
                        Text(
                            if (selectedIds.size == messages.size) "Clear selection" else "Select all",
                            color = MailAccent
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { pendingDelete = true },
                        enabled = selectedIds.isNotEmpty() && !loading
                    ) { Text("Permanently delete", color = androidx.compose.ui.graphics.Color(0xFFFF7B86)) }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(visibleMessages, key = { it.id }) { message ->
                Surface(
                    color = MailPanel,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = message.id in selectedIds,
                            enabled = !loading,
                            onCheckedChange = { checked ->
                                selectedIds = if (checked) selectedIds + message.id
                                else selectedIds - message.id
                            }
                        )
                        Column(Modifier.weight(1f).padding(vertical = 5.dp)) {
                            Text(
                                message.subject.ifBlank { "(No subject)" },
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(message.from, color = MailMuted, fontSize = 10.sp)
                            Text(
                                "${formatMailDate(message.internalDate)} · ${formatMailBytes(message.sizeBytes)}${if (message.starred) " · Starred" else ""}",
                                color = MailMuted,
                                fontSize = 9.sp
                            )
                            if (message.snippet.isNotBlank()) {
                                Text(message.snippet, color = MailMuted, fontSize = 10.sp, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }

    if (pendingDelete) {
        AlertDialog(
            onDismissRequest = { pendingDelete = false },
            title = { Text("Permanently delete messages?") },
            text = {
                Text(
                    "This permanently deletes ${selectedIds.size} selected message(s) from $accountEmail. " +
                        "They will not be moved to Trash and may not be recoverable. This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = false
                    val ids = selectedIds.toList()
                    loading = true
                    status = "Permanently deleting ${ids.size} messages…"
                    error = null
                    coroutineScope.launch {
                        try {
                            val token = accessToken
                                ?: throw IOException("Reconnect the Gmail account before deleting messages.")
                            permanentlyDeleteGmailMessages(token, ids) { completed, total ->
                                status = "Permanently deleted $completed of $total messages…"
                            }
                            messages = messages.filterNot { it.id in ids }
                            selectedIds = selectedIds - ids.toSet()
                            loading = false
                            status = "Permanently deleted ${ids.size} messages."
                        } catch (failure: Exception) {
                            loading = false
                            error = "Gmail deletion stopped: ${failure.message ?: "API request failed"}"
                            status = "Some selected messages may already have been deleted. Refresh to verify."
                        }
                    }
                }) { Text("Permanently delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = false }) { Text("Cancel") }
            }
        )
    }
}

private suspend fun fetchAllGmailMessages(
    token: String,
    onProgress: (completed: Int, total: Int) -> Unit
): List<GmailMessage> {
    val ids = withContext(Dispatchers.IO) {
        val allIds = mutableListOf<String>()
        var pageToken: String? = null
        do {
            val params = mutableListOf("maxResults=500", "q=${urlEncode("in:anywhere")}")
            pageToken?.let { params += "pageToken=${urlEncode(it)}" }
            val page = gmailRequest("$GMAIL_API/messages?${params.joinToString("&")}", token)
            val items = page.optJSONArray("messages")
            if (items != null) {
                for (index in 0 until items.length()) {
                    items.optJSONObject(index)?.optString("id")?.takeIf(String::isNotBlank)?.let(allIds::add)
                }
            }
            pageToken = page.optString("nextPageToken").takeIf(String::isNotBlank)
        } while (pageToken != null)
        allIds
    }

    val result = mutableListOf<GmailMessage>()
    for (batch in ids.chunked(8)) {
        val fetched = coroutineScope {
            batch.map { id ->
                async(Dispatchers.IO) { fetchGmailMessage(token, id) }
            }.awaitAll()
        }
        result += fetched
        onProgress(result.size, ids.size)
    }
    return result
}

private fun fetchGmailMessage(token: String, id: String): GmailMessage {
    val item = gmailRequest(
        "$GMAIL_API/messages/${urlEncode(id)}?format=metadata" +
            "&metadataHeaders=From&metadataHeaders=Subject",
        token
    )
    val headers = item.optJSONObject("payload")?.optJSONArray("headers")
    var sender = ""
    var subject = ""
    if (headers != null) {
        for (headerIndex in 0 until headers.length()) {
            val header = headers.optJSONObject(headerIndex) ?: continue
            when (header.optString("name").lowercase(Locale.ROOT)) {
                "from" -> sender = header.optString("value")
                "subject" -> subject = header.optString("value")
            }
        }
    }
    val labels = item.optJSONArray("labelIds")
    val starred = labels != null && (0 until labels.length()).any { labels.optString(it) == "STARRED" }
    return GmailMessage(
        id = id,
        from = sender,
        subject = subject,
        snippet = item.optString("snippet"),
        internalDate = item.optString("internalDate").toLongOrNull() ?: 0L,
        sizeBytes = item.optLong("sizeEstimate", 0L),
        starred = starred
    )
}

private suspend fun permanentlyDeleteGmailMessages(
    token: String,
    ids: List<String>,
    onProgress: (completed: Int, total: Int) -> Unit
) {
    var completed = 0
    for (batch in ids.chunked(8)) {
        coroutineScope {
            batch.map { id ->
                async(Dispatchers.IO) {
                    gmailRequest(
                        "$GMAIL_API/messages/${urlEncode(id)}",
                        token,
                        method = "DELETE"
                    )
                }
            }.awaitAll()
        }
        completed += batch.size
        onProgress(completed, ids.size)
    }
}

private fun gmailRequest(
    endpoint: String,
    token: String,
    method: String = "GET"
): JSONObject {
    val connection = URL(endpoint).openConnection() as HttpURLConnection
    connection.requestMethod = method
    connection.connectTimeout = 20_000
    connection.readTimeout = 30_000
    connection.setRequestProperty("Authorization", "Bearer $token")
    connection.setRequestProperty("Accept", "application/json")
    try {
        val statusCode = connection.responseCode
        if (statusCode !in 200..299) {
            val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw IOException("Gmail API returned HTTP $statusCode${if (detail.isBlank()) "." else ": $detail"}")
        }
        if (method == "DELETE") return JSONObject()
        return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    } finally {
        connection.disconnect()
    }
}

private fun urlEncode(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name())

private fun formatMailDate(millis: Long): String =
    if (millis > 0) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))
    else "Date unknown"

private fun formatMailBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
}

private const val GMAIL_ACCOUNT = "gmail_account"
