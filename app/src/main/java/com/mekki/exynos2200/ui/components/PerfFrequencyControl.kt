package com.mekki.exynos2200.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.R
import com.mekki.exynos2200.perf.perfFrequencyArgument
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun PerfFrequencyControl(
    id: String,
    label: String,
    value: String,
    choices: List<String>,
    onValue: (String) -> Unit,
    onSettle: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    pendingSync: Boolean = false,
    keepBlank: Boolean = true,
    stepChoices: Boolean = true,
    resetToken: Int = 0,
    hzMultiplier: Long = 1000L,
    pickerTitle: String = label,
    /** Offers "Stock". A blank [value] then means Tweaks sets no limit. */
    onStock: (() -> Unit)? = null,
    emptyLabel: String = stringResource(
        if (onStock != null) R.string.clock_stock else if (keepBlank) R.string.freq_unchanged else R.string.freq_select,
    ),
    validValue: (String) -> Boolean = { perfFrequencyArgument(it, hzMultiplier) != null },
    headerPrefix: (@Composable () -> Unit)? = null,
    /** Shown under the header across the full width. */
    supporting: (@Composable () -> Unit)? = null,
) {
    var dragging by remember(id) { mutableStateOf<Float?>(null) }
    var dragRange by remember(id) { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    var dragSelectors by remember(id) { mutableStateOf<List<Pair<Float, String>>?>(null) }
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    var lastResetToken by remember(id) { mutableIntStateOf(resetToken) }
    val interaction = remember(id) { MutableInteractionSource() }

    LaunchedEffect(resetToken) {
        if (lastResetToken != resetToken) {
            lastResetToken = resetToken
            dragging = null
            dragRange = null
            dragSelectors = null
        }
    }

    val editorText = value
    val settle by rememberUpdatedState(onSettle)
    val draft by rememberUpdatedState(onValue)
    val parsed = editorText.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
    val selectors = remember(choices) {
        choices.mapNotNull { text -> text.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let { it to text } }
            .distinctBy { it.first }.sortedBy { it.first }
    }
    val gestureSelectors = dragSelectors ?: selectors
    val table = remember(gestureSelectors) { gestureSelectors.map { it.first } }
    val stepped = stepChoices && gestureSelectors.size > 1
    val lower = minOf(table.firstOrNull() ?: 0f, parsed ?: Float.MAX_VALUE)
    val upper = maxOf(table.lastOrNull() ?: 0f, parsed ?: 0f)
    val range = if (stepped) 0f..gestureSelectors.lastIndex.toFloat() else lower..maxOf(lower, upper)
    val target = if (stepped) table.indices.minBy { abs(table[it] - (parsed ?: table.last())) }.toFloat()
    else (parsed ?: table.lastOrNull() ?: lower).coerceIn(range)

    fun selectionText(position: Float): String = if (stepped) {
        gestureSelectors[position.roundToInt().coerceIn(gestureSelectors.indices)].second
    } else {
        BigDecimal.valueOf(position.toDouble()).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

    val displayValue = dragging?.let(::selectionText) ?: editorText
    val hasSelection = dragging != null || parsed != null
    val defaults = SliderDefaults.colors()
    val sliderColors = if (hasSelection) defaults else defaults.copy(
        activeTrackColor = defaults.inactiveTrackColor,
        activeTickColor = defaults.inactiveTickColor,
        disabledActiveTrackColor = defaults.disabledInactiveTrackColor,
        disabledActiveTickColor = defaults.disabledInactiveTickColor,
    )

    fun settleSelection(selection: Float) {
        val text = selectionText(selection)
        draft(text)
        settle(text)
        dragging = null
        dragRange = null
        dragSelectors = null
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // Wraps instead of squeezing the name on narrow screens and large fonts.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (headerPrefix != null) {
                headerPrefix()
            } else {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onStock != null && displayValue.isNotBlank()) {
                    Surface(
                        onClick = onStock,
                        enabled = enabled,
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp).testTag("frequency-$id-stock"),
                    ) {
                        Icon(
                            Icons.Outlined.RestartAlt,
                            contentDescription = stringResource(R.string.cd_clock_to_stock, pickerTitle),
                            modifier = Modifier.padding(6.dp),
                        )
                    }
                }
                val unmanaged = onStock != null && displayValue.isBlank()
                Surface(
                    onClick = { if (enabled) expanded = true },
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    color = if (unmanaged) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.primaryContainer,
                    contentColor = if (unmanaged) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.heightIn(min = 32.dp).testTag("frequency-$id-pick"),
                ) {
                    Row(
                        Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (pendingSync) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.8.dp,
                                color = LocalContentColor.current,
                            )
                        }
                        Text(
                            if (displayValue.isBlank()) emptyLabel else stringResource(R.string.freq_mhz_value, displayValue),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Icon(
                            Icons.Outlined.ArrowDropDown,
                            contentDescription = stringResource(R.string.cd_choose_frequency, label),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
        supporting?.invoke()

        if (upper > lower && (!stepChoices || stepped)) {
            val sliderCd = stringResource(R.string.cd_frequency_slider, label)
            Slider(
                value = dragging ?: target,
                onValueChange = {
                    if (dragging == null) {
                        dragRange = range
                        dragSelectors = selectors
                    }
                    dragging = it
                },
                onValueChangeFinished = {
                    (dragging ?: target.takeIf { parsed == null })?.let(::settleSelection)
                    dragging = null
                    dragRange = null
                    dragSelectors = null
                },
                valueRange = dragRange ?: range,
                steps = if (stepped) (gestureSelectors.size - 2).coerceAtLeast(0) else 0,
                enabled = enabled,
                interactionSource = interaction,
                colors = sliderColors,
                thumb = {
                    SliderDefaults.Thumb(
                        interactionSource = interaction,
                        colors = sliderColors,
                        enabled = enabled,
                        modifier = Modifier.alpha(if (hasSelection) 1f else 0f),
                    )
                },
                track = { slider ->
                    if (hasSelection) {
                        SliderDefaults.Track(slider, colors = sliderColors, enabled = enabled)
                    } else {
                        // No gap for the hidden thumb.
                        SliderDefaults.Track(
                            slider, colors = sliderColors, enabled = enabled,
                            thumbTrackGapSize = 0.dp, trackInsideCornerSize = 8.dp,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp).testTag("frequency-$id-slider")
                    .semantics {
                        contentDescription = sliderCd
                        if (!hasSelection) {
                            stateDescription = emptyLabel
                            setProgress { selection ->
                                if (!enabled || !selection.isFinite()) false else {
                                    settleSelection(selection.coerceIn(range))
                                    true
                                }
                            }
                        }
                    },
            )
        }

        if (expanded) {
            PerfFrequencyPickerSheet(
                title = pickerTitle,
                value = editorText,
                choices = choices,
                enabled = enabled,
                emptyLabel = emptyLabel,
                validValue = validValue,
                onStock = onStock?.let { release ->
                    {
                        expanded = false
                        release()
                    }
                },
                onDismiss = { expanded = false },
                onSelect = { choice ->
                    expanded = false
                    draft(choice)
                    settle(choice)
                },
            )
        }
    }
}
