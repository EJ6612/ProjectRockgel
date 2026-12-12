// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.ui.calendar.CalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.calendar.formatShortDate

/*
 * Shared pieces for showing linked items (events, vendors, checklists) on the
 * vendor, event, and checklist pages, so they look and behave the same.
 * Every linked item can be tapped to open its own page.
 */

/** A "Linked ..." heading. */
@Composable
internal fun LinkedSectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier
    )
}

/** Shown under a "Linked ..." heading when nothing is linked. */
@Composable
internal fun LinkedEmptyText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 4.dp)
    )
}

/**
 * One linked item. The whole row opens the item's page; the arrow on the
 * right shows that it can be tapped.
 *
 * @param supporting optional second line, e.g. an event's date and time.
 */
@Composable
internal fun LinkedItemRow(
    headline: String,
    onClick: () -> Unit,
    supporting: String? = null
) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = if (supporting != null) {
            { Text(supporting) }
        } else {
            null
        },
        trailingContent = {
            // Decorative: screen readers announce the row as a button that opens it.
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        },
        modifier = Modifier.clickable(onClickLabel = "Open", onClick = onClick)
    )
}

/** Second line for a linked event, e.g. "Sat, Apr 17 · 15:00 – 16:00". */
internal fun linkedEventSupportingText(event: Event, timeFormatter: CalendarTimeFormatter): String =
    "${formatShortDate(event.start.toLocalDate())} · ${timeFormatter.formatEventTiming(event)}"
