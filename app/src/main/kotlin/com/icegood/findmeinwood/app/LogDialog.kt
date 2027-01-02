package com.icegood.findmeinwood.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The logs on screen, live, newest on top. Debug builds only. The lines themselves stay English: they are searched and compared. */
@Composable
internal fun LogDialog(onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf(LogBook.Kind.NODE) }
    var filter by remember { mutableStateOf("") }
    val peers by SessionBus.peers.collectAsState()
    val names = peers.values.associate { p -> p.memberId.bytes.take(4).joinToString("") { "%02x".format(it) } to p.nickname }
    var member by remember { mutableStateOf<String?>(null) }
    var general by remember { mutableStateOf(false) }
    val about = member?.let { LogBook.About(it, names.keys - it, general) }
    var lines by remember { mutableStateOf(emptyList<LogBook.Line>()) }
    val list = rememberLazyListState()
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    LaunchedEffect(kind, filter, about) {
        list.scrollToItem(0)
        while (true) {
            // Follows new lines at the top; scrolled down, the lines being read stay in place.
            val following = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
            lines = LogBook.newest(kind, filter, about)
            if (following) list.requestScrollToItem(0)
            delay(1_000)
        }
    }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.logs), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                }
                val kinds = LogBook.Kind.entries
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    kinds.forEachIndexed { i, k ->
                        SegmentedButton(
                            selected = k == kind,
                            onClick = { kind = k },
                            shape = SegmentedButtonDefaults.itemShape(i, kinds.size),
                            icon = {}, // the check mark cuts longer names off on narrow screens
                        ) {
                            Text(
                                when (k) {
                                    LogBook.Kind.NODE -> stringResource(R.string.lora_node)
                                    LogBook.Kind.LINKS -> stringResource(R.string.log_links)
                                    LogBook.Kind.APP -> stringResource(R.string.log_app)
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(member == null, { member = null }, { Text(stringResource(R.string.log_everyone)) })
                    // The chosen one stays listed even if the session stops meanwhile.
                    (names.keys + setOfNotNull(member)).sortedBy { names[it] ?: it }.forEach { id ->
                        FilterChip(member == id, { member = id }, { Text(listOfNotNull(names[id], id.take(4)).joinToString(" · ")) })
                    }
                }
                if (member != null && kind != LogBook.Kind.NODE) {
                    FilterChip(general, { general = !general }, { Text(stringResource(R.string.log_general)) })
                }
                OutlinedTextField(
                    filter, { filter = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.log_filter)) }, singleLine = true,
                )
                if (lines.isEmpty()) Text(stringResource(R.string.log_empty), style = MaterialTheme.typography.bodyMedium)
                SelectionContainer(Modifier.weight(1f)) {
                    LazyColumn(Modifier.fillMaxSize(), list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(lines, key = { it.id }) {
                            Text(
                                clock.format(Date(it.atMs)) + " " + it.text,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}
