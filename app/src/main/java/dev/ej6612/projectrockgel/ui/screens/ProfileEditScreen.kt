package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.ej6612.projectrockgel.viewmodel.ProfileEditViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The dedicated screen for editing the couple's basic info (SRS 6.1):
 * both partners' names and the wedding date(s).
 *
 * All three are required (matching onboarding, SRS 5.2). Nothing is saved
 * until the user taps Save, and leaving with unsaved changes asks first.
 *
 * @param onClose leaves the screen (after saving, or when discarding).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditScreen(
    viewModel: ProfileEditViewModel,
    onClose: () -> Unit
) {
    val form = viewModel.form

    // Dialog visibility is saveable so dialogs survive screen rotation.
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }

    // Errors only appear after the user tries to save with something missing.
    var showErrors by rememberSaveable { mutableStateOf(false) }

    // Close button and system back both go through here.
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
                title = { Text("Edit profile") },
                navigationIcon = {
                    IconButton(onClick = requestClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close without saving")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            if (form.isComplete) {
                                viewModel.save(onSaved = onClose)
                            } else {
                                showErrors = true
                            }
                        },
                        enabled = viewModel.isLoaded && !viewModel.isSaving
                    ) {
                        Text("Save")
                    }
                }
            )
        }
    ) { innerPadding ->
        if (!viewModel.isLoaded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    // imePadding keeps the focused field above the on-screen keyboard.
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // SRS 6.1.1 and 6.1.2: both partners' names.
                NameField(
                    label = "Partner #1 name",
                    value = form.partnerOneName,
                    onValueChange = viewModel::updatePartnerOneName,
                    showError = showErrors && form.partnerOneName.isBlank()
                )
                NameField(
                    label = "Partner #2 name",
                    value = form.partnerTwoName,
                    onValueChange = viewModel::updatePartnerTwoName,
                    showError = showErrors && form.partnerTwoName.isBlank()
                )

                // SRS 2.1.1 and 6.1.3: wedding date(s). A wedding can span
                // several days; the Schedule shows only these (SRS 2.1.2).
                Text(
                    text = "Wedding date(s)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp)
                )

                if (form.weddingDates.isEmpty()) {
                    Text(
                        text = "Add at least one date.",
                        style = MaterialTheme.typography.bodyMedium,
                        // Turns red once the user has tried to save without a date.
                        color = if (showErrors) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                } else {
                    // One row per day, each with its own remove button.
                    form.weddingDates.forEach { date ->
                        val formatted = formatWeddingDate(date)
                        ListItem(
                            headlineContent = { Text(formatted) },
                            trailingContent = {
                                IconButton(onClick = { viewModel.removeWeddingDate(date) }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Remove $formatted")
                                }
                            }
                        )
                    }
                }

                OutlinedButton(
                    onClick = { showDatePicker = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text("Add date", modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }

    if (showDatePicker) {
        WeddingDatePickerDialog(
            onDateSelected = viewModel::addWeddingDate,
            onDismiss = { showDatePicker = false }
        )
    }

    // "Discard changes?" confirmation.
    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard changes?") },
            text = { Text("Your changes to your profile will not be saved.") },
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
}

/** A single-line name field that shows "Required" when [showError] is true. */
@Composable
private fun NameField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    showError: Boolean
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = showError,
        supportingText = if (showError) {
            { Text("Required") }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * A calendar pop-up for picking one wedding day. Tapping "Add" passes the
 * chosen day to [onDateSelected], then closes the dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WeddingDatePickerDialog(
    onDateSelected: (LocalDate) -> Unit,
    onDismiss: () -> Unit
) {
    val pickerState = rememberDatePickerState()

    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        onDateSelected(utcMillisToLocalDate(millis))
                    }
                    onDismiss()
                },
                // Can't add until a day has been tapped.
                enabled = pickerState.selectedDateMillis != null
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    ) {
        DatePicker(state = pickerState)
    }
}

/**
 * The Material date picker reports the chosen day as milliseconds at midnight
 * UTC. Converting in UTC (not the phone's time zone) keeps the same calendar
 * day; converting in a zone behind UTC would give the day before.
 */
private fun utcMillisToLocalDate(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
