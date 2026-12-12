// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Card
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.data.local.relation.ChecklistWithDetails
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.ui.calendar.CalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.calendar.formatShortDate
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.viewmodel.ChecklistsViewModel

/**
 * The Checklists tab: every checklist as a card (SRS R7.1, test T-R7).
 * Tapping a card opens that checklist's page.
 *
 * @param onAddChecklist opens the dedicated "add checklist" screen.
 * @param onOpenChecklist opens the page for the checklist with the given ID.
 */
@Composable
fun ChecklistsScreen(
    viewModel: ChecklistsViewModel,
    onAddChecklist: () -> Unit,
    onOpenChecklist: (checklistId: String) -> Unit
) {
    val checklists by viewModel.checklists.collectAsStateWithLifecycle()

    Scaffold(
        floatingActionButton = {
            // A viewer in a wedding team can only look (SRS R11.1d).
            if (LocalCanEdit.current) {
                FloatingActionButton(onClick = onAddChecklist) {
                    Icon(Icons.Filled.Add, contentDescription = "Add checklist")
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 10.dp)
        ) {
            Text(
                text = "Checklists",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(vertical = 10.dp)
            )

            if (checklists.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No checklists yet.\nTap + to create your first one.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    // Room for the last card to scroll above the floating button.
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    items(checklists, key = { it.checklist.id }) { details ->
                        ChecklistCard(
                            details = details,
                            onOpen = { onOpenChecklist(details.checklist.id) }
                        )
                    }
                }
            }
        }
    }
}

/** One checklist: title, date, and how many items are done. */
@Composable
private fun ChecklistCard(
    details: ChecklistWithDetails,
    onOpen: () -> Unit
) {
    val total = details.items.size
    val done = details.completedCount
    val timeFormatter = rememberCalendarTimeFormatter()

    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = details.checklist.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                details.date?.let { checklistDate ->
                    Text(
                        text = formatChecklistDate(checklistDate, timeFormatter),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (total == 0) {
                    Text(
                        text = "No items yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "$done of $total done",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    LinearProgressIndicator(
                        progress = { done.toFloat() / total },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Decorative: the whole card opens the checklist.
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

/**
 * A checklist's date, with its time when set, e.g. "Sat, Apr 17, 3:00 PM"
 * or "Sat, Apr 17". Shared with the checklist page.
 */
internal fun formatChecklistDate(
    checklistDate: ChecklistDate,
    timeFormatter: CalendarTimeFormatter
): String {
    val day = formatShortDate(checklistDate.date)
    return checklistDate.time?.let { "$day, ${timeFormatter.formatTime(it)}" } ?: day
}
