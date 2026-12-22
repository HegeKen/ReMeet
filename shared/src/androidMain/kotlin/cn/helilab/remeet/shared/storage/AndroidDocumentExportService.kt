package cn.helilab.remeet.shared.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import cn.helilab.remeet.shared.platform.DocumentExportService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Android Storage Access Framework 导出实现（Android Developers「文档提供程序」指南）：
 *
 *   1. 用 `Intent.ACTION_CREATE_DOCUMENT` + `EXTRA_TITLE` / MIME 打开系统「另存为」界面；
 *      或者用 `Intent.ACTION_OPEN_DOCUMENT` 选择已有文档进行覆盖（「保存替换」）；
 *   2. 用户在系统 DocumentsUI 中选择保存位置（云盘、下载、SD 卡等）；
 *   3. Activity 通过 ActivityResult 返回 `content://` URI；
 *   4. 本服务用 `ContentResolver.openOutputStream(uri)` 写入文本或复制录音。
 *
 * 与之并存的 `AndroidFileExportService` 依旧负责写入应用外部私有目录并发起系统分享
 * （`ACTION_SEND`）—— 分享路径不删除，用户可在历史详情页的导出对话框里二选一。
 *
 * 线程模型：
 *  - [attachLauncher] 由 Activity 在 `onCreate` 注入（必须运行在主线程）；
 *  - [onActivityResult] 在 Activity 收到结果时调用，内部切到 IO 线程写入；
 *  - 同一时刻只允许一个待处理的保存请求。
 */
class AndroidDocumentExportService(
    context: Context,
    private val scope: CoroutineScope,
) : DocumentExportService {

    private val appContext = context.applicationContext

    private sealed interface Payload {
        class Text(val content: String) : Payload
        class File(val sourcePath: String) : Payload
    }

    private class PendingRequest(
        val payload: Payload,
        val onResult: (Boolean) -> Unit,
    )

    private var pending: PendingRequest? = null

    @Volatile
    private var launcher: ((Intent) -> Unit)? = null

    /** 由 MainActivity 注入 ActivityResultLauncher.launch 的代理。 */
    fun attachLauncher(launch: (Intent) -> Unit) {
        launcher = launch
    }

    fun detachLauncher() {
        launcher = null
    }

    override fun saveText(
        suggestedName: String,
        mimeType: String,
        content: String,
        overwriteExisting: Boolean,
        onResult: (Boolean) -> Unit,
    ): Boolean = launch(suggestedName, mimeType, Payload.Text(content), overwriteExisting, onResult)

    override fun saveFile(
        suggestedName: String,
        mimeType: String,
        sourcePath: String,
        overwriteExisting: Boolean,
        onResult: (Boolean) -> Unit,
    ): Boolean = launch(suggestedName, mimeType, Payload.File(sourcePath), overwriteExisting, onResult)

    private fun launch(
        suggestedName: String,
        mimeType: String,
        payload: Payload,
        overwriteExisting: Boolean,
        onResult: (Boolean) -> Unit,
    ): Boolean {
        val launchActivity = launcher
        if (launchActivity == null) {
            Log.w(TAG, "文档导出不可用：launcher 尚未注入")
            onResult(false)
            return false
        }
        if (pending != null) {
            Log.w(TAG, "已有文档导出请求进行中")
            onResult(false)
            return false
        }
        pending = PendingRequest(payload, onResult)
        // ACTION_CREATE_DOCUMENT 不允许覆盖同名文件：DocumentsUI 会自动生成 “name (1).ext”。
        // 需要替换旧文档时必须用 ACTION_OPEN_DOCUMENT 选择已有 URI，再以截断模式写入。
        val intent = Intent(
            if (overwriteExisting) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT,
        ).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType.ifBlank { "application/octet-stream" }
            if (!overwriteExisting) putExtra(Intent.EXTRA_TITLE, suggestedName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        return try {
            launchActivity(intent)
            true
        } catch (t: Throwable) {
            pending = null
            Log.w(TAG, "无法打开系统文档选择器", t)
            onResult(false)
            false
        }
    }

    /**
     * 由 MainActivity 的 ActivityResult 回调调用；[uri] 为 null 表示用户取消或选择器失败。
     * 写入完成后调用对应回调（回调可能来自 IO 线程）。
     */
    fun onActivityResult(uri: Uri?) {
        val request = pending ?: return
        pending = null
        if (uri == null) {
            request.onResult(false)
            return
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { writeTo(uri, request.payload) }.getOrDefault(false)
            }
            request.onResult(ok)
        }
    }

    private fun writeTo(uri: Uri, payload: Payload): Boolean {
        val output: OutputStream = openTruncating(uri) ?: run {
            Log.w(TAG, "无法打开输出流：$uri")
            return false
        }
        return try {
            output.use { out ->
                when (payload) {
                    is Payload.Text -> out.write(payload.content.toByteArray(Charsets.UTF_8))
                    is Payload.File -> {
                        val source = java.io.File(payload.sourcePath)
                        if (!source.isFile) {
                            Log.w(TAG, "源文件不存在：${payload.sourcePath}")
                            return false
                        }
                        FileInputStream(source).use { input -> copy(input, out) }
                    }
                }
                out.flush()
                true
            }
        } catch (t: Throwable) {
            Log.w(TAG, "写入文档失败：$uri", t)
            false
        }
    }

    /**
     * 优先使用 "wt"（write + truncate）覆盖写入；部分 DocumentProvider 不支持 "wt"，再回退 "w"。
     * 注意：不能只判断 "wt" 的返回值——某些 provider 会直接抛异常，所以这里必须捕获后回退。
     */
    private fun openTruncating(uri: Uri): OutputStream? {
        try {
            appContext.contentResolver.openOutputStream(uri, "wt")?.let { return it }
        } catch (t: Throwable) {
            Log.w(TAG, "以 wt 模式打开输出流失败，尝试 w：$uri", t)
        }
        return try {
            appContext.contentResolver.openOutputStream(uri, "w")
        } catch (t: Throwable) {
            Log.w(TAG, "以 w 模式打开输出流失败：$uri", t)
            null
        }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
    }

    private companion object {
        const val TAG = "ReMeetDocument"
    }
}
