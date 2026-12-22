package cn.helilab.remeet.shared.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import cn.helilab.remeet.shared.platform.FileExportService
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Android 导出服务：把 SRT/VTT/TXT/录音写到应用外部私有目录 `exports/`，
 * 并通过 FileProvider 发起系统分享（ACTION_SEND）。
 *
 * 外部私有目录无需存储权限，ADB 与「文件管理」可见；分享走 content:// URI，
 * 兼容 Android 7+（FileProvider）。
 */
class AndroidFileExportService(context: Context) : FileExportService {

    private val appContext = context.applicationContext
    private val exportDir: File = File(appContext.getExternalFilesDir(null), DIR_EXPORTS)

    override fun exportsDir(): String = exportDir.absolutePath

    override fun writeText(name: String, content: String): String? {
        if (!ensureDir()) return null
        val safe = safeName(name)
        val target = File(exportDir, safe)
        return try {
            FileOutputStream(target, false).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            Log.i(TAG, "文本已导出：${target.absolutePath}")
            target.absolutePath
        } catch (t: Throwable) {
            Log.e(TAG, "导出文本失败：$safe", t)
            null
        }
    }

    override fun copyFile(sourcePath: String, targetName: String): String? {
        if (!ensureDir()) return null
        val source = File(sourcePath)
        if (!source.isFile) {
            Log.w(TAG, "源文件不存在：$sourcePath")
            return null
        }
        val safe = safeName(targetName)
        val target = File(exportDir, safe)
        return try {
            FileInputStream(source).use { input ->
                FileOutputStream(target, false).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }
            Log.i(TAG, "文件已导出：${target.absolutePath}")
            target.absolutePath
        } catch (t: Throwable) {
            Log.e(TAG, "导出文件失败：$safe", t)
            null
        }
    }

    override fun share(path: String, mimeType: String): Boolean {
        val file = File(path)
        if (!file.isFile) {
            Log.w(TAG, "分享失败：文件不存在 $path")
            return false
        }
        return try {
            val uri: Uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "导出文件")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(chooser)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "发起分享失败", t)
            false
        }
    }

    private fun ensureDir(): Boolean {
        if (exportDir.isDirectory) return true
        return exportDir.mkdirs() || exportDir.isDirectory
    }

    private fun safeName(name: String): String =
        name.trim()
            .replace(Regex("[\\r\\n\\t]+"), "_")
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .ifEmpty { "export.bin" }
            .take(120)

    private companion object {
        const val TAG = "ReMeetExport"
        const val DIR_EXPORTS = "exports"
    }
}
