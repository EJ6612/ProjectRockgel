// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.data.diagnostics.DIAGNOSTICS_EMAIL_ADDRESS
import dev.ej6612.projectrockgel.data.diagnostics.DeviceDiagnostics
import dev.ej6612.projectrockgel.data.diagnostics.DiagnosticItem

/**
 * Lets the user send a troubleshooting email (SRS R14.7).
 *
 * The user can describe the problem and untick any technical detail they
 * don't want to share (SRS R14.7). Tapping the button only opens their email
 * app with everything filled in; they can still edit it there, and nothing is
 * sent unless they send it themselves.
 *
 * @param onBack returns to the Profile tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val appName = stringResource(R.string.app_name)

    // Gathered once; this information doesn't change while the screen is open.
    val diagnosticItems = remember(context) { DeviceDiagnostics.collect(context) }

    // Saveable so typing and choices survive screen rotation.
    var problemDescription by rememberSaveable { mutableStateOf("") }

    // Keys of the items the user has unticked. Everything starts included.
    var excludedKeys by rememberSaveable { mutableStateOf(listOf<String>()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Send diagnostics") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // imePadding keeps the text field above the on-screen keyboard.
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Having trouble? This opens an email to the developer with " +
                        "details that help with troubleshooting. Your wedding " +
                        "information (names, dates, vendors, events, and checklists) " +
                        "is never included.",
                style = MaterialTheme.typography.bodyMedium
            )

            OutlinedTextField(
                value = problemDescription,
                onValueChange = { problemDescription = it },
                label = { Text("What went wrong? (optional)") },
                minLines = 4,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Information to include",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp)
            )

            // One checkbox per detail, showing exactly what will be sent.
            Column {
                diagnosticItems.forEach { item ->
                    DiagnosticItemRow(
                        item = item,
                        included = item.key !in excludedKeys,
                        onToggle = {
                            excludedKeys = if (item.key in excludedKeys) {
                                excludedKeys - item.key
                            } else {
                                excludedKeys + item.key
                            }
                        }
                    )
                }
            }

            Text(
                text = "You can still edit or remove anything in your email app " +
                        "before sending.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = {
                    context.composeEmail(
                        to = DIAGNOSTICS_EMAIL_ADDRESS,
                        subject = "$appName diagnostics",
                        body = DeviceDiagnostics.buildEmailBody(
                            problemDescription = problemDescription,
                            includedItems = diagnosticItems.filter { it.key !in excludedKeys }
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Email, contentDescription = null)
                Text("Open email app", modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** A checkbox row showing one detail's label and value. The whole row is tappable. */
@Composable
private fun DiagnosticItemRow(
    item: DiagnosticItem,
    included: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // toggleable makes the whole row one accessible checkbox.
            .toggleable(
                value = included,
                role = Role.Checkbox,
                onValueChange = { onToggle() }
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // onCheckedChange = null because the row handles the tap.
        Checkbox(checked = included, onCheckedChange = null)

        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(text = item.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = item.value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
