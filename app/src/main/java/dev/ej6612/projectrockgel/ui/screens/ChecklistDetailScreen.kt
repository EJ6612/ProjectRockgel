// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.data.local.relation.ChecklistWithDetails
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.viewmodel.ChecklistDetailState
import dev.ej6612.projectrockgel.viewmodel.ChecklistsViewModel

/**
 * One checklist's page: its items, date, and links.
 *
 * Items are managed right here, and each change is saved immediately
 * (SRS R7.4): tick or untick, add at the bottom, and use an item's ⋮ menu to
 * rename, move up or down, or delete it. The title, date, and links are
 * changed on the edit screen.
 *
 * Linked events and vendors are listed at the bottom; tap one to open its page.
 *
 * @param onBack returns to the previous screen.
 * @param onEdit opens the edit screen for this checklist.
 * @param onOpenEvent opens a linked event's page.
 * @param onOpenVendor opens a linked vendor's page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChecklistDetailScreen(
    viewModel: ChecklistsViewModel,
    checklistId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onOpenEvent: (eventId: String) -> Unit,
    onOpenVendor: (vendorId: String) -> Unit
) {
    val detailFlow = remember(checklistId) { viewModel.observeChecklistDetail(checklistId) }
    val state by detailFlow.collectAsStateWithLifecycle(initialValue = ChecklistDetailState.Loading)
    val loaded = state as? ChecklistDetailState.Loaded

    // The item being renamed (null = rename dialog closed).
    var renamingItem by remember { mutableStateOf<ChecklistItem?>(null) }
    // A viewer in a wedding team can only look (SRS R11.1d).
    val canEdit = LocalCanEdit.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = loaded?.details?.checklist?.title.orEmpty(),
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
                    if (loaded != null && canEdit) {
                        IconButton(onClick = onEdit) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit checklist")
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
            ChecklistDetailState.Loading -> {
                Box(contentModifier, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            ChecklistDetailState.NotFound -> {
                Box(contentModifier.padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("This checklist no longer exists.", textAlign = TextAlign.Center)
                }
            }

            is ChecklistDetailState.Loaded -> {
                ChecklistDetailContent(
                    details = current.details,
                    viewModel = viewModel,
                    onRenameItem = { renamingItem = it },
                    onOpenEvent = onOpenEvent,
                    onOpenVendor = onOpenVendor,
                    modifier = contentModifier
                )
            }
        }
    }

    renamingItem?.let { item ->
        RenameItemDialog(
            item = item,
            onRename = { newTitle -> viewModel.renameItem(item, newTitle) },
            onDismiss = { renamingItem = null }
        )
    }
}

/** The scrolling body of the checklist page once it has loaded. */
@Composable
private fun ChecklistDetailContent(
    details: ChecklistWithDetails,
    viewModel: ChecklistsViewModel,
    onRenameItem: (ChecklistItem) -> Unit,
    onOpenEvent: (String) -> Unit,
    onOpenVendor: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val items = details.sortedItems
    val timeFormatter = rememberCalendarTimeFormatter()
    val canEdit = LocalCanEdit.current

    LazyColumn(
        // imePadding keeps the "New item" field above the keyboard.
        modifier = modifier.imePadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Header: the date and progress.
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                details.date?.let { checklistDate ->
                    Text(
                        text = formatChecklistDate(checklistDate, timeFormatter),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (items.isNotEmpty()) {
                    Text("${details.completedCount} of ${items.size} done")
                    LinearProgressIndicator(
                        progress = { details.completedCount.toFloat() / items.size },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (items.isEmpty()) {
            item(key = "no-items") {
                Text(
                    text = if (canEdit) "No items yet. Add one below." else "No items yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }

        // The items, in the user's order.
        itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
            ChecklistItemRow(
                item = item,
                canMoveUp = index > 0,
                canMoveDown = index < items.lastIndex,
                // SRS R7.4d: mark complete or incomplete.
                onToggle = { viewModel.toggleItem(item) },
                onRename = { onRenameItem(item) },
                onMoveUp = { viewModel.moveItem(items, index, index - 1) },
                onMoveDown = { viewModel.moveItem(items, index, index + 1) },
                onDelete = { viewModel.deleteItem(item) }
            )
        }

        // SRS R7.4a: add an item at the bottom.
        if (canEdit) {
            item(key = "add-item") {
                AddItemField(onAdd = { title -> viewModel.addItem(details.checklist.id, title) })
            }
        }

        // Linked events and vendors (SRS R7.2e, R8.2). Tap one to open
        // its page; links are changed on the edit screen.
        linkedSection(
            title = "Linked events",
            emptyText = "No linked events.",
            entries = details.sortedEvents.map { event ->
                LinkedEntry(
                    id = event.id,
                    headline = event.title,
                    supporting = linkedEventSupportingText(event, timeFormatter),
                    onClick = { onOpenEvent(event.id) }
                )
            }
        )
        linkedSection(
            title = "Linked vendors",
            emptyText = "No linked vendors.",
            entries = details.sortedVendors.map { vendor ->
                LinkedEntry(
                    id = vendor.id,
                    headline = "${vendor.emoji} ${vendor.name}",
                    onClick = { onOpenVendor(vendor.id) }
                )
            }
        )
    }
}

/** One tappable row in a "Linked ..." section. */
private class LinkedEntry(
    val id: String,
    val headline: String,
    val supporting: String? = null,
    val onClick: () -> Unit
)

/**
 * Adds a "Linked ..." heading and one tappable row per entry to the list.
 * Uses the same row style as the vendor and event pages (LinkedItems.kt).
 */
private fun LazyListScope.linkedSection(
    title: String,
    emptyText: String,
    entries: List<LinkedEntry>
) {
    item(key = "$title-header") {
        Column {
            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
            LinkedSectionHeader(title)
        }
    }

    if (entries.isEmpty()) {
        item(key = "$title-empty") {
            LinkedEmptyText(emptyText)
        }
    } else {
        // Keyed by the linked item's ID so rows keep their identity as links change.
        entries.forEach { entry ->
            item(key = "$title-${entry.id}") {
                LinkedItemRow(
                    headline = entry.headline,
                    supporting = entry.supporting,
                    onClick = entry.onClick
                )
            }
        }
    }
}

/**
 * One item: a checkbox and its text, plus a ⋮ menu. Completed items are
 * crossed out. Tapping the checkbox or the text toggles the item.
 */
@Composable
private fun ChecklistItemRow(
    item: ChecklistItem,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggle: () -> Unit,
    onRename: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    // Viewers see the items and their ticks, but can't change them.
    val canEdit = LocalCanEdit.current

    Row(verticalAlignment = Alignment.CenterVertically) {
        // The checkbox and text are one accessible checkbox.
        Row(
            modifier = Modifier
                .weight(1f)
                .toggleable(
                    value = item.checked,
                    enabled = canEdit,
                    role = Role.Checkbox,
                    onValueChange = { onToggle() }
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = item.checked, onCheckedChange = null, enabled = canEdit)
            // SRS R7.4a: the item is shown as plain text.
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge,
                textDecoration = if (item.checked) TextDecoration.LineThrough else null,
                color = if (item.checked) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.padding(start = 12.dp)
            )
        }

        // ⋮ menu: rename (SRS R7.4b), reorder (SRS R7.4e), delete (SRS R7.4c).
        if (canEdit) Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "Options for ${item.title}")
            }

            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Rename") },
                    onClick = {
                        menuOpen = false
                        onRename()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Move up") },
                    enabled = canMoveUp,
                    onClick = {
                        menuOpen = false
                        onMoveUp()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Move down") },
                    enabled = canMoveDown,
                    onClick = {
                        menuOpen = false
                        onMoveDown()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    }
                )
            }
        }
    }
}

/**
 * Text field and button for adding an item. Pressing the keyboard's Done
 * key also adds it, and the field stays focused for typing the next one.
 */
@Composable
private fun AddItemField(onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }

    val addCurrentText = {
        if (text.isNotBlank()) {
            onAdd(text)
            text = ""
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text("New item") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(onDone = { addCurrentText() }),
        trailingIcon = {
            IconButton(onClick = addCurrentText, enabled = text.isNotBlank()) {
                Icon(Icons.Filled.Add, contentDescription = "Add item")
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    )
}

/** Pop-up for changing an item's text. */
@Composable
private fun RenameItemDialog(
    item: ChecklistItem,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by rememberSaveable { mutableStateOf(item.title) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename item") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences
                ),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onRename(text)
                    onDismiss()
                },
                enabled = text.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
