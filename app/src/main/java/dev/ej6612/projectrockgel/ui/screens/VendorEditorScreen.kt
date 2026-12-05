package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.ui.calendar.formatDayButtonLabel
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.viewmodel.VendorEditorLoadState
import dev.ej6612.projectrockgel.viewmodel.VendorEditorViewModel
import dev.ej6612.projectrockgel.viewmodel.VendorForm

/** A suggested vendor type: the emoji that is saved, and a label for the chip. */
private data class VendorTypePreset(val emoji: String, val label: String)

// Common wedding vendor types offered as one-tap choices. The user can still
// type any other emoji in the "Custom emoji" field.
private val VendorTypePresets = listOf(
    VendorTypePreset("🏢", "General"),
    VendorTypePreset("🏛️", "Venue"),
    VendorTypePreset("📷", "Photographer"),
    VendorTypePreset("🎥", "Videographer"),
    VendorTypePreset("💐", "Florist"),
    VendorTypePreset("🍽️", "Catering"),
    VendorTypePreset("🎂", "Cake"),
    VendorTypePreset("🎵", "Music"),
    VendorTypePreset("🎧", "DJ"),
    VendorTypePreset("👗", "Attire"),
    VendorTypePreset("🤵", "Suits"),
    VendorTypePreset("💇", "Hair"),
    VendorTypePreset("💄", "Makeup"),
    VendorTypePreset("💍", "Rings"),
    VendorTypePreset("💒", "Officiant"),
    VendorTypePreset("🎈", "Decor"),
    VendorTypePreset("✉️", "Stationery"),
    VendorTypePreset("🚗", "Transport"),
    VendorTypePreset("🏨", "Lodging")
)

/**
 * The dedicated screen for adding a new vendor or editing an existing one
 * (SRS 3.2.1, 3.2.3, 3.2.4). Whether it adds or edits is decided by the
 * [VendorEditorViewModel] it is given.
 *
 * Nothing is written to the database until the user taps Save. Leaving with
 * unsaved changes asks the user to confirm first.
 *
 * @param onClose leaves the screen (after saving, or when discarding).
 * @param onDeleted called after the vendor is deleted; the vendor's own page
 *   no longer exists at that point, so the caller should leave it too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VendorEditorScreen(
    viewModel: VendorEditorViewModel,
    onClose: () -> Unit,
    onDeleted: () -> Unit
) {
    val form = viewModel.form
    val availableChecklists by viewModel.availableChecklists.collectAsStateWithLifecycle()
    val availableEvents by viewModel.availableEvents.collectAsStateWithLifecycle()

    // Dialog visibility is saveable so dialogs survive screen rotation.
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }

    // The "Name is required" error only appears after the user tries to save,
    // so an empty form does not start out covered in red.
    var showNameError by rememberSaveable { mutableStateOf(false) }

    // Close button and system back both go through here: ask first if there
    // are unsaved changes, otherwise just leave.
    val requestClose: () -> Unit = {
        if (viewModel.hasUnsavedChanges) {
            showDiscardDialog = true
        } else {
            onClose()
        }
    }

    // Intercept the system back gesture only while there is something to lose.
    BackHandler(enabled = viewModel.hasUnsavedChanges) {
        showDiscardDialog = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (viewModel.isNewVendor) "New vendor" else "Edit vendor") },
                navigationIcon = {
                    IconButton(onClick = requestClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close without saving")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            if (form.isValid) {
                                viewModel.save(onSaved = onClose)
                            } else {
                                showNameError = true
                            }
                        },
                        enabled = viewModel.loadState == VendorEditorLoadState.Ready &&
                                !viewModel.isBusy
                    ) {
                        Text("Save")
                    }
                }
            )
        }
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)

        when (viewModel.loadState) {
            VendorEditorLoadState.Loading -> {
                Box(contentModifier, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            VendorEditorLoadState.NotFound -> {
                Box(contentModifier.padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = "This vendor no longer exists.",
                        textAlign = TextAlign.Center
                    )
                }
            }

            VendorEditorLoadState.Ready -> {
                VendorFormFields(
                    form = form,
                    availableChecklists = availableChecklists,
                    availableEvents = availableEvents,
                    showNameError = showNameError && !form.isValid,
                    onFormChange = viewModel::updateForm,
                    onToggleChecklist = viewModel::toggleChecklistLink,
                    onToggleEvent = viewModel::toggleEventLink,
                    // Only existing vendors can be deleted.
                    onDeleteClick = if (viewModel.isNewVendor) null else {
                        { showDeleteDialog = true }
                    },
                    modifier = contentModifier
                )
            }
        }
    }

    // "Discard changes?" confirmation.
    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard changes?") },
            text = { Text("Your changes to this vendor will not be saved.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        onClose()
                    }
                ) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text("Keep editing")
                }
            }
        )
    }

    // "Delete vendor?" confirmation. Deleting cannot be undone.
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete vendor?") },
            text = {
                Text(
                    "\"${form.name.ifBlank { "This vendor" }}\" will be removed, " +
                            "along with its links to events and checklists. This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        viewModel.delete(onDeleted = onDeleted)
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Every editable vendor field, top to bottom.
 *
 * @param onFormChange applies a change to the form, e.g. `{ it.copy(name = x) }`.
 * @param onDeleteClick shows the delete button when not null (edit mode only).
 */
@Composable
private fun VendorFormFields(
    form: VendorForm,
    availableChecklists: List<Checklist>,
    availableEvents: List<Event>,
    showNameError: Boolean,
    onFormChange: ((VendorForm) -> VendorForm) -> Unit,
    onToggleChecklist: (checklistId: String) -> Unit,
    onToggleEvent: (eventId: String) -> Unit,
    onDeleteClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            // imePadding keeps the focused field above the on-screen keyboard.
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header: large preview of the chosen vendor type emoji.
        VendorEmojiBadge(
            emoji = form.emoji.ifBlank { "?" },
            badgeSize = 80,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )

        // SRS 3.2.4.1: Name (the only required field).
        OutlinedTextField(
            value = form.name,
            onValueChange = { newName -> onFormChange { it.copy(name = newName) } },
            label = { Text("Name *") },
            isError = showNameError,
            supportingText = if (showNameError) {
                { Text("Name is required") }
            } else {
                null
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            modifier = Modifier.fillMaxWidth()
        )

        // SRS 3.2.4.2: Vendor type emoji.
        VendorTypePicker(
            selectedEmoji = form.emoji,
            onEmojiSelected = { emoji -> onFormChange { it.copy(emoji = emoji) } }
        )

        SectionHeader("Contact")

        // SRS 3.2.4.3: Phone number.
        OutlinedTextField(
            value = form.phone,
            onValueChange = { newPhone -> onFormChange { it.copy(phone = newPhone) } },
            label = { Text("Phone number") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth()
        )

        // Whether the card shows a "Text vendor" button (SRS 3.1.3.1.4).
        // Disabled until there is a phone number to text.
        LabeledSwitch(
            label = "Vendor accepts text messages",
            checked = form.textable && form.phone.isNotBlank(),
            enabled = form.phone.isNotBlank(),
            onCheckedChange = { checked -> onFormChange { it.copy(textable = checked) } }
        )

        // SRS 3.2.4.4: Email.
        OutlinedTextField(
            value = form.email,
            onValueChange = { newEmail -> onFormChange { it.copy(email = newEmail) } },
            label = { Text("Email") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth()
        )

        // SRS 3.2.4.5: Address. Used by the "Navigate" button.
        OutlinedTextField(
            value = form.address,
            onValueChange = { newAddress -> onFormChange { it.copy(address = newAddress) } },
            label = { Text("Address") },
            minLines = 2,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            modifier = Modifier.fillMaxWidth()
        )

        // SRS 3.2.4.6: Link events. Any number can be linked.
        SectionHeader("Linked events")

        if (availableEvents.isEmpty()) {
            Text(
                text = "No events yet. Add them in the Schedule tab to link them here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val timeFormatter = rememberCalendarTimeFormatter()
            Column {
                availableEvents.forEach { event ->
                    // Day and start time tell apart events with the same name.
                    val day = formatDayButtonLabel(event.start.toLocalDate())
                    val time = timeFormatter.formatTime(event.start.toLocalTime())
                    LinkCheckboxRow(
                        title = "${event.title} ($day, $time)",
                        linked = event.id in form.linkedEventIds,
                        onToggle = { onToggleEvent(event.id) }
                    )
                }
            }
        }

        // SRS 3.2.4.7: Link checklists. Any number can be linked.
        SectionHeader("Linked checklists")

        if (availableChecklists.isEmpty()) {
            Text(
                text = "No checklists yet. Create one in the Checklists tab to link it here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column {
                availableChecklists.forEach { checklist ->
                    LinkCheckboxRow(
                        title = checklist.title,
                        linked = checklist.id in form.linkedChecklistIds,
                        onToggle = { onToggleChecklist(checklist.id) }
                    )
                }
            }
        }

        // SRS 3.2.4.8: Notes.
        SectionHeader("Notes")

        OutlinedTextField(
            value = form.notes,
            onValueChange = { newNotes -> onFormChange { it.copy(notes = newNotes) } },
            label = { Text("Notes") },
            minLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth()
        )

        // SRS 3.2.2: Delete (edit mode only), kept at the bottom, away from Save.
        if (onDeleteClick != null) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            OutlinedButton(
                onClick = onDeleteClick,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Text("Delete vendor", modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/**
 * Lets the user choose the vendor type emoji: a scrolling row of common types,
 * plus a text field for any other emoji.
 */
@Composable
private fun VendorTypePicker(
    selectedEmoji: String,
    onEmojiSelected: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Vendor type",
            style = MaterialTheme.typography.titleSmall
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(VendorTypePresets, key = { it.label }) { preset ->
                FilterChip(
                    selected = preset.emoji == selectedEmoji,
                    onClick = { onEmojiSelected(preset.emoji) },
                    label = { Text("${preset.emoji} ${preset.label}") }
                )
            }
        }

        OutlinedTextField(
            value = selectedEmoji,
            // Keep only the last character typed, so typing a new emoji after
            // the current one replaces it instead of adding to it.
            onValueChange = { typed -> onEmojiSelected(lastGrapheme(typed)) },
            label = { Text("Custom emoji") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * Returns the last user-visible character of [text].
 *
 * Many emoji are made of several code points (skin tones, flags, families),
 * so this uses ICU's character BreakIterator rather than taking the last Char.
 */
internal fun lastGrapheme(text: String): String {
    if (text.isEmpty()) return ""

    val iterator = android.icu.text.BreakIterator.getCharacterInstance()
    iterator.setText(text)

    val end = iterator.last()
    val start = iterator.previous()
    return text.substring(start, end)
}

/**
 * A checkbox row for linking or unlinking one item (a checklist, vendor, etc.).
 * The whole row is tappable. Shared with the event editor.
 */
@Composable
internal fun LinkCheckboxRow(
    title: String,
    linked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // toggleable makes the whole row one accessible checkbox.
            .toggleable(
                value = linked,
                role = Role.Checkbox,
                onValueChange = { onToggle() }
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // onCheckedChange = null because the row handles the tap.
        Checkbox(checked = linked, onCheckedChange = null)
        Text(text = title, modifier = Modifier.padding(start = 12.dp))
    }
}

/** A label with a switch on the right. The whole row is tappable. */
@Composable
private fun LabeledSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        // onCheckedChange = null because the row handles the tap.
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A small heading that separates groups of fields. */
@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}
