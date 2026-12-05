package dev.composeepub.demo.capture.interactive

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import dev.composeepub.demo.capture.AndroidLayoutCapture
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** 系统真正创建的仪器入口：仅回收 finish 的结果，不接管原测量逻辑。 */
class InteractiveLayoutCapture : AndroidLayoutCapture() {
    override fun onCreate(arguments: Bundle?) {
        CaptureEvidence.begin(targetContext, "system-instrumentation")
        super.onCreate(arguments)
    }

    override fun finish(resultCode: Int, results: Bundle?) {
        CaptureEvidence.finish(targetContext, resultCode, results)
        super.finish(resultCode, results)
    }
}

/** 明确的兼容入口：原 onStart 在工作线程执行，不冒充系统挂载的 Instrumentation。 */
internal class HostedLayoutCapture(private val app: Context) : AndroidLayoutCapture() {
    private var completed = false
    private var code = Activity.RESULT_CANCELED
    private var result: Bundle? = null
    override fun getTargetContext(): Context = app
    override fun getContext(): Context = app
    override fun finish(resultCode: Int, results: Bundle?) {
        completed = true
        code = resultCode
        result = results
    }

    fun runCapture() {
        CaptureEvidence.begin(app, "hosted-original-instrumentation-onStart")
        // 不调用 onCreate/start：未 attach 的原生 Instrumentation.start 依赖系统内部状态。
        // onStart 本体完整复用；其 finally（包括 Locale 恢复）执行完毕后再收集证据。
        try {
            onStart()
            check(completed) { "原 runner 未调用 finish" }
            CaptureEvidence.finish(app, code, result)
        } catch (error: Exception) {
            CaptureEvidence.fail(app, error)
            throw error
        }
    }
}

internal object CaptureEvidence {
    fun clearPreviousResults(context: Context) {
        val root = CaptureBundle.root(context)
        check(File(root, "input-hashes.json").isFile) { "请先导入有效输入 ZIP" }
        CaptureBundle.clearParagraphProbe(context)
        val outputNames = setOf("layout.json", "interactive-result.json", "installed-formal-apk.json", "installed-formal-base.apk")
        root.listFiles().orEmpty().filter { it.name in outputNames || it.name.matches(Regex("s[0-9]+-p[0-9]+\\.png")) }.forEach {
            CaptureBundle.checkedFile(root, it.name)
            check(it.delete()) { "无法清理本隔离包的旧输出" }
        }
    }

    fun begin(context: Context, mode: String) {
        clearPreviousResults(context)
        val root = CaptureBundle.root(context)
        // 身份资产使用原始字节，便于桌面逐字节 SHA 复验。
        context.assets.open("interactive-capture-build.json").use { input -> File(root, "build-identity.json").outputStream().use { input.copyTo(it) } }
        val record = JSONObject().put("schemaVersion", 1).put("status", "running")
            .put("executionMode", mode).put("startedAtEpochMillis", System.currentTimeMillis())
            .put("inputs", JSONObject(File(root, "input-hashes.json").readText()))
            .put("installedPackage", installedPackage(context))
        File(root, "system-start-attempt.json").takeIf { it.isFile }?.let { record.put("systemStartAttempt", JSONObject(it.readText())) }
        write(root, record)
    }

    fun finish(context: Context, code: Int, result: Bundle?) {
        val root = CaptureBundle.root(context)
        val record = JSONObject(File(root, "interactive-result.json").readText())
        record.put("resultCode", code).put("finishedAtEpochMillis", System.currentTimeMillis())
            .put("status", if (code == Activity.RESULT_OK) "runner-finished" else "runner-failed")
            .put("instrumentationStream", result?.getString("stream") ?: "")
            .put("desktopValidation", "尚未执行；导出后运行 collect 复验 JSON、EPUB、完整 spine、PNG 及安装身份")
        write(root, record)
        // 正式 APK 只是附带独立证据，始终在原测量/字形断言之后读取，失败不能改变原结果。
        try {
            InstalledFormalApk.capture(context)
        } catch (error: Exception) {
            android.util.Log.w("InteractiveCapture", "无法保存正式包独立证据", error)
        }
    }

    fun fail(context: Context, error: Throwable) {
        val root = CaptureBundle.root(context)
        val file = File(root, "interactive-result.json")
        val record = if (file.isFile) JSONObject(file.readText()) else JSONObject().put("schemaVersion", 1)
        record.put("status", "bridge-failed").put("resultCode", Activity.RESULT_CANCELED)
            .put("instrumentationStream", error.stackTraceToString())
        write(root, record)
    }

    private fun write(root: File, record: JSONObject) {
        File(root, "interactive-result.json").writeText(record.toString(2) + "\n")
    }

    @Suppress("DEPRECATION")
    private fun installedPackage(context: Context): JSONObject {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = context.packageManager.getPackageInfo(context.packageName, flags)
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners.orEmpty() else info.signatures.orEmpty()
        check(signatures.isNotEmpty()) { "无法读取本隔离包实际安装签名" }
        val certs = signatures.map { signature -> MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) } }
        val app = context.applicationInfo
        val splits = app.splitSourceDirs.orEmpty().map { path -> JSONObject().put("path", path).put("sha256", CaptureBundle.digest(File(path))) }
        return JSONObject().put("packageName", context.packageName).put("uid", app.uid)
            .put("baseApkPath", app.sourceDir).put("baseApkSha256", CaptureBundle.digest(File(app.sourceDir)))
            .put("signingCertificateSha256", JSONArray(certs)).put("splitApks", JSONArray(splits))
            .put("verification", "应用实际读取当前安装路径的 APK 字节和 PackageManager 签名；须桌面与 artifact.json 对比")
    }
}
