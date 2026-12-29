package com.mekki.exynos2200.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.R
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PerfFrequencyPickerSheet(
    title: String,
    value: String,
    choices: List<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    emptyLabel: String = stringResource(R.string.freq_unchanged),
    allowCustomInput: Boolean = true,
    onStock: (() -> Unit)? = null,
    validValue: (String) -> Boolean = { it.trim().toBigDecimalOrNull() != null },
) {
    val options = remember(choices) { choices.distinct().sortedBy { it.toBigDecimalOrNull() } }
    val selected = options.indexOfFirst { choice ->
        choice == value || choice.toBigDecimalOrNull()?.let { candidate ->
            value.toBigDecimalOrNull()?.compareTo(candidate) == 0
        } == true
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = selected.coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    var customText by remember(value) { mutableStateOf(value) }
    val customValid = customText.isNotBlank() && validValue(customText.trim())

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Text(
                if (value.isBlank()) {
                    stringResource(R.string.freq_picker_steps_empty, options.size, emptyLabel)
                } else {
                    stringResource(R.string.freq_picker_steps_selected, options.size, value)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            if (onStock != null) {
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = value.isBlank(),
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = onStock,
                    ).testTag("frequency-picker-stock").padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.clock_stock), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.clock_stock_detail),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RadioButton(selected = value.isBlank(), onClick = null, enabled = enabled)
                }
            }
            if (allowCustomInput) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { customText = it },
                        label = { Text(stringResource(R.string.freq_picker_exact_mhz)) },
                        singleLine = true,
                        enabled = enabled,
                        isError = customText.isNotBlank() && !customValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            if (enabled && customValid) onSelect(customText.trim())
                        }),
                        modifier = Modifier.weight(1f).testTag("frequency-picker-custom-input"),
                    )
                    Button(
                        onClick = { if (customValid) onSelect(customText.trim()) },
                        enabled = enabled && customValid,
                    ) {
                        Text(stringResource(R.string.action_apply))
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(enabled = options.isNotEmpty(), onClick = {
                    scope.launch { listState.scrollToItem(0) }
                }) { Text(stringResource(R.string.freq_picker_lowest)) }
                TextButton(enabled = selected >= 0, onClick = {
                    scope.launch { listState.scrollToItem(selected) }
                }) { Text(stringResource(R.string.freq_picker_selected)) }
                TextButton(enabled = options.isNotEmpty(), onClick = {
                    scope.launch { listState.scrollToItem(options.lastIndex) }
                }) { Text(stringResource(R.string.freq_picker_highest)) }
            }
            HorizontalDivider()
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().selectableGroup()
                    .testTag("frequency-picker-options"),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                itemsIndexed(options, key = { _, choice -> choice }) { index, choice ->
                    val isSelected = index == selected
                    Surface(
                        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().selectable(
                                selected = isSelected,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = { onSelect(choice) },
                            ).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                stringResource(R.string.freq_mhz_value, choice),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            RadioButton(selected = isSelected, onClick = null, enabled = enabled)
                        }
                    }
                }
            }
            HorizontalDivider()
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).padding(8.dp)) {
                Text(stringResource(R.string.action_dismiss))
            }
        }
    }
}
