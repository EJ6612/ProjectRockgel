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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Card
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.viewmodel.VendorsViewModel

/**
 * The Vendors tab: a scrollable list of vendor cards (SRS R6.1).
 *
 * @param onAddVendor opens the dedicated "add vendor" screen.
 * @param onOpenVendor opens the full page for the vendor with the given ID.
 */
@Composable
fun VendorsScreen(
    viewModel: VendorsViewModel,
    onAddVendor: () -> Unit,
    onOpenVendor: (vendorId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    // Room → ViewModel → Compose. The list redraws whenever vendors change.
    val vendors by viewModel.vendors.collectAsStateWithLifecycle()

    Scaffold(
        modifier = modifier,
        floatingActionButton = {
            // SRS R6.1: button to add a new vendor.
            // A viewer in a wedding team can only look (SRS R11.1d).
            if (LocalCanEdit.current) {
                FloatingActionButton(onClick = onAddVendor) {
                    Icon(Icons.Filled.Add, contentDescription = "Add vendor")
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
                text = "Vendors",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(vertical = 10.dp)
            )

            if (vendors.isEmpty()) {
                EmptyVendorsMessage(modifier = Modifier.weight(1f))
            } else {
                // SRS R6.1: scrollable list of vendor cards.
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    // Extra bottom space so the last card can scroll above the
                    // floating "+" button.
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    // Keying by ID keeps each card's state stable when the list changes.
                    items(vendors, key = { it.id }) { vendor ->
                        VendorCard(
                            vendor = vendor,
                            onOpen = { onOpenVendor(vendor.id) }
                        )
                    }
                }
            }
        }
    }
}

/**
 * A single vendor card (SRS R6.2, test T-R6). Tapping it opens the full
 * vendor page (SRS R6.2f).
 *
 * Shows the vendor's type emoji and name, its contact buttons, and a button
 * to open the full vendor page. Tapping anywhere else on the card also opens
 * the full page.
 */
@Composable
private fun VendorCard(
    vendor: Vendor,
    onOpen: () -> Unit
) {
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // SRS R6.2b: vendor type emoji.
            VendorEmojiBadge(emoji = vendor.emoji)

            // SRS R6.2a: vendor name.
            // Name takes the remaining width and is cut off with "…" if too long.
            Text(
                text = vendor.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
            )

            // Call, text, and navigate buttons, only those that apply
            // (SRS R6.2c to R6.2e).
            VendorQuickActions(vendor = vendor)

            // SRS R6.2f: open the full vendor page.
            IconButton(onClick = onOpen) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Open ${vendor.name}"
                )
            }
        }
    }
}

/**
 * The vendor type emoji in a tinted circle. Hidden from screen readers
 * because it is decorative; the vendor's name is read instead.
 */
@Composable
fun VendorEmojiBadge(
    emoji: String,
    modifier: Modifier = Modifier,
    badgeSize: Int = 44
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier
            .size(badgeSize.dp)
            .clearAndSetSemantics { }
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = emoji,
                // Scale the emoji with the badge size.
                style = if (badgeSize > 60) {
                    MaterialTheme.typography.headlineLarge
                } else {
                    MaterialTheme.typography.titleLarge
                }
            )
        }
    }
}

/** Shown in place of the list before any vendors have been added. */
@Composable
private fun EmptyVendorsMessage(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "No vendors yet.\nTap + to add your first one.",
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
