package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable

/** 跨平台保留同一偏好模型；设备能力只由对应平台实现公开。 */
internal expect val supportsReaderDeviceControls: Boolean

@Composable
internal expect fun ReaderDeviceControls(
    keepScreenOn: Boolean,
    volumeKeyPaging: Boolean,
    onVolumePage: (direction: Int) -> Unit,
)
