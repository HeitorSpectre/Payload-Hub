package app.payloadhub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph
import app.payloadhub.R
import app.payloadhub.core.PkgKind

/** The last look at the packages before they go to the console. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InstallDialog() {
    val m = Graph.packages
    val sheet by m.sheet.collectAsStateWithLifecycle()
    val s = sheet ?: return
    val here = s.packages.any { !it.onConsole }
    var delete by remember(here) { mutableStateOf(here && Graph.prefs.now.pkgDelete) }
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    val ready = !s.reading && s.packages.isNotEmpty() && s.installer != null && !s.outOfReach
    AlertDialog(
        onDismissRequest = m::dismiss,
        title = { Text(stringResource(R.string.install_pkg)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (s.reading) { Text(stringResource(R.string.pkg_checking)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                s.packages.forEach { p ->
                    Column {
                        Text(p.info?.title ?: p.name, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        val kind = when (p.info?.kind) { PkgKind.GAME -> R.string.pkg_game; PkgKind.PATCH -> R.string.pkg_patch; PkgKind.EXTRA -> R.string.pkg_extra; null -> null }
                        Text(listOfNotNull(p.info?.console, kind?.let { stringResource(it) }, p.info?.version, size(p.size)).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = soft)
                    }
                }
                if (s.rejected > 0) Warning(stringResource(R.string.pkg_rejected, s.rejected))
                if (!s.reading && s.installer == null && s.packages.isNotEmpty()) Warning(stringResource(R.string.err_no_installer))
                s.installer?.takeIf { !s.reading && s.packages.isNotEmpty() }?.let { by ->
                    if (s.installers.size == 1) Text(stringResource(R.string.pkg_by, by.label), color = soft)
                    else Column {
                        Text(stringResource(R.string.pkg_choose))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { s.installers.forEach { FilterChip(it == by, { m.choose(it) }, { Text(it.label) }, leadingIcon = if (it == by) { { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) } } else null) } }
                    }
                    if (s.outOfReach) Warning(stringResource(R.string.pkg_out_of_reach, by.label, by.folder))
                    else if (!by.progress) Text(stringResource(if (by.staged) R.string.pkg_no_percent else R.string.pkg_simple), color = soft)
                }
                if (ready && s.installer?.frees == true) Row(Modifier.fillMaxWidth().toggleable(delete, role = Role.Switch) { delete = it }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(stringResource(R.string.pkg_delete))
                        Text(stringResource(R.string.pkg_delete_hint), style = MaterialTheme.typography.bodySmall, color = soft)
                    }
                    Switch(delete, null)
                }
            }
        },
        confirmButton = {
            if (!s.reading && s.installer == null && s.packages.isNotEmpty()) TextButton(m::check) { Text(stringResource(R.string.retry)) }
            else TextButton({ m.confirm(delete) }, enabled = ready) { Text(stringResource(if (here) R.string.send_install else R.string.install)) }
        },
        dismissButton = { TextButton(m::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun Warning(text: String) = Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) { Text(text, Modifier.fillMaxWidth().padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer) }
