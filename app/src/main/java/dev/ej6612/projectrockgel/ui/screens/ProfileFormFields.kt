package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The couple's basic information as a form: both partners' names and the
 * wedding date(s).
 *
 * Shared by onboarding (SRS 5.2) and the Edit profile screen (SRS 6.1), so the
 * two always ask for the same things in the same way. The caller owns the
 * values; this only draws them and reports changes.
 *
 * @param showErrors marks missing required information in red. Callers turn
 *   it on only after the user tries to continue with something missing.
 */
@Composable
fun ProfileFormFields(
    form: UserProfile,
    onPartnerOneNameChange: (String) -> Unit,
    onPartnerTwoNameChange: (String) -> Unit,
    onAddWeddingDates: (List<LocalDate>) -> Unit,
    onRemoveWeddingDays: (ClosedRange<LocalDate>) -> Unit,
    showErrors: Boolean,
    modifier: Modifier = Modifier
) {
    // Saveable so the date picker survives screen rotation.
    var showDatePicker by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier) {
        // SRS 5.2.1 / 6.1.1 and 5.2.2 / 6.1.2: both partners' names.
        NameField(
            label = "Partner #1 name",
            value = form.partnerOneName,
            onValueChange = onPartnerOneNameChange,
            showError = showErrors && form.partnerOneName.isBlank()
        )
        NameField(
            label = "Partner #2 name",
            value = form.partnerTwoName,
            onValueChange = onPartnerTwoNameChange,
            showError = showErrors && form.partnerTwoName.isBlank()
        )

        // SRS 5.2.3 / 6.1.3 and 2.1.1: wedding date(s). A wedding can span
        // several days; the Schedule shows only these (SRS 2.1.2).
        Text(
            text = "Wedding date(s)",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )

        if (form.weddingDates.isEmpty()) {
            Text(
                text = "Add at least one date.",
                style = MaterialTheme.typography.bodyMedium,
                // Turns red once the user has tried to continue without a date.
                color = if (showErrors) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        } else {
            // One row per run of back-to-back days (e.g. "Dec 14 – 16, 2026"),
            // each with a remove button that removes the whole run.
            groupConsecutiveDays(form.weddingDates).forEach { days ->
                val formatted = formatWeddingDays(days)
                ListItem(
                    headlineContent = { Text(formatted) },
                    trailingContent = {
                        IconButton(onClick = { onRemoveWeddingDays(days) }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove $formatted")
                        }
                    }
                )
            }
        }

        OutlinedButton(
            onClick = { showDatePicker = true },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text("Add dates", modifier = Modifier.padding(start = 8.dp))
        }
    }

    if (showDatePicker) {
        WeddingDatesPickerDialog(
            onDatesSelected = onAddWeddingDates,
            onDismiss = { showDatePicker = false }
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
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    )
}

// The most days one pick can add. A wedding rarely runs longer, and it stops
// a mis-tap (e.g. a range across two months) from filling the Schedule with
// dozens of day buttons. Longer weddings can still be added in parts.
private const val MAX_DAYS_PER_PICK = 14

/**
 * A calendar pop-up for picking wedding days. The user taps the first and
 * last day, and "Add" passes every day from one to the other, inclusive, to
 * [onDatesSelected], then closes the dialog. Tapping a single day (or the
 * same day twice) adds just that day.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WeddingDatesPickerDialog(
    onDatesSelected: (List<LocalDate>) -> Unit,
    onDismiss: () -> Unit
) {
    val pickerState = rememberDateRangePickerState()

    // The chosen days so far; empty until the first day is tapped.
    val start = pickerState.selectedStartDateMillis?.let(::utcMillisToLocalDate)
    val end = pickerState.selectedEndDateMillis?.let(::utcMillisToLocalDate) ?: start
    val pickedDays = if (start != null && end != null) {
        // A plain loop: LocalDate.datesUntil isn't available on older Android.
        generateSequence(start) { day -> day.plusDays(1) }
            .takeWhile { day -> !day.isAfter(end) }
            // Stop early: a long range only needs to be known to be too long.
            .take(MAX_DAYS_PER_PICK + 1)
            .toList()
    } else {
        emptyList()
    }
    val tooManyDays = pickedDays.size > MAX_DAYS_PER_PICK

    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    onDatesSelected(pickedDays)
                    onDismiss()
                },
                // Can't add until a day has been tapped, or if too many are chosen.
                enabled = pickedDays.isNotEmpty() && !tooManyDays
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
        DateRangePicker(
            state = pickerState,
            title = {
                Text(
                    text = if (tooManyDays) {
                        "Pick $MAX_DAYS_PER_PICK days or fewer"
                    } else {
                        "Tap the first and last day"
                    },
                    color = if (tooManyDays) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    // Lines up with the picker's own headline below.
                    modifier = Modifier.padding(start = 64.dp, end = 12.dp, top = 16.dp)
                )
            },
            // The calendar scrolls through months, so it takes the dialog's
            // remaining height rather than growing without limit.
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * The Material date picker reports the chosen day as milliseconds at midnight
 * UTC. Converting in UTC (not the phone's time zone) keeps the same calendar
 * day; converting in a zone behind UTC would give the day before.
 */
private fun utcMillisToLocalDate(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
