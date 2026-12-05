package dev.composeepub.demo.capture.interactive

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** 只读固定正式包的安装 APK 和签名；不读取其私有数据，不接受外部传入包名。 */
internal object InstalledFormalApk {
    private const val FORMAL_PACKAGE = "dev.composeepub.demo"

    @Suppress("DEPRECATION")
    fun capture(context: Context) {
        val root = CaptureBundle.root(context)
        val snapshot = File(root, "installed-formal-base.apk")
        val record = JSONObject().put("schemaVersion", 1).put("requestedPackageName", FORMAL_PACKAGE)
            .put("observedAtEpochMillis", System.currentTimeMillis())
            .put("scope", "仅固定正式包的 ApplicationInfo.sourceDir 与 PackageManager 当前签名；未读取其他应用或应用数据")
            .put("verification", "APK 摘要来自本次实际读取的已安装 sourceDir 字节；未使用上传 APK 的摘要。快照仍须主代理与预期产物逐字节复验")
        try {
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val info = context.packageManager.getPackageInfo(FORMAL_PACKAGE, flags)
            val app = context.packageManager.getApplicationInfo(FORMAL_PACKAGE, 0)
            val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners.orEmpty() else info.signatures.orEmpty()
            check(signatures.isNotEmpty()) { "系统未返回正式包签名" }
            val certificates = signatures.map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
            }
            record.put("sourceDir", app.sourceDir).put("packageName", info.packageName)
                .put("signingCertificateSha256", JSONArray(certificates))
                .put("versionCode", if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong())
            val digest = MessageDigest.getInstance("SHA-256")
            var count = 0L
            File(app.sourceDir).inputStream().use { input ->
                snapshot.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var length = input.read(buffer)
                    while (length != -1) {
                        count += length
                        check(count <= 256L * 1024 * 1024) { "正式 base APK 大于本测试工具的 256 MiB 快照限制" }
                        digest.update(buffer, 0, length)
                        output.write(buffer, 0, length)
                        length = input.read(buffer)
                    }
                }
            }
            check(count > 0) { "正式 base APK 为空" }
            record.put("status", "available").put("baseApkBytes", count)
                .put("baseApkSha256", digest.digest().joinToString("") { "%02x".format(it) })
                .put("exportedSnapshot", snapshot.name)
        } catch (error: PackageManager.NameNotFoundException) {
            snapshot.delete()
            record.put("status", "unsupported").put("reason", "固定正式包未安装、不可见或被系统隐藏")
                .put("error", error.toString())
        } catch (error: Exception) {
            snapshot.delete()
            record.put("status", "unsupported").put("reason", "固定正式包的安装 APK/签名不可读取，或超出本工具快照限制")
                .put("error", error.stackTraceToString())
        }
        File(root, "installed-formal-apk.json").writeText(record.toString(2) + "\n")
    }
}
