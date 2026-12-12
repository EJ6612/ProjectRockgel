// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.data.local.relation.EventWithLinks
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.ui.calendar.CategoryBadge
import dev.ej6612.projectrockgel.ui.calendar.eventReminderLabel
import dev.ej6612.projectrockgel.ui.calendar.formatEditorDate
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.viewmodel.CalendarViewModel
import dev.ej6612.projectrockgel.viewmodel.EventDetailState

/**
 * One event's page, opened by tapping an event in the day view (SRS R4.7)
 * or a linked event on a vendor or checklist page.
 *
 * Read-only, like the vendor page: shows the event's category, date and time,
 * reminder, location, and notes (SRS R3.2), plus every linked vendor and
 * checklist.
 * Tapping a linked item opens its page. Editing happens on the event editor,
 * reached with the Edit button.
 *
 * @param onBack returns to the previous screen.
 * @param onEdit opens the event editor for this event.
 * @param onOpenVendor opens a linked vendor's page.
 * @param onOpenChecklist opens a linked checklist's page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventDetailScreen(
    viewModel: CalendarViewModel,
    eventId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onOpenVendor: (vendorId: String) -> Unit,
    onOpenChecklist: (checklistId: String) -> Unit
) {
    // remember() keeps the same Flow across recompositions.
    val detailFlow = remember(eventId) { viewModel.observeEventDetail(eventId) }
    val state by detailFlow.collectAsStateWithLifecycle(initialValue = EventDetailState.Loading)
    val loaded = state as? EventDetailState.Loaded

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = loaded?.details?.event?.title.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // A viewer in a wedding team can only look (SRS R11.1d).
                    if (loaded != null && LocalCanEdit.current) {
                        IconButton(onClick = onEdit) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit event")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)

        when (val current = state) {
            EventDetailState.Loading -> {
                Box(contentModifier, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            EventDetailState.NotFound -> {
                Box(contentModifier.padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("This event no longer exists.", textAlign = TextAlign.Center)
                }
            }

            is EventDetailState.Loaded -> {
                EventDetailContent(
                    details = current.details,
                    category = current.category,
                    onOpenVendor = onOpenVendor,
                    onOpenChecklist = onOpenChecklist,
                    modifier = contentModifier
                )
            }
        }
    }
}

/** The scrollable body of the event page once the event has loaded. */
@Composable
private fun EventDetailContent(
    details: EventWithLinks,
    category: Category,
    onOpenVendor: (String) -> Unit,
    onOpenChecklist: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val event = details.event
    val timeFormatter = rememberCalendarTimeFormatter()
    val context = LocalContext.current

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header: category badge and name, then the title.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CategoryBadge(category)
            Text(
                text = category.name,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(text = event.title, style = MaterialTheme.typography.headlineSmall)

        // When: the date the event starts, then its times. formatEventTiming
        // adds "(+1 day)" etc. if the event ends on a later day.
        Text(
            text = formatEditorDate(event.start.toLocalDate()),
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            text = timeFormatter.formatEventTiming(event),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        EventDetailRow(
            label = "Reminder",
            value = eventReminderLabel(
                event.reminderMinutesBefore,
                event.customReminderAt,
                timeFormatter
            )
        )

        // Location, with a Navigate button when one is set (same as vendors).
        Row(verticalAlignment = Alignment.CenterVertically) {
            EventDetailRow(
                label = "Location",
                value = event.location,
                modifier = Modifier.weight(1f)
            )
            if (event.location.isNotBlank()) {
                FilledTonalIconButton(onClick = { context.navigateToVendor(event.location) }) {
                    Icon(Icons.Filled.Directions, contentDescription = "Navigate to location")
                }
            }
        }

        EventDetailRow(label = "Notes", value = event.notes)

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // Linked vendors (SRS R3.2f, R8.2). Tap one to open its page.
        LinkedSectionHeader("Linked vendors")
        if (details.vendors.isEmpty()) {
            LinkedEmptyText("No linked vendors.")
        } else {
            details.sortedVendors.forEach { vendor ->
                LinkedItemRow(
                    headline = "${vendor.emoji} ${vendor.name}",
                    onClick = { onOpenVendor(vendor.id) }
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // Linked checklists (SRS R3.2f, R8.2). Tap one to open its page.
        LinkedSectionHeader("Linked checklists")
        if (details.checklists.isEmpty()) {
            LinkedEmptyText("No linked checklists.")
        } else {
            details.sortedChecklists.forEach { checklist ->
                LinkedItemRow(
                    headline = checklist.title,
                    onClick = { onOpenChecklist(checklist.id) }
                )
            }
        }
    }
}

/** One labelled value on the event page, e.g. "Location / Town Hall". */
@Composable
private fun EventDetailRow(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value.ifBlank { "Not set" },
            style = MaterialTheme.typography.bodyLarge,
            color = if (value.isBlank()) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        )
    }
}
