package dev.composeepub.demo.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.activity.ComponentActivity

actual val supportsReaderDeviceControls: Boolean = true

@Composable
internal actual fun rememberReaderDeviceStatus(): ReaderDeviceStatus {
    val context = LocalContext.current.applicationContext
    var status by remember(context) { mutableStateOf(ReaderDeviceStatus(readerLocalTime())) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                status = if (intent?.action == Intent.ACTION_BATTERY_CHANGED) intent.readerBatteryStatus()
                    else status.copy(time = readerLocalTime())
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            ?.let { status = it.readerBatteryStatus() }
        onDispose { context.unregisterReceiver(receiver) }
    }
    return status
}

private fun readerLocalTime(): String = DateFormat.format("HH:mm", System.currentTimeMillis()).toString()

private fun Intent.readerBatteryStatus(): ReaderDeviceStatus {
    if (hasExtra(BatteryManager.EXTRA_PRESENT) && !getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) {
        return ReaderDeviceStatus(readerLocalTime())
    }
    val state = getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
    return ReaderDeviceStatus(readerLocalTime(),
        readerBatteryPercent(getIntExtra(BatteryManager.EXTRA_LEVEL, -1), getIntExtra(BatteryManager.EXTRA_SCALE, -1)),
        when (state) {
            BatteryManager.BATTERY_STATUS_CHARGING -> true
            BatteryManager.BATTERY_STATUS_FULL -> getIntExtra(BatteryManager.EXTRA_PLUGGED, -1).takeIf { it >= 0 }?.let { it > 0 }
            BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
            else -> null
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
actual fun readerStableInsets(): WindowInsets = WindowInsets.systemBarsIgnoringVisibility
    .union(WindowInsets.displayCutout).union(WindowInsets.mandatorySystemGestures)

/** 捕获进入阅读前的窗口状态；菜单切换只改栏的可见性，不更换正文安全区。 */
@Suppress("DEPRECATION")
@Composable
actual fun ReaderSystemBars(menuVisible: Boolean, darkIcons: Boolean) {
    val activity = LocalContext.current.findReaderActivity() ?: return
    val window = activity.window
    val view = LocalView.current
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    val visible = rememberUpdatedState(menuVisible)
    val light = rememberUpdatedState(darkIcons)
    val applyBars = {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = light.value
        controller.isAppearanceLightNavigationBars = visible.value || light.value
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (visible.value) controller.show(WindowInsetsCompat.Type.systemBars())
        else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(activity, view) {
        val insets = ViewCompat.getRootWindowInsets(view)
        val statusVisible = insets?.isVisible(WindowInsetsCompat.Type.statusBars()) ?: true
        val navigationVisible = insets?.isVisible(WindowInsetsCompat.Type.navigationBars()) ?: true
        val statusIcons = controller.isAppearanceLightStatusBars
        val navigationIcons = controller.isAppearanceLightNavigationBars
        val behavior = controller.systemBarsBehavior
        val statusColor = window.statusBarColor
        val navigationColor = window.navigationBarColor
        val statusContrast = if (Build.VERSION.SDK_INT >= 29) window.isStatusBarContrastEnforced else false
        val navigationContrast = if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced else false
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) applyBars() }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            controller.systemBarsBehavior = behavior
            controller.isAppearanceLightStatusBars = statusIcons
            controller.isAppearanceLightNavigationBars = navigationIcons
            window.statusBarColor = statusColor
            window.navigationBarColor = navigationColor
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = statusContrast
                window.isNavigationBarContrastEnforced = navigationContrast
            }
            if (statusVisible) controller.show(WindowInsetsCompat.Type.statusBars()) else controller.hide(WindowInsetsCompat.Type.statusBars())
            if (navigationVisible) controller.show(WindowInsetsCompat.Type.navigationBars()) else controller.hide(WindowInsetsCompat.Type.navigationBars())
        }
    }
    SideEffect { applyBars() }
}

@Composable
internal actual fun ReaderDeviceControls(
    keepScreenOn: Boolean,
    volumeKeyPaging: Boolean,
    onVolumePage: (direction: Int) -> Unit,
) {
    val activity = LocalContext.current.findReaderActivity()
    val pageCallback = rememberUpdatedState(onVolumePage)
    DisposableEffect(activity, keepScreenOn, volumeKeyPaging) {
        if (activity == null) return@DisposableEffect onDispose { }

        val host = activity as? ReaderVolumeKeyHost
        val previous = host?.readerVolumePageHandler
        val keepFlag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val wasKeptOn = activity.window.attributes.flags and keepFlag != 0
        fun sync() {
            val resumed = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (wasKeptOn || resumed && keepScreenOn) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            host?.readerVolumePageHandler = if (resumed && volumeKeyPaging) {
                { direction -> pageCallback.value(direction) }
            } else previous
        }

        val observer = LifecycleEventObserver { _, _ -> sync() }
        activity.lifecycle.addObserver(observer)
        sync()
        onDispose {
            activity.lifecycle.removeObserver(observer)
            if (!wasKeptOn) activity.window.clearFlags(keepFlag)
            host?.readerVolumePageHandler = previous
        }
    }
}

private tailrec fun Context.findReaderActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findReaderActivity()
    else -> null
}

/** 可选的音量键翻页回调，宿主负责把按键转换为前后翻页方向。 */
interface ReaderVolumeKeyHost {
    var readerVolumePageHandler: ((Int) -> Unit)?
}
