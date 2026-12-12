// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.ui.calendar.CalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.calendar.EventDatePickerDialog
import dev.ej6612.projectrockgel.ui.calendar.EventTimePickerDialog
import dev.ej6612.projectrockgel.ui.calendar.formatShortDate
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.viewmodel.ChecklistEditorLoadState
import dev.ej6612.projectrockgel.viewmodel.ChecklistEditorViewModel
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * The dedicated screen for adding a new checklist or editing an existing one
 * (SRS R7.2): title, date, and linked events and
 * vendors. Items are added on the checklist's own page.
 *
 * Works like the other editors: nothing is saved until Save is tapped, and
 * leaving with unsaved changes asks first.
 *
 * @param onSaved called with the checklist's ID after saving.
 * @param onClose leaves without saving.
 * @param onDeleted called after the checklist is deleted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChecklistEditorScreen(
    viewModel: ChecklistEditorViewModel,
    onSaved: (checklistId: String) -> Unit,
    onClose: () -> Unit,
    onDeleted: () -> Unit
) {
    val form = viewModel.form
    val events by viewModel.events.collectAsStateWithLifecycle()
    val vendors by viewModel.vendors.collectAsStateWithLifecycle()
    val timeFormatter = rememberCalendarTimeFormatter()

    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }

    var showTimePicker by rememberSaveable { mutableStateOf(false) }

    // The title error only appears after the user tries to save.
    var showTitleError by rememberSaveable { mutableStateOf(false) }

    val requestClose: () -> Unit = {
        if (viewModel.hasUnsavedChanges) {
            showDiscardDialog = true
        } else {
            onClose()
        }
    }

    BackHandler(enabled = viewModel.hasUnsavedChanges) {
        showDiscardDialog = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (viewModel.isNewChecklist) "New checklist" else "Edit checklist") },
                navigationIcon = {
                    IconButton(onClick = requestClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close without saving")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            if (form.isValid) {
                                viewModel.save(onSaved = onSaved)
                            } else {
                                showTitleError = true
                            }
                        },
                        enabled = viewModel.loadState == ChecklistEditorLoadState.Ready &&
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
            ChecklistEditorLoadState.Loading -> {
                Box(contentModifier, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            ChecklistEditorLoadState.NotFound -> {
                Box(contentModifier.padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("This checklist no longer exists.", textAlign = TextAlign.Center)
                }
            }

            ChecklistEditorLoadState.Ready -> {
                Column(
                    modifier = contentModifier
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // SRS R7.2a: Title (required).
                    val titleError = showTitleError && form.title.isBlank()
                    OutlinedTextField(
                        value = form.title,
                        onValueChange = viewModel::updateTitle,
                        label = { Text("Title *") },
                        isError = titleError,
                        supportingText = if (titleError) {
                            { Text("Title is required") }
                        } else {
                            null
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // SRS R7.2c: the checklist's date (optional, at most
                    // one), with an optional time and a reminder switch.
                    ChecklistEditorSectionHeader("Date")
                    val checklistDate = form.date
                    if (checklistDate == null) {
                        HintText("No date set.")
                    } else {
                        ChecklistDateRow(
                            checklistDate = checklistDate,
                            timeFormatter = timeFormatter,
                            onPickTime = { showTimePicker = true },
                            onReminderChange = viewModel::setReminder,
                            onRemove = viewModel::clearDate
                        )
                        if (checklistDate.remind) {
                            // A reminder in the past never goes off.
                            if (checklistDate.reminderDateTime.isBefore(LocalDateTime.now())) {
                                HintText("This reminder time has already passed, so it won't go off.")
                            }
                            // Warn if the reminder can't show (or may be late).
                            ReminderAccessWarning()
                        }
                    }
                    OutlinedButton(
                        onClick = { showDatePicker = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (checklistDate == null) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Text("Add date", modifier = Modifier.padding(start = 8.dp))
                        } else {
                            Icon(Icons.Filled.Edit, contentDescription = null)
                            Text("Change date", modifier = Modifier.padding(start = 8.dp))
                        }
                    }

                    // SRS R7.2e: Linked events.
                    ChecklistEditorSectionHeader("Linked events")
                    if (events.isEmpty()) {
                        HintText("No events yet. Add them in the Schedule tab to link them here.")
                    } else {
                        Column {
                            events.forEach { event ->
                                val day = formatShortDate(event.start.toLocalDate())
                                val time = timeFormatter.formatTime(event.start.toLocalTime())
                                LinkCheckboxRow(
                                    title = "${event.title} ($day, $time)",
                                    linked = event.id in form.linkedEventIds,
                                    onToggle = { viewModel.toggleEventLink(event.id) }
                                )
                            }
                        }
                    }

                    // SRS R7.2e: Linked vendors.
                    ChecklistEditorSectionHeader("Linked vendors")
                    if (vendors.isEmpty()) {
                        HintText("No vendors yet. Add them in the Vendors tab to link them here.")
                    } else {
                        Column {
                            vendors.forEach { vendor ->
                                LinkCheckboxRow(
                                    title = "${vendor.emoji} ${vendor.name}",
                                    linked = vendor.id in form.linkedVendorIds,
                                    onToggle = { viewModel.toggleVendorLink(vendor.id) }
                                )
                            }
                        }
                    }

                    // SRS R7.2: Delete (edit mode only).
                    if (!viewModel.isNewChecklist) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        OutlinedButton(
                            onClick = { showDeleteDialog = true },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null)
                            Text("Delete checklist", modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        EventDatePickerDialog(
            // Start the calendar on the current date, or today.
            initialDate = form.date?.date ?: LocalDate.now(),
            onDateSelected = viewModel::setDate,
            onDismiss = { showDatePicker = false }
        )
    }

    // The time picker for the date. "No time" clears its time.
    val pickingFor = form.date
    if (showTimePicker && pickingFor != null) {
        EventTimePickerDialog(
            initialTime = pickingFor.time ?: DEFAULT_PICKER_TIME,
            onTimeSelected = viewModel::setTime,
            onDismiss = { showTimePicker = false },
            onClear = { viewModel.setTime(null) }
        )
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard changes?") },
            text = { Text("Your changes to this checklist will not be saved.") },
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

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete checklist?") },
            text = {
                Text(
                    "\"${form.title.ifBlank { "This checklist" }}\" and all of its items " +
                            "will be removed, along with its links. This cannot be undone."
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

/** Grey helper text, e.g. when there is nothing to link yet. */
@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** A small heading that separates groups of fields. */
@Composable
private fun ChecklistEditorSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}

// Where the time picker starts for a date that has no time yet.
private val DEFAULT_PICKER_TIME: LocalTime = LocalTime.of(9, 0)

/**
 * The checklist's date in the editor, e.g.
 * "Sat, Apr 17 / 3:00 PM · Reminder on".
 *
 * Tapping the row picks its time (optional). The bell turns its reminder
 * on or off: the reminder goes off at the time, or at 00:00 that day if no
 * time is set. The cross removes the date, with its time and reminder.
 */
@Composable
private fun ChecklistDateRow(
    checklistDate: ChecklistDate,
    timeFormatter: CalendarTimeFormatter,
    onPickTime: () -> Unit,
    onReminderChange: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val label = formatShortDate(checklistDate.date)
    val timeText = checklistDate.time?.let(timeFormatter::formatTime)

    // e.g. "3:00 PM · Reminder on", or "No time · Reminder at 00:00".
    val details = buildList {
        add(timeText ?: "No time")
        if (checklistDate.remind) {
            add(
                if (timeText != null) {
                    "Reminder on"
                } else {
                    "Reminder at ${timeFormatter.formatTime(LocalTime.MIDNIGHT)}"
                }
            )
        }
    }.joinToString(" · ")

    ListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(details) },
        modifier = Modifier.clickable(
            // Read out by TalkBack, e.g. "Double tap to set time".
            onClickLabel = if (timeText == null) "Set time" else "Change time",
            onClick = onPickTime
        ),
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A toggle: TalkBack also reads whether it is on or off.
                IconToggleButton(
                    checked = checklistDate.remind,
                    onCheckedChange = onReminderChange
                ) {
                    Icon(
                        imageVector = if (checklistDate.remind) {
                            Icons.Filled.Notifications
                        } else {
                            Icons.Outlined.NotificationsNone
                        },
                        contentDescription = "Reminder for $label"
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Filled.Close, contentDescription = "Remove $label")
                }
            }
        }
    )
}
