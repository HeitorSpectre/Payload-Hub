package app.payloadhub.ui

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.payloadhub.R

@Composable
fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

fun ago(ctx: Context, time: Long): String = if (System.currentTimeMillis() - time < 60_000) ctx.getString(R.string.just_now) else DateUtils.getRelativeDateTimeString(ctx, time, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0).toString()

fun span(seconds: Long): String = when {
    seconds < 60 -> "$seconds s"
    seconds < 3600 -> "${seconds / 60} min"
    else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
}

@Composable
fun IconBtn(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: androidx.compose.ui.graphics.Color = LocalContentColor.current, onClick: () -> Unit) =
    IconButton(onClick, modifier, enabled) { Icon(icon, label, tint = if (enabled) tint else tint.copy(alpha = .35f)) }

/** What a screen says when it has nothing to show, and what to do about it. */
@Composable
fun Empty(icon: ImageVector, title: String, hint: String? = null, action: String? = null, onAction: () -> Unit = {}) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 40.dp, vertical = 48.dp),
    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (hint != null) Text(hint, Modifier.padding(top = 6.dp).widthIn(max = 340.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    if (action != null) Button(onAction, Modifier.padding(top = 20.dp)) { Text(action) }
}

@Composable
fun Confirm(title: String, text: String, action: String, warning: String? = null, dismiss: String = stringResource(R.string.cancel), onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text)
            if (warning != null) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) { Text(warning, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer) }
        }
    },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(action) } },
    dismissButton = { TextButton(onDismiss) { Text(dismiss) } },
)
