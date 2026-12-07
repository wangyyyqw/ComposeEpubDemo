package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal enum class ReaderSettingsSection(val label: String) { Theme("主题"), Typography("排版"), Controls("设置") }

internal fun restoreDefaultReaderSettings(
    preferences: ReaderPreferences,
    onChange: (ReaderPreferences) -> Unit,
) {
    onChange(preferences.resetAllSettings())
}

/** 滑动时只更新面板草稿，结束后回调真实设置；保存期间由宿主禁用，成功后再重排。 */
@Composable
internal fun ReaderSettingsPanel(
    preferences: ReaderPreferences,
    onChange: (ReaderPreferences) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    error: String? = null,
    section: ReaderSettingsSection = ReaderSettingsSection.Typography,
) {
    var draft by remember(preferences) { mutableStateOf(preferences) }
    LaunchedEffect(preferences, enabled, error) { if (enabled) draft = preferences }
    val commit = { onChange(draft) }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        when (section) {
            ReaderSettingsSection.Typography -> ReaderTypographySettings(draft, { draft = it }, commit, enabled)
            ReaderSettingsSection.Controls -> ReaderControlSettings(draft, { draft = it; onChange(it) }, enabled)
            ReaderSettingsSection.Theme -> ReaderAppearancePanel(draft.appearance,
                { val next = draft.withReaderAppearance(it); draft = next; onChange(next) }, enabled, inkMode = draft.inkMode)
        }
    }
}

@Composable
private fun ReaderTypographySettings(draft: ReaderPreferences, change: (ReaderPreferences) -> Unit,
    commit: () -> Unit, enabled: Boolean) {
    ReaderSettingSlider(SettingSlider("字号", draft.fontSizePx, ReaderPreferences.FontSizeRange, 19, "px"),
        { change(draft.copy(fontSizePx = it)) }, commit, enabled)
    ReaderSettingSlider(SettingSlider("行高", draft.lineHeightMultiplier, ReaderPreferences.LineHeightRange, 17, "倍"),
        { change(draft.copy(lineHeightMultiplier = it)) }, commit, enabled)
    ReaderSettingSlider(SettingSlider("段距", draft.paragraphSpacingPx, ReaderPreferences.ParagraphSpacingRange, 39, "px"),
        { change(draft.copy(paragraphSpacingPx = it)) }, commit, enabled)
    HorizontalDivider()
    Text("正文边距", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    ReaderMarginSliders(draft, change, commit, enabled)
    TextButton(onClick = { change(draft.resetTypography()); commit() }, enabled = enabled) { Text("恢复默认排版") }
}

@Composable
private fun ReaderControlSettings(draft: ReaderPreferences, change: (ReaderPreferences) -> Unit, enabled: Boolean) {
    Text("阅读控制", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    ReaderPreferenceToggle("全屏点击下一页", draft.isFullScreenTapNext, enabled,
        { change(draft.withFullScreenTapNext(it)) })
    ReaderTapZoneSettings(draft, enabled) { zones -> change(draft.withTapZones(zones)) }
    TextButton(onClick = {
        change(draft.copy(fullScreenTapNext = false, tapZones = ReaderTapZones.Defaults))
    }, enabled = enabled) { Text("恢复默认点击区域") }
    ReaderReadingLayoutModeChoice(draft.readingLayoutMode, enabled) {
        change(draft.copy(readingLayoutMode = it))
    }
    ReaderPageTurnModeChoice(draft.pageTurnMode, enabled) { change(draft.copy(pageTurnMode = it)) }
    ReaderPreferenceToggle("墨水屏模式", draft.inkMode, enabled,
        { change(draft.copy(inkMode = it)) }, "正文文字采用黑白高对比，书籍背景与图像保留原色，并强制无动画（保留所选翻页模式）")
    ReaderPreferenceToggle("屏幕常亮", draft.keepScreenOn, enabled && supportsReaderDeviceControls,
        { change(draft.copy(keepScreenOn = it)) }, if (supportsReaderDeviceControls) null else "仅 Android 设备支持")
    ReaderPreferenceToggle("音量键翻页", draft.volumeKeyPaging, enabled && supportsReaderDeviceControls,
        { change(draft.copy(volumeKeyPaging = it)) }, if (supportsReaderDeviceControls) null else "仅 Android 设备支持")
    HorizontalDivider()
    ReaderPreferenceToggle("时间与设备电量", draft.showDeviceStatus, enabled,
        { change(draft.copy(showDeviceStatus = it)) }, "显示真实设备状态；无法取得电量时仅显示时间")
    Text("纸面四角信息", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    for (slot in ReaderCornerSlot.entries) {
        ReaderCornerChoice(slot, draft.cornerInfo.contentAt(slot), enabled) { content ->
            change(draft.copy(cornerInfo = draft.cornerInfo.withContent(slot, content)))
        }
    }
    TextButton(onClick = { restoreDefaultReaderSettings(draft, change) }, enabled = enabled) {
        Text("恢复全部默认设置")
    }
}

@Composable
private fun ReaderReadingLayoutModeChoice(
    mode: ReadingLayoutMode,
    enabled: Boolean,
    onSelect: (ReadingLayoutMode) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("阅读布局")
        Box {
            TextButton(
                onClick = { expanded = true },
                enabled = enabled,
                modifier = Modifier.semantics {
                    contentDescription = "阅读布局"
                    stateDescription = "当前：${mode.label}"
                },
            ) { Text(mode.label) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                ReadingLayoutMode.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = { expanded = false; onSelect(option) },
                        enabled = enabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderPageTurnModeChoice(
    mode: PageTurnMode,
    enabled: Boolean,
    onSelect: (PageTurnMode) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val available = pageTurnMeshAvailable()
    val visibleMode = if (mode == PageTurnMode.Simulation3d && !available) PageTurnMode.SlideHorizontal else mode
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("翻页模式")
        Box {
            TextButton(
                onClick = { expanded = true },
                enabled = enabled,
                modifier = Modifier.semantics {
                    contentDescription = "翻页模式"
                    stateDescription = "当前：${visibleMode.label}"
                },
            ) { Text(visibleMode.label) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                PageTurnMode.entries.filter { available || it != PageTurnMode.Simulation3d }.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = { expanded = false; onSelect(option) },
                        enabled = enabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderTapZoneSettings(
    preferences: ReaderPreferences,
    enabled: Boolean,
    onChange: (ReaderTapZones) -> Unit,
) {
    Text("九宫格点击区域", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Text("点按区域可循环切换：上一页、下一页、菜单、无动作。", style = MaterialTheme.typography.bodySmall)
    val zones = preferences.tapZones ?: ReaderTapZones.legacyFallback(preferences.fullScreenTapNext)
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        for (row in 0..2) Row(Modifier.fillMaxWidth()) {
            for (column in 0..2) {
                val index = row * 3 + column
                val zone = ReaderTapZone.entries[index]
                val action = zones.actionAt(index)
                Box(
                    Modifier.weight(1f).padding(2.dp).heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(
                            enabled = enabled,
                            role = Role.Button,
                            onClickLabel = "切换点击动作",
                        ) { onChange(zones.cycleAction(index)) }
                        .semantics {
                            contentDescription = "${zone.label}点击区域"
                            stateDescription = "当前动作：${action.label}"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(zone.label, style = MaterialTheme.typography.labelSmall)
                        Text(action.label, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderCornerChoice(
    slot: ReaderCornerSlot,
    content: ReaderCornerContent,
    enabled: Boolean,
    onSelect: (ReaderCornerContent) -> Unit,
) {
    var expanded by remember(slot) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("${slot.label}角")
        Box {
            TextButton(
                onClick = { expanded = true },
                enabled = enabled,
                modifier = Modifier.semantics {
                    contentDescription = "${slot.label}角信息"
                    stateDescription = "当前：${content.label}"
                },
            ) { Text(content.label) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                ReaderCornerContent.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = { expanded = false; onSelect(option) },
                        enabled = enabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderPreferenceToggle(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    description: String? = null,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ReaderMarginSliders(
    preferences: ReaderPreferences,
    onChange: (ReaderPreferences) -> Unit,
    onFinished: () -> Unit,
    enabled: Boolean,
) {
    val margins = preferences.margins
    ReaderSettingSlider(SettingSlider("左边距", margins.left, ReaderContentMargins.HorizontalRange, 47, "px"),
        { onChange(preferences.copy(margins = margins.copy(left = it))) }, onFinished, enabled)
    ReaderSettingSlider(SettingSlider("右边距", margins.right, ReaderContentMargins.HorizontalRange, 47, "px"),
        { onChange(preferences.copy(margins = margins.copy(right = it))) }, onFinished, enabled)
    ReaderSettingSlider(SettingSlider("上边距", margins.top, ReaderContentMargins.VerticalRange, 59, "px"),
        { onChange(preferences.copy(margins = margins.copy(top = it))) }, onFinished, enabled)
    ReaderSettingSlider(SettingSlider("下边距", margins.bottom, ReaderContentMargins.VerticalRange, 59, "px"),
        { onChange(preferences.copy(margins = margins.copy(bottom = it))) }, onFinished, enabled)
}

private data class SettingSlider(
    val label: String,
    val value: Float,
    val range: ClosedFloatingPointRange<Float>,
    val steps: Int,
    val unit: String,
)

@Composable
private fun ReaderSettingSlider(
    setting: SettingSlider,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
    enabled: Boolean,
) {
    val displayValue = (setting.value * 100f).roundToInt() / 100f
    val valueLabel = "${displayValue.toString().removeSuffix(".0")} ${setting.unit}"
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(setting.label, style = MaterialTheme.typography.bodyMedium)
            Text(valueLabel, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(value = setting.value, onValueChange = onChange, onValueChangeFinished = onFinished,
            valueRange = setting.range, steps = setting.steps, enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = setting.label
                stateDescription = valueLabel
            })
    }
}
