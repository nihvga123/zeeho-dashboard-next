package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import java.util.Locale
import kotlin.math.abs

/**
 * 甲胄控制器调参面板：列出控制器参数树与当前值，点数值型参数可改。
 * 只做调参，不展示母线电压/温度等仪表量（那部分另行实现）。
 */
@Composable
internal fun ChiajouTuningDialog(show: Boolean, onDismiss: () -> Unit) {
    val state by ChiajouTuningBus.state.collectAsState()
    var editing by remember { mutableStateOf<ChiajouParam?>(null) }
    var input by remember { mutableStateOf("") }
    val target = editing
    CouiOverlayDialog(
        show = show,
        title = stringResource(R.string.cext_chiajou_dialog_title),
        summary = target?.name ?: state.message,
        onDismissRequest = { if (target != null) editing = null else onDismiss() },
        customContent = {
            Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                if (target != null) {
                    CardListGroup {
                        item {
                            BasicComponent(
                                title = target.name,
                                summary = "#${target.id} · " + stringResource(
                                    R.string.cext_chiajou_current, chiajouFormatValue(state.values[target.key]),
                                ),
                            )
                        }
                        item {
                            InputPreference(
                                value = input,
                                onValueChange = { input = it.take(12) },
                                title = stringResource(R.string.cext_chiajou_new_value),
                                hint = stringResource(R.string.cext_chiajou_value_hint),
                                maxCount = 12,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            )
                        }
                    }
                } else {
                    CardListGroup {
                        item {
                            BasicComponent(
                                title = stringResource(R.string.cext_chiajou_status),
                                summary = state.message.ifBlank { "—" } + "\n" + stringResource(
                                    R.string.cext_chiajou_count, state.params.size, state.values.size,
                                ),
                                endActions = {
                                    SmallSecondaryButton(stringResource(R.string.cext_chiajou_reread)) {
                                        ChiajouTuningBus.requestTree()
                                    }
                                },
                            )
                        }
                        state.params.take(300).forEach { param ->
                            item {
                                val value = chiajouFormatValue(state.values[param.key])
                                val editable = param.writable && !param.isSwitch
                                BasicComponent(
                                    title = param.name,
                                    summary = "#${param.id} · " + value +
                                        if (editable) "" else " · " + stringResource(R.string.cext_chiajou_readonly),
                                    onClick = if (editable) ({
                                        editing = param
                                        input = state.values[param.key]?.let { chiajouFormatEditable(it) } ?: ""
                                    }) else null,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) {
        if (target != null) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.cext_chiajou_cancel)) { editing = null },
                positive = DialogButtonBarAction(
                    stringResource(R.string.cext_chiajou_write),
                    recommended = true,
                    enabled = input.toDoubleOrNull() != null,
                ) {
                    val value = input.toDoubleOrNull()
                    if (value != null) {
                        ChiajouTuningBus.requestWrite(target, value)
                        editing = null
                    }
                },
            )
        } else {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.cext_chiajou_close)) { onDismiss() },
                positive = DialogButtonBarAction(stringResource(R.string.cext_chiajou_reread), recommended = true) {
                    ChiajouTuningBus.requestTree()
                },
            )
        }
    }
}

/** 当前值展示：整数就不带小数，其余保留两位。 */
private fun chiajouFormatValue(value: Double?): String {
    if (value == null || !value.isFinite()) return "—"
    return if (abs(value - Math.round(value)) < 0.0005) Math.round(value).toString()
    else String.format(Locale.US, "%.2f", value)
}

private fun chiajouFormatEditable(value: Double): String =
    if (abs(value - Math.round(value)) < 0.0005) Math.round(value).toString()
    else String.format(Locale.US, "%.2f", value)
