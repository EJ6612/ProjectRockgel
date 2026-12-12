// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.data.local.relation.VendorWithLinks
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.viewmodel.VendorDetailState
import dev.ej6612.projectrockgel.viewmodel.VendorsViewModel

/**
 * The full vendor page (SRS R6.2f, test T-R6).
 *
 * Read-only view of every vendor property plus its linked events and
 * checklists, each of which can be tapped to open it.
 * Editing happens on the dedicated edit screen, reached with the Edit button.
 *
 * @param onBack returns to the previous screen.
 * @param onEdit opens the edit screen for this vendor.
 * @param onOpenEvent opens a linked event's page.
 * @param onOpenChecklist opens a linked checklist's page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VendorDetailScreen(
    viewModel: VendorsViewModel,
    vendorId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onOpenEvent: (eventId: String) -> Unit,
    onOpenChecklist: (checklistId: String) -> Unit
) {
    // remember() keeps the same Flow across recompositions so Room is only
    // queried again if the vendor ID changes.
    val detailFlow = remember(vendorId) { viewModel.observeVendorDetail(vendorId) }
    val state by detailFlow.collectAsStateWithLifecycle(
        initialValue = VendorDetailState.Loading
    )

    // The title and Edit button need the vendor, so they wait for it to load.
    val loaded = state as? VendorDetailState.Loaded

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = loaded?.details?.vendor?.name.orEmpty(),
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
                            Icon(Icons.Filled.Edit, contentDescription = "Edit vendor")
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
            VendorDetailState.Loading -> {
                Box(contentModifier, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            VendorDetailState.NotFound -> {
                Box(contentModifier.padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = "This vendor no longer exists.",
                        textAlign = TextAlign.Center
                    )
                }
            }

            is VendorDetailState.Loaded -> {
                VendorDetailContent(
                    details = current.details,
                    onOpenEvent = onOpenEvent,
                    onOpenChecklist = onOpenChecklist,
                    modifier = contentModifier
                )
            }
        }
    }
}

/** The scrollable body of the vendor page once the vendor has loaded. */
@Composable
private fun VendorDetailContent(
    details: VendorWithLinks,
    onOpenEvent: (String) -> Unit,
    onOpenChecklist: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val vendor = details.vendor
    val timeFormatter = rememberCalendarTimeFormatter()

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header: large emoji, name, and contact buttons, centered.
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            VendorEmojiBadge(emoji = vendor.emoji, badgeSize = 80)

            Text(
                text = vendor.name,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )

            VendorQuickActions(vendor = vendor, showEmail = true)
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // Contact details. Empty fields show "Not set" so the user can see
        // what is missing and add it from the Edit screen.
        DetailRow(label = "Phone", value = vendor.phone)
        if (vendor.phone.isNotBlank()) {
            DetailRow(
                label = "Accepts text messages",
                value = if (vendor.textable) "Yes" else "No"
            )
        }
        DetailRow(label = "Email", value = vendor.email)
        DetailRow(label = "Address", value = vendor.address)
        DetailRow(label = "Notes", value = vendor.notes)

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // Linked events (SRS R6.3f, R8.2). Tap one to open its page.
        LinkedSectionHeader("Linked events")
        if (details.events.isEmpty()) {
            LinkedEmptyText("No linked events.")
        } else {
            details.sortedEvents.forEach { event ->
                LinkedItemRow(
                    headline = event.title,
                    supporting = linkedEventSupportingText(event, timeFormatter),
                    onClick = { onOpenEvent(event.id) }
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // Linked checklists (SRS R6.3f, R8.2). Tap one to open its page.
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

/** One labelled value on the vendor page, e.g. "Phone / 555-0100". */
@Composable
private fun DetailRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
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
