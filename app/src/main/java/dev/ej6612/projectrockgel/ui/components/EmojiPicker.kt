// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.emoji2.emojipicker.EmojiPickerView

/*
 * Choosing an emoji, for categories (SRS R5.2c) and vendor types
 * (SRS R6.3b). The user picks from a grid instead of typing, so only an
 * emoji can ever be chosen.
 */

/**
 * Shows the chosen [emoji] with "Change"; tapping it should open
 * [EmojiPickerSheet]. Put a label such as "Emoji" next to or above it.
 */
@Composable
fun EmojiPickerButton(
    emoji: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(onClick = onClick, modifier = modifier) {
        Text(text = emoji, fontSize = 24.sp)
        Text(text = "Change", modifier = Modifier.padding(start = 8.dp))
    }
}

/**
 * A sheet that slides up with every emoji, using Jetpack's emoji picker:
 * grouped like a keyboard (smileys, food, travel…), with recently used ones
 * first and skin tone choices. Tapping one passes it to [onEmojiPicked] and
 * closes the sheet.
 *
 * @param suggestions optional emojis shown in a row above the grid, for
 *   one-tap choices.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmojiPickerSheet(
    onEmojiPicked: (String) -> Unit,
    onDismiss: () -> Unit,
    suggestions: List<String> = emptyList()
) {
    // The picker's listener is set once; this always calls the latest callbacks.
    val currentOnPicked by rememberUpdatedState(onEmojiPicked)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    fun pick(emoji: String) {
        currentOnPicked(emoji)
        currentOnDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // The grid scrolls up and down, so dragging mustn't move the sheet.
        // It closes with the close button, Back, or a tap outside.
        sheetGesturesEnabled = false,
        dragHandle = null
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp)
            ) {
                Text(
                    text = "Choose an emoji",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close")
                }
            }

            if (suggestions.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 8.dp)
                ) {
                    items(suggestions, key = { it }) { emoji ->
                        TextButton(onClick = { pick(emoji) }) {
                            Text(text = emoji, fontSize = 24.sp)
                        }
                    }
                }
            }

            // Jetpack's picker is an Android View, hosted here in Compose.
            // Up to 400dp tall, less if the screen is short (e.g. landscape).
            AndroidView(
                factory = { context ->
                    EmojiPickerView(context).apply {
                        setOnEmojiPickedListener { item -> pick(item.emoji) }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
            )
        }
    }
}
