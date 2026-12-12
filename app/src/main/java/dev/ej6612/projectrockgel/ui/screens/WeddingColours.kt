// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import dev.ej6612.projectrockgel.data.WeddingColourRepository
import dev.ej6612.projectrockgel.model.ColourHex
import dev.ej6612.projectrockgel.model.WeddingColour
import dev.ej6612.projectrockgel.ui.components.LocalCanEdit
import dev.ej6612.projectrockgel.ui.theme.Tones
import dev.ej6612.projectrockgel.viewmodel.WeddingColoursViewModel
import dev.ej6612.projectrockgel.viewmodel.WeddingColoursViewModelFactory
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The couple's wedding colours (SRS S6.1), and the one used as this
 * phone's accent colour (S6.2), on the Profile tab and the onboarding
 * details page. Each change is saved at once and syncs like the rest of
 * the plan, and choosing an accent recolours the app straight away.
 * A wedding team's viewer sees the colours and can choose an accent, but
 * can't change them.
 */
@Composable
fun WeddingColoursSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val viewModel: WeddingColoursViewModel = viewModel(
        factory = WeddingColoursViewModelFactory(WeddingColourRepository.create(context))
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Nothing to show until the saved colours are read, so a full list
    // never flashes up as empty.
    state?.let { (colours, accentId) ->
        WeddingColoursEditor(
            colours = colours,
            accentId = accentId,
            canEdit = LocalCanEdit.current,
            onAdd = viewModel::add,
            onUpdate = viewModel::update,
            onRemove = viewModel::remove,
            onSetAccent = viewModel::setAccent,
            modifier = modifier
        )
    }
}

/** Which colour the form is open for: a new one, or the colour [id]. */
private sealed interface ColourForm {
    data object New : ColourForm
    data class Edit(val id: String) : ColourForm
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeddingColoursEditor(
    colours: List<WeddingColour>,
    accentId: String?,
    canEdit: Boolean,
    onAdd: (WeddingColour, Boolean) -> Unit,
    onUpdate: (WeddingColour, Boolean, Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onSetAccent: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var form by rememberSaveable(stateSaver = ColourFormSaver) { mutableStateOf<ColourForm?>(null) }
    // More than MAX is possible after colours were added on two phones at once.
    val full = colours.size >= WeddingColour.MAX

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            when {
                !canEdit && colours.isEmpty() -> "The couple hasn't chosen any wedding colours yet."
                // A viewer can't change the plan (SRS R11.1d), but the accent is this phone's own.
                !canEdit -> "Tap a colour to use it as the app's accent colour on this phone."
                else -> "Save up to ${WeddingColour.MAX} colours. Tap one to use it as the app's accent colour, " +
                        "and touch and hold one to change it."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            colours.forEach { colour ->
                val isAccent = colour.id == accentId
                ColourChip(
                    colour = colour,
                    isAccent = isAccent,
                    // A tap chooses the accent, or turns it off again; a long
                    // press opens the form, for those who may change the plan.
                    onClick = { onSetAccent(if (isAccent) null else colour.id) },
                    onLongClick = if (canEdit) ({ form = ColourForm.Edit(colour.id) }) else null
                )
            }
            // SRS S6.1: a colour past the limit is refused, so there is no way to add one.
            if (canEdit && !full) AddChip(onClick = { form = ColourForm.New })
        }
        if (canEdit && full) {
            Text(
                "That's ${WeddingColour.MAX} colours, the most there's room for. Remove one to add another.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val accentColour = colours.firstOrNull { it.id == accentId }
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
        ColourForm.New -> if (full || !canEdit) {
            // Filled meanwhile, e.g. by a partner's colours arriving: the new
            // one would be refused, so close the form rather than lose it quietly.
            LaunchedEffect(open) { form = null }
        } else {
            WeddingColourDialog(
                initial = null,
                isAccent = false,
                onSave = { color, name, makeAccent ->
                    onAdd(WeddingColour(color = color, name = name), makeAccent)
                    form = null
                },
                onRemove = null,
                onDismiss = { form = null }
            )
        }
        is ColourForm.Edit -> {
            val colour = colours.firstOrNull { it.id == open.id }
            if (colour == null || !canEdit) {
                // Removed meanwhile, e.g. by a partner or a restore: close the form.
                LaunchedEffect(open) { form = null }
            } else {
                val wasAccent = colour.id == accentId
                WeddingColourDialog(
                    initial = colour,
                    isAccent = wasAccent,
                    onSave = { color, name, makeAccent ->
                        onUpdate(colour.copy(color = color, name = name), wasAccent, makeAccent)
                        form = null
                    },
                    onRemove = {
                        onRemove(colour.id)
                        form = null
                    },
                    onDismiss = { form = null }
                )
            }
        }
    }
}

// Keeps the open form across rotation: "" for a new colour, else the ID
// of the colour being changed. Nothing is saved when no form is open.
private val ColourFormSaver = Saver<ColourForm?, String>(
    save = { form ->
        when (form) {
            null -> null
            ColourForm.New -> ""
            is ColourForm.Edit -> form.id
        }
    },
    restore = { saved -> if (saved.isEmpty()) ColourForm.New else ColourForm.Edit(saved) }
)

/**
 * A saved colour: a swatch with its name below. The accent has a tick.
 * Tapping it toggles it as the accent; [onLongClick], if any, changes it.
 * A screen reader offers both actions by name.
 */
@Composable
private fun ColourChip(colour: WeddingColour, isAccent: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = if (isAccent) "Use the usual colours" else "Use as accent colour",
                onClick = onClick,
                onLongClickLabel = if (onLongClick != null) "Change" else null,
                onLongClick = onLongClick
            )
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

/** A ready-made colour in the form. */
private data class PresetColour(val color: Int, val name: String)

/** Common wedding colours, to start from. Any other can be made with the sliders or a hex code. */
private val PresetColours: List<PresetColour> = listOf(
    PresetColour(0xFFFFFFF0.toInt(), "Ivory"),
    PresetColour(0xFFF7E7CE.toInt(), "Champagne"),
    PresetColour(0xFFF4C2C2.toInt(), "Blush"),
    PresetColour(0xFFDCAE96.toInt(), "Dusty rose"),
    PresetColour(0xFF800020.toInt(), "Burgundy"),
    PresetColour(0xFFE2725B.toInt(), "Terracotta"),
    PresetColour(0xFFD4AF37.toInt(), "Gold"),
    PresetColour(0xFF9CAF88.toInt(), "Sage"),
    PresetColour(0xFF50C878.toInt(), "Emerald"),
    PresetColour(0xFF8BA6C1.toInt(), "Dusty blue"),
    PresetColour(0xFF1F305E.toInt(), "Navy"),
    PresetColour(0xFFB57EDC.toInt(), "Lavender")
)

/** What a new colour starts as. */
private val DefaultPreset = PresetColours.first { it.name == "Sage" }

/**
 * The form for one colour: a preset, sliders or a hex code, an optional
 * name, and whether it is the app's accent.
 *
 * @param initial the colour being changed; null for a new one.
 * @param onSave saves the colour (ARGB), its name and whether it is the accent.
 * @param onRemove removes it; null for a new colour.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeddingColourDialog(
    initial: WeddingColour?,
    isAccent: Boolean,
    onSave: (color: Int, name: String, makeAccent: Boolean) -> Unit,
    onRemove: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val start = initial?.color ?: DefaultPreset.color
    val startHsl = rgbToHsl(start)
    var color by rememberSaveable { mutableIntStateOf(start) }
    var hue by rememberSaveable { mutableFloatStateOf(startHsl[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(startHsl[1]) }
    var lightness by rememberSaveable { mutableFloatStateOf(startHsl[2]) }
    var hexText by rememberSaveable { mutableStateOf(ColourHex.format(start)) }
    var name by rememberSaveable { mutableStateOf(initial?.name ?: DefaultPreset.name) }
    var makeAccent by rememberSaveable { mutableStateOf(isAccent) }

    // The sliders and the hex code show the same colour: each sets the other.
    fun fromSliders() {
        color = hslToRgb(hue, saturation, lightness)
        hexText = ColourHex.format(color)
    }
    fun fromColour(argb: Int) {
        color = argb
        hexText = ColourHex.format(argb)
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
                    Text(ColourHex.format(color), style = MaterialTheme.typography.titleMedium)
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
                        ColourHex.parse(text)?.let { parsed ->
                            color = parsed
                            val hsl = rgbToHsl(parsed)
                            hue = hsl[0]; saturation = hsl[1]; lightness = hsl[2]
                        }
                    },
                    label = { Text("Hex code") },
                    placeholder = { Text("#9CAF88") },
                    isError = ColourHex.parse(hexText) == null,
                    supportingText = if (ColourHex.parse(hexText) == null) {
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
                onClick = { onSave(color, name.trim(), makeAccent) },
                enabled = ColourHex.parse(hexText) != null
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
