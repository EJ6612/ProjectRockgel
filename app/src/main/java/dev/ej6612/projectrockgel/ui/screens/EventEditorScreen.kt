package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.notifications.ReminderScheduler
import dev.ej6612.projectrockgel.ui.calendar.EventDatePickerDialog
import dev.ej6612.projectrockgel.ui.calendar.EventTimePickerDialog
import dev.ej6612.projectrockgel.ui.calendar.ReminderChoices
import dev.ej6612.projectrockgel.ui.calendar.eventReminderLabel
import dev.ej6612.projectrockgel.ui.calendar.formatEditorDate
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.viewmodel.EventEditorLoadState
import dev.ej6612.projectrockgel.viewmodel.EventEditorViewModel
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Which date or time picker pop-up is open on the event editor, if any.
 * A custom reminder is picked in two steps: its date, then its time.
 */
private enum class EventPicker { StartDate, StartTime, EndDate, EndTime, ReminderDate, ReminderTime }

/**
 * The dedicated screen for adding a new event or editing an existing one
 * (SRS 2.2.1, 2.2.3, 2.2.4). Works like the vendor editor: nothing is saved
 * until Save is tapped, and leaving with unsaved changes asks first.
 *
 * @param onClose leaves the screen (after saving or discarding).
 * @param onDeleted called after the event is deleted. Separate from [onClose]
 *  because the event's own page must be left too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventEditorScreen(
    viewModel: EventEditorViewModel,
    onClose: () -> Unit,
    onDeleted: () -> Unit
) {
    val form = viewModel.form
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val vendors by viewModel.vendors.collectAsStateWithLifecycle()
    val checklists by viewModel.checklists.collectAsStateWithLifecycle()
    val weddingDates by viewModel.weddingDates.collectAsStateWithLifecycle()

    // Dialog visibility is saveable so dialogs survive screen rotation.
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    var openPicker by rememberSaveable { mutableStateOf<EventPicker?>(null) }

    // A custom reminder's day, chosen in its first step and kept until its
    // time is picked. An ISO date string so it survives rotation.
    var customReminderDate by rememberSaveable { mutableStateOf<String?>(null) }

    // Errors only appear after the user tries to save.
    var showErrors by rememberSaveable { mutableStateOf(false) }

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
                title = { Text(if (viewModel.isNewEvent) "New event" else "Edit event") },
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
                                showErrors = true
                            }
                        },
                        enabled = viewModel.loadState == EventEditorLoadState.Ready &&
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
            EventEditorLoadState.Loading -> {
                Box(contentModifier, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            EventEditorLoadState.NotFound -> {
                Box(contentModifier.padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("This event no longer exists.", textAlign = TextAlign.Center)
                }
            }

            EventEditorLoadState.Ready -> {
                Column(
                    modifier = contentModifier
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // SRS 2.2.4.1: Title (required).
                    val showTitleError = showErrors && form.title.isBlank()
                    OutlinedTextField(
                        value = form.title,
                        onValueChange = { title -> viewModel.updateForm { it.copy(title = title) } },
                        label = { Text("Title *") },
                        isError = showTitleError,
                        supportingText = if (showTitleError) {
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

                    // SRS 2.2.4.4, 2.2.5, 2.2.6: Category. New events start in
                    // "Other" (test d.b.b); editing can re-categorize.
                    EditorSectionHeader("Category")
                    CategoryPicker(
                        categories = categories,
                        selectedId = form.categoryId,
                        onSelect = { id -> viewModel.updateForm { it.copy(categoryId = id) } }
                    )

                    // SRS 2.2.4.2, 2.2.4.3: Start and end times.
                    EditorSectionHeader("Time")
                    DateTimeRow(
                        label = "Starts",
                        dateTime = form.start,
                        onPickDate = { openPicker = EventPicker.StartDate },
                        onPickTime = { openPicker = EventPicker.StartTime }
                    )
                    DateTimeRow(
                        label = "Ends",
                        dateTime = form.end,
                        onPickDate = { openPicker = EventPicker.EndDate },
                        onPickTime = { openPicker = EventPicker.EndTime }
                    )

                    // Shown straight away (not only after Save), since it's
                    // usually caused by the last change the user made.
                    if (!form.endsAfterStart) {
                        WarningText("The event must end after it starts.", isError = true)
                    }

                    // The calendar only shows wedding days (SRS 2.1.2), so
                    // warn if this event wouldn't appear.
                    if (weddingDates.isNotEmpty() && form.start.toLocalDate() !in weddingDates) {
                        WarningText(
                            "This day isn't one of your wedding days, so the event " +
                                    "won't appear on the schedule."
                        )
                    }

                    // SRS 2.2.4.5: Notification setting. The reminder itself
                    // is scheduled once the event is saved (ReminderScheduler).
                    ReminderPicker(
                        minutesBefore = form.reminderMinutesBefore,
                        customReminderAt = form.customReminderAt,
                        onSelectPreset = viewModel::setPresetReminder,
                        onSelectCustom = { openPicker = EventPicker.ReminderDate }
                    )

                    // Point out a reminder that can't help: one whose time has
                    // passed (e.g. "1 hour before" an event starting in 20
                    // minutes), or a custom one after the start. Saving is
                    // still allowed.
                    val customAt = form.customReminderAt
                    val reminderAt = customAt
                        ?: form.reminderMinutesBefore?.let { form.start.minusMinutes(it.toLong()) }
                    if (reminderAt != null && reminderAt.isBefore(LocalDateTime.now())) {
                        WarningText("This reminder time has already passed, so it won't go off.")
                    } else if (customAt != null && customAt.isAfter(form.start)) {
                        WarningText("This reminder is after the event starts.")
                    }

                    if (reminderAt != null) {
                        ReminderAccessWarning()
                    }

                    // SRS 2.2.4.6: Location.
                    OutlinedTextField(
                        value = form.location,
                        onValueChange = { location ->
                            viewModel.updateForm { it.copy(location = location) }
                        },
                        label = { Text("Location") },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // SRS 2.2.4.7: Link vendors.
                    EditorSectionHeader("Linked vendors")
                    if (vendors.isEmpty()) {
                        WarningText("No vendors yet. Add them in the Vendors tab to link them here.")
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

                    // SRS 2.2.4.8: Link checklists.
                    EditorSectionHeader("Linked checklists")
                    if (checklists.isEmpty()) {
                        WarningText(
                            "No checklists yet. Create them in the Checklists tab to link them here."
                        )
                    } else {
                        Column {
                            checklists.forEach { checklist ->
                                LinkCheckboxRow(
                                    title = checklist.title,
                                    linked = checklist.id in form.linkedChecklistIds,
                                    onToggle = { viewModel.toggleChecklistLink(checklist.id) }
                                )
                            }
                        }
                    }

                    // SRS 2.2.4.9: Notes.
                    EditorSectionHeader("Notes")
                    OutlinedTextField(
                        value = form.notes,
                        onValueChange = { notes -> viewModel.updateForm { it.copy(notes = notes) } },
                        label = { Text("Notes") },
                        minLines = 4,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // SRS 2.2.2: Delete (edit mode only).
                    if (!viewModel.isNewEvent) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        OutlinedButton(
                            onClick = { showDeleteDialog = true },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null)
                            Text("Delete event", modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
    }

    // Date and time pickers. Changing the start moves the end with it.
    when (openPicker) {
        EventPicker.StartDate -> EventDatePickerDialog(
            initialDate = form.start.toLocalDate(),
            onDateSelected = viewModel::setStartDate,
            onDismiss = { openPicker = null }
        )

        EventPicker.StartTime -> EventTimePickerDialog(
            initialTime = form.start.toLocalTime(),
            onTimeSelected = viewModel::setStartTime,
            onDismiss = { openPicker = null }
        )

        EventPicker.EndDate -> EventDatePickerDialog(
            initialDate = form.end.toLocalDate(),
            onDateSelected = viewModel::setEndDate,
            onDismiss = { openPicker = null }
        )

        EventPicker.EndTime -> EventTimePickerDialog(
            initialTime = form.end.toLocalTime(),
            onTimeSelected = viewModel::setEndTime,
            onDismiss = { openPicker = null }
        )

        // Custom reminder, step 1: the day. Starts on the current custom
        // reminder's day, or the event's day.
        EventPicker.ReminderDate -> EventDatePickerDialog(
            initialDate = form.customReminderAt?.toLocalDate() ?: form.start.toLocalDate(),
            onDateSelected = { date ->
                customReminderDate = date.toString()
                openPicker = EventPicker.ReminderTime
            },
            // The dialog also calls this after a date is picked; only close
            // if it wasn't, i.e. the user cancelled.
            onDismiss = {
                if (openPicker == EventPicker.ReminderDate) openPicker = null
            }
        )

        // Custom reminder, step 2: the time. Starts on the current custom
        // reminder's time, or an hour before the event.
        EventPicker.ReminderTime -> EventTimePickerDialog(
            initialTime = form.customReminderAt?.toLocalTime()
                ?: form.start.minusHours(1).toLocalTime(),
            onTimeSelected = { time ->
                customReminderDate?.let { LocalDate.parse(it) }?.let { date ->
                    viewModel.setCustomReminder(date.atTime(time))
                }
            },
            onDismiss = {
                openPicker = null
                customReminderDate = null
            }
        )

        null -> Unit
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard changes?") },
            text = { Text("Your changes to this event will not be saved.") },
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
            title = { Text("Delete event?") },
            text = {
                Text(
                    "\"${form.title.ifBlank { "This event" }}\" will be removed, along " +
                            "with its links to vendors and checklists. This cannot be undone."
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

/** One chip per category, showing its emoji and name. One is always selected. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryPicker(
    categories: List<Category>,
    selectedId: String,
    onSelect: (String) -> Unit
) {
    // If the selected category was deleted, show "Other" as selected,
    // which is where the event will end up.
    val effectiveSelectedId = if (categories.any { it.id == selectedId }) {
        selectedId
    } else {
        Category.OTHER_ID
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        categories.forEach { category ->
            FilterChip(
                selected = category.id == effectiveSelectedId,
                onClick = { onSelect(category.id) },
                label = { Text("${category.emoji} ${category.name}") }
            )
        }
    }
}

/** "Starts: [date] [time]" with buttons that open the pickers. */
@Composable
private fun DateTimeRow(
    label: String,
    dateTime: LocalDateTime,
    onPickDate: () -> Unit,
    onPickTime: () -> Unit
) {
    val timeFormatter = rememberCalendarTimeFormatter()
    val dateText = formatEditorDate(dateTime.toLocalDate())
    val timeText = timeFormatter.formatTime(dateTime.toLocalTime())

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(text = label, modifier = Modifier.weight(0.25f))

        // The buttons only show the date and time, so screen readers are
        // given the field name too, e.g. "Starts date: Sat, Apr 17, 2027".
        OutlinedButton(
            onClick = onPickDate,
            modifier = Modifier
                .weight(0.5f)
                .semantics { contentDescription = "$label date: $dateText" }
        ) {
            Text(dateText, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
        }
        OutlinedButton(
            onClick = onPickTime,
            modifier = Modifier
                .weight(0.25f)
                .semantics { contentDescription = "$label time: $timeText" }
        ) {
            Text(timeText, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
        }
    }
}

/**
 * "Reminder: 15 minutes before", opening a menu of choices when tapped: the
 * presets, or "Custom…" to pick a date and time ([onSelectCustom]).
 */
@Composable
private fun ReminderPicker(
    minutesBefore: Int?,
    customReminderAt: LocalDateTime?,
    onSelectPreset: (Int?) -> Unit,
    onSelectCustom: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val timeFormatter = rememberCalendarTimeFormatter()

    Box {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "Reminder: " +
                        eventReminderLabel(minutesBefore, customReminderAt, timeFormatter)
            )
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ReminderChoices.forEach { (minutes, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onSelectPreset(minutes)
                        expanded = false
                    }
                )
            }
            // Opens a date picker, then a time picker.
            DropdownMenuItem(
                text = { Text("Custom…") },
                onClick = {
                    onSelectCustom()
                    expanded = false
                }
            )
        }
    }
}

/** A small note under a field. Red when [isError] is true. */
@Composable
private fun WarningText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    )
}

/** A small heading that separates groups of fields. */
@Composable
private fun EditorSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}
