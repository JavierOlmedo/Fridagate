package com.hackpuntes.fridagate.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hackpuntes.fridagate.ui.theme.TerminalColors

/**
 * Terminal-style log, shared by every tab: accent text on a dark background, also in the light theme.
 *
 * @param onRefresh If set, adds a Refresh button to the header
 */
@Composable
fun LogPanel(
    logs: List<String>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 200.dp,
    refreshEnabled: Boolean = true,
    onRefresh: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()

    // Follows the newest line. The key is the last line and not the size, which
    // stops changing once the log is full.
    LaunchedEffect(logs.lastOrNull(), logs.size) {
        if (logs.isNotEmpty()) listState.animateScrollToItem(logs.size - 1)
    }

    PanelCard(modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Log", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Row {
                    if (onRefresh != null) {
                        TextButton(onClick = onRefresh, enabled = refreshEnabled) { Text("Refresh") }
                    }
                    TextButton(
                        onClick = { copyToClipboard(context, "Fridagate log", logs.joinToString("\n"), "Log copied") },
                        enabled = logs.isNotEmpty()
                    ) { Text("Copy") }
                    TextButton(onClick = onClear) { Text("Clear") }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height)
                    .background(TerminalColors.background, MaterialTheme.shapes.small)
                    .padding(8.dp)
            ) {
                if (logs.isEmpty()) {
                    Text("No logs yet...", color = TerminalColors.hint, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                } else {
                    LazyColumn(state = listState) {
                        items(logs) { line ->
                            Text(
                                text = line,
                                color = TerminalColors.log,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dims the screen while an operation runs. It lets touches through on purpose, so the
 * log can still be scrolled: every control is disabled on its own while the screen is busy.
 *
 * @param status Optional text under the spinner, such as the download progress
 */
@Composable
fun LoadingOverlay(isLoading: Boolean, status: String? = null) {
    if (!isLoading) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            if (status != null) {
                Card { Text(status, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            }
        }
    }
}

/** Puts [text] on the clipboard. Android 13+ confirms it on its own, older versions get a toast. */
fun copyToClipboard(context: Context, label: String, text: String, confirmation: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, confirmation, Toast.LENGTH_SHORT).show()
    }
}
