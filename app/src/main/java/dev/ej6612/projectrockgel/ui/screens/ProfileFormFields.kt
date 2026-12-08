package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.ui.calendar.EventDatePickerDialog
import java.time.LocalDate

/**
 * The couple's basic information as a form: your name, your partner's name
 * and the wedding date.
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
    onYourNameChange: (String) -> Unit,
    onPartnerNameChange: (String) -> Unit,
    onWeddingDateChange: (LocalDate) -> Unit,
    showErrors: Boolean,
    modifier: Modifier = Modifier
) {
    // Saveable so the date picker survives screen rotation.
    var showDatePicker by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier) {
        // SRS 5.2.1 / 6.1.1 and 5.2.2 / 6.1.2: both names, yours first. Each
        // partner's phone has its own "you"; partner sync swaps them.
        NameField(
            label = "Your name",
            value = form.yourName,
            onValueChange = onYourNameChange,
            showError = showErrors && form.yourName.isBlank()
        )
        NameField(
            label = "Your partner's name",
            value = form.partnerName,
            onValueChange = onPartnerNameChange,
            showError = showErrors && form.partnerName.isBlank()
        )

        // SRS 5.2.3 / 6.1.3 and 2.1.1: the wedding date (one day).
        Text(
            text = "Wedding date",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )

        val weddingDate = form.weddingDate
        Text(
            text = weddingDate?.let(::formatWeddingDate) ?: "Not set yet.",
            style = if (weddingDate != null) {
                MaterialTheme.typography.bodyLarge
            } else {
                MaterialTheme.typography.bodyMedium
            },
            // "Not set yet" turns red once the user has tried to continue without it.
            color = when {
                weddingDate != null -> MaterialTheme.colorScheme.onSurface
                showErrors -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        )

        OutlinedButton(
            onClick = { showDatePicker = true },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
        ) {
            Icon(Icons.Filled.CalendarToday, contentDescription = null)
            Text(
                text = if (weddingDate == null) "Set date" else "Change date",
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }

    if (showDatePicker) {
        EventDatePickerDialog(
            // Start on the current date, or today.
            initialDate = form.weddingDate ?: LocalDate.now(),
            onDateSelected = onWeddingDateChange,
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
