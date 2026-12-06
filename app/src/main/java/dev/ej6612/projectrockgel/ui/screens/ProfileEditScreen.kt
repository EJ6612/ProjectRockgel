package dev.ej6612.projectrockgel.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.unit.dp
import dev.ej6612.projectrockgel.viewmodel.ProfileEditViewModel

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

    // Saveable so the dialog survives screen rotation.
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }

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
                    .padding(16.dp)
            ) {
                // SRS 6.1: the same fields onboarding asks for (SRS 5.2).
                ProfileFormFields(
                    form = form,
                    onPartnerOneNameChange = viewModel::updatePartnerOneName,
                    onPartnerTwoNameChange = viewModel::updatePartnerTwoName,
                    onAddWeddingDates = viewModel::addWeddingDates,
                    onRemoveWeddingDays = viewModel::removeWeddingDays,
                    showErrors = showErrors
                )
            }
        }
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
