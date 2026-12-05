package dev.composeepub.demo.ui

import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.composeepub.demo.MainActivity

internal actual val supportsReaderDeviceControls: Boolean = true

@Composable
internal actual fun ReaderDeviceControls(
    keepScreenOn: Boolean,
    volumeKeyPaging: Boolean,
    onVolumePage: (direction: Int) -> Unit,
) {
    val activity = LocalContext.current.findMainActivity()
    val pageCallback = rememberUpdatedState(onVolumePage)
    DisposableEffect(activity, keepScreenOn, volumeKeyPaging) {
        if (activity == null) return@DisposableEffect onDispose { }

        fun sync() {
            val resumed = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (resumed && keepScreenOn) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            activity.readerVolumePageHandler = if (resumed && volumeKeyPaging) {
                { direction -> pageCallback.value(direction) }
            } else null
        }

        val observer = LifecycleEventObserver { _, _ -> sync() }
        activity.lifecycle.addObserver(observer)
        sync()
        onDispose {
            activity.lifecycle.removeObserver(observer)
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.readerVolumePageHandler = null
        }
    }
}

private tailrec fun Context.findMainActivity(): MainActivity? = when (this) {
    is MainActivity -> this
    is ContextWrapper -> baseContext.findMainActivity()
    else -> null
}
