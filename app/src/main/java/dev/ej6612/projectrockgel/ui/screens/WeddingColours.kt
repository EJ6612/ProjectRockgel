// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.data.preferences.WeddingColour
import dev.ej6612.projectrockgel.ui.theme.Tones
import dev.ej6612.projectrockgel.viewmodel.WeddingColoursViewModel
import dev.ej6612.projectrockgel.viewmodel.WeddingColoursViewModelFactory
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The couple's wedding colours (SRS S6.1), and the one used as the app's
 * accent colour (S6.2), on the Profile tab and the onboarding details page.
 * Each change is saved at once, and choosing an accent recolours the app
 * straight away.
 */
@Composable
fun WeddingColoursSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val viewModel: WeddingColoursViewModel = viewModel(
        factory = WeddingColoursViewModelFactory(UserPreferencesRepository.getInstance(context))
    )
    val colours by viewModel.colours.collectAsStateWithLifecycle()
    val accent by viewModel.accent.collectAsStateWithLifecycle()
    // Nothing to show until the saved colours are read, so a full list
    // never flashes up as empty.
    colours?.let {
        WeddingColoursEditor(
            colours = it,
            accent = accent,
            onAdd = viewModel::add,
            onUpdate = viewModel::update,
            onRemove = viewModel::remove,
            onSetAccent = viewModel::setAccent,
            modifier = modifier
        )
    }
}

/** Which colour the form is open for: a new one, or the one at [index]. */
private sealed interface ColourForm {
    data object New : ColourForm
    data class Edit(val index: Int) : ColourForm
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeddingColoursEditor(
    colours: List<WeddingColour>,
    accent: Int?,
    onAdd: (WeddingColour, Boolean) -> Unit,
    onUpdate: (Int, WeddingColour, Boolean, Boolean) -> Unit,
    onRemove: (Int) -> Unit,
    onSetAccent: (Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    var form by rememberSaveable(stateSaver = ColourFormSaver) { mutableStateOf<ColourForm?>(null) }
    val full = colours.size >= WeddingColour.MAX

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Save up to ${WeddingColour.MAX} colours, and choose one as the app's accent colour. " +
                    "Tap a colour to change it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            colours.forEachIndexed { index, colour ->
                ColourChip(colour = colour, isAccent = colour.color == accent, onClick = { form = ColourForm.Edit(index) })
            }
            // SRS S6.1: an eleventh colour is refused, so there is no way to add one.
            if (!full) AddChip(onClick = { form = ColourForm.New })
        }
        if (full) {
            Text(
                "That's ${WeddingColour.MAX} colours, the most there's room for. Remove one to add another.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val accentColour = colours.firstOrNull { it.color == accent }
        if (accentColour != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Accent colour: ${accentColour.label}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { onSetAccent(null) }) { Text("Use the usual colours") }
            }
        } else if (colours.isNotEmpty()) {
            Text(
                "No accent colour: the app uses its usual colours.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    when (val open = form) {
        null -> Unit
        ColourForm.New -> WeddingColourDialog(
            initial = null,
            isAccent = false,
            onSave = { colour, makeAccent ->
                onAdd(colour, makeAccent)
                form = null
            },
            onRemove = null,
            onDismiss = { form = null }
        )
        is ColourForm.Edit -> {
            val colour = colours.getOrNull(open.index)
            if (colour == null) {
                // Removed meanwhile, e.g. by a restore: close the form.
                LaunchedEffect(open) { form = null }
            } else {
                val wasAccent = colour.color == accent
                WeddingColourDialog(
                    initial = colour,
                    isAccent = wasAccent,
                    onSave = { changed, makeAccent ->
                        onUpdate(open.index, changed, wasAccent, makeAccent)
                        form = null
                    },
                    onRemove = {
                        onRemove(open.index)
                        form = null
                    },
                    onDismiss = { form = null }
                )
            }
        }
    }
}

// Keeps the open form across rotation: -2 for none, -1 for a new colour,
// else the index of the colour being changed.
private val ColourFormSaver = Saver<ColourForm?, Int>(
    save = { form ->
        when (form) {
            null -> -2
            ColourForm.New -> -1
            is ColourForm.Edit -> form.index
        }
    },
    restore = { saved ->
        when (saved) {
            -2 -> null
            -1 -> ColourForm.New
            else -> ColourForm.Edit(saved)
        }
    }
)

/** A saved colour: a swatch with its name below. The accent has a tick. */
@Composable
private fun ColourChip(colour: WeddingColour, isAccent: Boolean, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clickable(role = Role.Button, onClickLabel = "Change", onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = colour.label + if (isAccent) ", accent colour" else ""
            }
            .padding(vertical = 4.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .background(Color(colour.color), CircleShape)
                // A thin edge, so ivory shows on a light background and navy on a dark one.
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .then(
                    if (isAccent) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier
                )
        ) {
            if (isAccent) Icon(Icons.Filled.Check, contentDescription = null, tint = readableOn(colour.color))
        }
        Text(
            colour.label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            // Already in the chip's description.
            modifier = Modifier.padding(top = 4.dp).clearAndSetSemantics {}
        )
    }
}

@Composable
private fun AddChip(onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "Add a wedding colour" }
            .padding(vertical = 4.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
        }
        Text("Add", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp).clearAndSetSemantics {})
    }
}

/** Common wedding colours, to start from. Any other can be made with the sliders or a hex code. */
private val PresetColours: List<WeddingColour> = listOf(
    WeddingColour(0xFFFFFFF0.toInt(), "Ivory"),
    WeddingColour(0xFFF7E7CE.toInt(), "Champagne"),
    WeddingColour(0xFFF4C2C2.toInt(), "Blush"),
    WeddingColour(0xFFDCAE96.toInt(), "Dusty rose"),
    WeddingColour(0xFF800020.toInt(), "Burgundy"),
    WeddingColour(0xFFE2725B.toInt(), "Terracotta"),
    WeddingColour(0xFFD4AF37.toInt(), "Gold"),
    WeddingColour(0xFF9CAF88.toInt(), "Sage"),
    WeddingColour(0xFF50C878.toInt(), "Emerald"),
    WeddingColour(0xFF8BA6C1.toInt(), "Dusty blue"),
    WeddingColour(0xFF1F305E.toInt(), "Navy"),
    WeddingColour(0xFFB57EDC.toInt(), "Lavender")
)

/**
 * The form for one colour: a preset, sliders or a hex code, an optional
 * name, and whether it is the app's accent.
 *
 * @param initial the colour being changed; null for a new one.
 * @param onRemove removes it; null for a new colour.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeddingColourDialog(
    initial: WeddingColour?,
    isAccent: Boolean,
    onSave: (WeddingColour, Boolean) -> Unit,
    onRemove: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val start = initial?.color ?: PresetColours[7].color
    val startHsl = rgbToHsl(start)
    var color by rememberSaveable { mutableIntStateOf(start) }
    var hue by rememberSaveable { mutableFloatStateOf(startHsl[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(startHsl[1]) }
    var lightness by rememberSaveable { mutableFloatStateOf(startHsl[2]) }
    var hexText by rememberSaveable { mutableStateOf(WeddingColour.toHex(start)) }
    var name by rememberSaveable { mutableStateOf(initial?.name ?: PresetColours[7].name) }
    var makeAccent by rememberSaveable { mutableStateOf(isAccent) }

    // The sliders and the hex code show the same colour: each sets the other.
    fun fromSliders() {
        color = hslToRgb(hue, saturation, lightness)
        hexText = WeddingColour.toHex(color)
    }
    fun fromColour(argb: Int) {
        color = argb
        hexText = WeddingColour.toHex(argb)
        val hsl = rgbToHsl(argb)
        hue = hsl[0]; saturation = hsl[1]; lightness = hsl[2]
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add a wedding colour" else "Change colour") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                // The colour as it will be saved.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier
                            .size(56.dp)
                            .background(Color(color), CircleShape)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    )
                    Text(WeddingColour.toHex(color), style = MaterialTheme.typography.titleMedium)
                }

                Text("Start from", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PresetColours.forEach { preset ->
                        Box(
                            Modifier
                                .size(32.dp)
                                .background(Color(preset.color), CircleShape)
                                .border(
                                    if (preset.color == color) 3.dp else 1.dp,
                                    if (preset.color == color) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                                    CircleShape
                                )
                                .clickable(role = Role.Button) {
                                    fromColour(preset.color)
                                    // Name it after the preset, unless the couple typed their own name.
                                    if (name.isBlank() || PresetColours.any { it.name == name }) name = preset.name
                                }
                                .semantics { contentDescription = preset.name }
                        )
                    }
                }

                ColourSlider("Hue", hue, 0f..360f, "${hue.roundToInt()}°") { hue = it; fromSliders() }
                ColourSlider("Saturation", saturation, 0f..1f, "${(saturation * 100).roundToInt()}%") { saturation = it; fromSliders() }
                ColourSlider("Lightness", lightness, 0f..1f, "${(lightness * 100).roundToInt()}%") { lightness = it; fromSliders() }

                OutlinedTextField(
                    value = hexText,
                    onValueChange = { text ->
                        hexText = text.take(7)
                        WeddingColour.parseHex(text)?.let { parsed ->
                            color = parsed
                            val hsl = rgbToHsl(parsed)
                            hue = hsl[0]; saturation = hsl[1]; lightness = hsl[2]
                        }
                    },
                    label = { Text("Hex code") },
                    placeholder = { Text("#9CAF88") },
                    isError = WeddingColour.parseHex(hexText) == null,
                    supportingText = if (WeddingColour.parseHex(hexText) == null) {
                        { Text("Six digits and letters A to F, e.g. #9CAF88") }
                    } else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(WeddingColour.MAX_NAME_LENGTH) },
                    label = { Text("Name (optional)") },
                    placeholder = { Text("e.g. Sage") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth()
                )

                // SRS S6.2: the accent colour.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = makeAccent, role = Role.Checkbox, onValueChange = { makeAccent = it })
                ) {
                    Checkbox(checked = makeAccent, onCheckedChange = null)
                    Text("Use as the app's accent colour", modifier = Modifier.padding(start = 12.dp))
                }
                onRemove?.let { remove ->
                    TextButton(onClick = remove) { Text("Remove colour", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(WeddingColour(color, name.trim()), makeAccent) },
                enabled = WeddingColour.parseHex(hexText) != null
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** A labelled slider, read out with its name and value. */
@Composable
private fun ColourSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit
) {
    Column {
        Row {
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.semantics {
                contentDescription = label
                stateDescription = valueText
            }
        )
    }
}

/** Black or white, whichever reads better on [argb], e.g. for the accent's tick. */
private fun readableOn(argb: Int): Color =
    if (Tones.contrast(argb, 0xFF000000.toInt()) >= Tones.contrast(argb, 0xFFFFFFFF.toInt())) Color.Black else Color.White

/** HSL (hue 0 to 360, saturation and lightness 0 to 1) as opaque ARGB. */
private fun hslToRgb(hue: Float, saturation: Float, lightness: Float): Int {
    val c = (1 - abs(2 * lightness - 1)) * saturation
    val h = (hue % 360) / 60f
    val x = c * (1 - abs(h % 2 - 1))
    val (r, g, b) = when {
        h < 1 -> Triple(c, x, 0f)
        h < 2 -> Triple(x, c, 0f)
        h < 3 -> Triple(0f, c, x)
        h < 4 -> Triple(0f, x, c)
        h < 5 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = lightness - c / 2
    fun channel(v: Float) = ((v + m) * 255).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}

/** [argb] as HSL: hue 0 to 360, saturation and lightness 0 to 1. */
private fun rgbToHsl(argb: Int): FloatArray {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val lightness = (max + min) / 2
    val delta = max - min
    if (delta == 0f) return floatArrayOf(0f, 0f, lightness)
    val saturation = delta / (1 - abs(2 * lightness - 1))
    val hue = when (max) {
        r -> 60 * (((g - b) / delta) % 6)
        g -> 60 * ((b - r) / delta + 2)
        else -> 60 * ((r - g) / delta + 4)
    }.let { if (it < 0) it + 360 else it }
    return floatArrayOf(hue, saturation.coerceIn(0f, 1f), lightness)
}
