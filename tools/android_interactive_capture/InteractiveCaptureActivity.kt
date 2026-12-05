package dev.composeepub.demo.capture.interactive

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private object CaptureWork {
    val busy = AtomicBoolean(false)
    val executor = Executors.newSingleThreadExecutor()
}

/** 仅标准原生控件和 SAF；没有 shell、存储权限申请或外部应用控制。 */
class InteractiveCaptureActivity : Activity() {
    private lateinit var status: TextView
    private val buttons = mutableListOf<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        status = TextView(this).apply { setTextIsSelectable(true); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        button(column, "1. 选择输入 ZIP") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
            }, 1)
        }
        button(column, "2. 尝试系统 Instrumentation") { startSystemRunner() }
        button(column, "2. 运行原采集器（托管兼容模式）") {
            work("原 onStart 正在工作线程采集；请保持本页面前台。") {
                HostedLayoutCapture(applicationContext).runCapture()
                "原采集器已结束，请导出并在桌面复验。\n${diskStatus()}"
            }
        }
        button(column, "3. 导出结果 ZIP") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE, "epub-capture-${System.currentTimeMillis()}.zip")
            }, 2)
        }
        button(column, "刷新状态") { refresh() }
        // 操作按钮先于可增长的证据文本，便于无障碍树持续定位固定标签。
        column.addView(status)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.WHITE)
            setOnApplyWindowInsetsListener { view, insets -> consumeSystemInsets(view, insets) }
            addView(column)
        }
        setContentView(scroll)
        prepareSystemBars()
        scroll.requestApplyInsets()
        refresh()
    }

    @Suppress("DEPRECATION")
    private fun prepareSystemBars() {
        // 只调整本工具窗口；API 35+ 的透明状态栏由浅色根背景承接。
        window.statusBarColor = Color.WHITE
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.setSystemBarsAppearance(
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
            )
        } else {
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    @Suppress("DEPRECATION")
    private fun consumeSystemInsets(view: View, insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= 30) {
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            return WindowInsets.CONSUMED
        }
        val cutout = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
        view.setPadding(
            maxOf(insets.systemWindowInsetLeft, cutout?.safeInsetLeft ?: 0),
            maxOf(insets.systemWindowInsetTop, cutout?.safeInsetTop ?: 0),
            maxOf(insets.systemWindowInsetRight, cutout?.safeInsetRight ?: 0),
            maxOf(insets.systemWindowInsetBottom, cutout?.safeInsetBottom ?: 0),
        )
        val consumed = insets.consumeSystemWindowInsets()
        return if (Build.VERSION.SDK_INT >= 28) consumed.consumeDisplayCutout() else consumed
    }

    private fun button(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply { text = label; contentDescription = label; setOnClickListener { action() } }
        buttons.add(button)
        parent.addView(button)
    }

    private fun refresh() {
        status.text = "EPUB 隔离交互采集\n$packageName\n\n量产系统通常拒绝应用自行启动系统 Instrumentation。托管兼容模式完整执行原 onStart 和探针，但不等同系统仪器运行。\n请先导入六文件 ZIP，运行后导出，最后桌面 collect 复验。\n\n${diskStatus()}"
        buttons.forEach { it.isEnabled = !CaptureWork.busy.get() }
    }

    private fun diskStatus(): String {
        val root = CaptureBundle.root(this)
        val record = File(root, "interactive-result.json")
        val attempt = File(root, "system-start-attempt.json")
        return when {
            record.isFile -> record.readText()
            attempt.isFile -> attempt.readText()
            File(root, "input-hashes.json").isFile -> "输入已导入，尚未运行。"
            else -> "尚未导入输入。"
        }
    }

    private fun startSystemRunner() {
        val root = CaptureBundle.root(this)
        if (!File(root, "input-hashes.json").isFile) { status.text = "请先导入有效输入 ZIP"; return }
        if (!CaptureWork.busy.compareAndSet(false, true)) return
        buttons.forEach { it.isEnabled = false }
        val record = JSONObject().put("api", "Context.startInstrumentation").put("requestedAtEpochMillis", System.currentTimeMillis())
        val file = File(root, "system-start-attempt.json")
        try {
            CaptureEvidence.clearPreviousResults(this)
            file.writeText(record.put("status", "requested").toString(2))
            val accepted = startInstrumentation(ComponentName(this, InteractiveLayoutCapture::class.java), null, Bundle())
            record.put("status", if (accepted) "accepted-awaiting-system-runner" else "rejected-false")
            file.writeText(record.toString(2))
            status.text = if (accepted) "系统已接受请求；应用可能退出。结束后重新打开本隔离包，刷新并导出。" else "系统返回 false，请查看状态或显式使用托管兼容模式。"
            if (!accepted) {
                CaptureWork.busy.set(false)
                buttons.forEach { it.isEnabled = true }
            }
        } catch (error: Exception) {
            record.put("status", "rejected-exception").put("exception", error.stackTraceToString())
            file.writeText(record.toString(2))
            CaptureWork.busy.set(false)
            buttons.forEach { it.isEnabled = true }
            status.text = "系统 Instrumentation 启动被拒绝；可显式使用托管兼容模式。\n$record"
        }
    }

    @Deprecated("此测试工具使用平台 SAF 结果回调，避免增加依赖")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            1 -> work("正在检查并导入 ZIP……") {
                contentResolver.openInputStream(uri).use { CaptureBundle.importInput(applicationContext, requireNotNull(it)) }
                "输入已导入并校验，可开始运行。"
            }
            2 -> work("正在导出布局、PNG 和原始探针/安装身份……") {
                contentResolver.openOutputStream(uri, "w").use { CaptureBundle.export(applicationContext, requireNotNull(it)) }
                "ZIP 已写入所选文档。请在桌面运行 collect；此处未宣称全部验收通过。"
            }
        }
    }

    private fun work(message: String, operation: () -> String) {
        if (!CaptureWork.busy.compareAndSet(false, true)) return
        buttons.forEach { it.isEnabled = false }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = message
        CaptureWork.executor.execute {
            val result = try { operation() } catch (error: Exception) { "操作失败：${error.stackTraceToString()}" }
            CaptureWork.busy.set(false)
            runOnUiThread {
                if (!isDestroyed) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    buttons.forEach { it.isEnabled = true }
                    status.text = result
                }
            }
        }
    }
}
