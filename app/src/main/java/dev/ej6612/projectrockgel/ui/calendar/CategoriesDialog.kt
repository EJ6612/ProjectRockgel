// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.ui.components.EmojiPickerButton
import dev.ej6612.projectrockgel.ui.components.EmojiPickerSheet

/**
 * The floating categories window opened from the Schedule tab (SRS R5.1):
 * a back button at the top left and a scrollable list of categories.
 * Tapping a category edits it; "Add category" creates a new one.
 *
 * @param onSave adds or updates a category.
 * @param onDelete deletes a category by ID; its events move to "Other".
 */
@Composable
fun CategoriesDialog(
    categories: List<Category>,
    onSave: (Category) -> Unit,
    onDelete: (categoryId: String) -> Unit,
    onDismiss: () -> Unit
) {
    // The category open in the editor: null = editor closed.
    // A new, unsaved category is represented by a fresh Category with a new ID.
    var editing by rememberSaveable(stateSaver = CategorySaver) { mutableStateOf<Category?>(null) }
    var isNewCategory by rememberSaveable { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(vertical = 8.dp)) {
                // Header: back button on the left (SRS R5.1), then the title.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Text("Categories", style = MaterialTheme.typography.titleLarge)
                }

                // Scrollable list of categories (SRS R5.1). The height
                // limit keeps the window from filling the whole screen.
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(categories, key = { it.id }) { category ->
                        ListItem(
                            headlineContent = { Text(category.name) },
                            leadingContent = { CategoryBadge(category) },
                            trailingContent = {
                                Icon(Icons.Filled.Edit, contentDescription = "Edit ${category.name}")
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            // SRS R5.2: tap a category to modify it.
                            modifier = Modifier.clickable {
                                editing = category
                                isNewCategory = false
                            }
                        )
                    }
                }

                // SRS R5.2: add a new category.
                OutlinedButton(
                    onClick = {
                        editing = Category(
                            name = "",
                            color = CategoryColorChoices.first().second.toArgb(),
                            emoji = "⭐"
                        )
                        isNewCategory = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text("Add category", modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }

    editing?.let { category ->
        CategoryEditorDialog(
            initial = category,
            isNew = isNewCategory,
            onSave = { saved ->
                onSave(saved)
                editing = null
            },
            onDelete = {
                onDelete(category.id)
                editing = null
            },
            onDismiss = { editing = null }
        )
    }
}

/** The category's emoji on a circle of its colour. Decorative. */
@Composable
fun CategoryBadge(category: Category, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(36.dp)
            .background(Color(category.color), CircleShape)
    ) {
        Text(category.emoji)
    }
}

// One-tap emoji choices for wedding events, above the full emoji grid.
private val CategoryEmojiSuggestions = listOf(
    "💍", "📷", "🎈", "🍽️", "💃", "🚗", "🧹", "💐", "🎂", "🥂",
    "🎵", "💄", "👗", "🤵", "💒", "⛪", "🏨", "✈️", "📝", "⭐"
)

/**
 * Pop-up for adding or editing one category: name, emoji, and colour
 * (SRS R5.2). Existing categories other than "Other" can also be deleted
 * (SRS R5.4).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryEditorDialog(
    initial: Category,
    isNew: Boolean,
    onSave: (Category) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var emoji by rememberSaveable { mutableStateOf(initial.emoji) }
    var color by rememberSaveable { mutableStateOf(initial.color) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var showEmojiPicker by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "New category" else "Edit category") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // SRS R5.2a: Name.
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                // SRS R5.2c: Emoji, chosen from the emoji picker so it
                // can only ever be an emoji.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Emoji",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f)
                    )
                    EmojiPickerButton(emoji = emoji, onClick = { showEmojiPicker = true })
                }

                // SRS R5.2b: Colour.
                Text("Colour", style = MaterialTheme.typography.labelLarge)

                // Colour swatches. They wrap onto as many rows as needed.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CategoryColorChoices.forEach { (colorName, swatch) ->
                        ColorSwatch(
                            color = swatch,
                            colorName = colorName,
                            selected = swatch.toArgb() == color,
                            onClick = { color = swatch.toArgb() }
                        )
                    }
                }

                // "Other" can't be deleted: events need somewhere to go.
                if (!isNew && !initial.isBuiltInOther) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Delete category", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.trim(),
                            emoji = emoji,
                            color = color
                        )
                    )
                },
                enabled = name.isNotBlank()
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

    if (showEmojiPicker) {
        EmojiPickerSheet(
            onEmojiPicked = { emoji = it },
            onDismiss = { showEmojiPicker = false },
            suggestions = CategoryEmojiSuggestions
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete category?") },
            text = { Text("Events in \"${initial.name}\" will move to \"Other\".") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/** One round colour choice. Selected swatches get an outline. */
@Composable
private fun ColorSwatch(
    color: Color,
    colorName: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .background(color, CircleShape)
            .then(
                if (selected) {
                    Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                } else {
                    Modifier
                }
            )
            // Announced as e.g. "Teal, radio button, selected".
            .semantics { contentDescription = colorName }
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
    )
}

/**
 * Lets the category being edited survive screen rotation.
 * Saves the four fields as a list and rebuilds the Category from it.
 */
private val CategorySaver = androidx.compose.runtime.saveable.Saver<Category?, Any>(
    save = { category ->
        category?.let { arrayListOf(it.id, it.name, it.color, it.emoji) }
    },
    restore = { saved ->
        val fields = saved as List<*>
        Category(
            id = fields[0] as String,
            name = fields[1] as String,
            color = fields[2] as Int,
            emoji = fields[3] as String
        )
    }
)
