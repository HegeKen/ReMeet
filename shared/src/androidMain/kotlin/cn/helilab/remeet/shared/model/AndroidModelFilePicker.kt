package cn.helilab.remeet.shared.model

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import cn.helilab.remeet.shared.platform.ModelFilePicker
import cn.helilab.remeet.shared.platform.PickedModelFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android 本地 GGUF 模型文件选择（Storage Access Framework）。
 *
 * `ACTION_OPEN_DOCUMENT` 打开系统文档选择器，用户可挑选任意 `.gguf` 文件；
 * 返回 `content://` URI 与文件展示名，交给 [AndroidModelStore.importFromPath]
 * 以流式方式复制到应用模型目录（无需先落到缓存，避免双倍磁盘占用）。
 */
class AndroidModelFilePicker(
    context: Context,
    private val scope: CoroutineScope,
) : ModelFilePicker {

    private val appContext = context.applicationContext

    private var pendingCallback: ((PickedModelFile?) -> Unit)? = null

    @Volatile
    private var launcher: ((Intent) -> Unit)? = null

    fun attachLauncher(launch: (Intent) -> Unit) {
        launcher = launch
    }

    fun detachLauncher() {
        launcher = null
    }

    override fun pickGguf(onPicked: (PickedModelFile?) -> Unit): Boolean {
        val launchActivity = launcher
        if (launchActivity == null) {
            Log.w(TAG, "本地模型导入不可用：launcher 尚未注入")
            onPicked(null)
            return false
        }
        if (pendingCallback != null) {
            Log.w(TAG, "已有模型选择请求进行中")
            onPicked(null)
            return false
        }
        pendingCallback = onPicked
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // GGUF 没有标准 MIME：用 */* 列出所有文件，由业务层校验 .gguf 后缀。
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            launchActivity(intent)
            true
        } catch (t: Throwable) {
            pendingCallback = null
            Log.w(TAG, "无法打开系统文件选择器", t)
            onPicked(null)
            false
        }
    }

    /** 由 MainActivity 的 ActivityResult 回调调用；uri 为 null 表示用户取消。 */
    fun onActivityResult(uri: Uri?) {
        val callback = pendingCallback ?: return
        pendingCallback = null
        if (uri == null) {
            callback(null)
            return
        }
        scope.launch {
            val picked = withContext(Dispatchers.IO) {
                runCatching { queryPicked(appContext, uri) }
                    .onFailure { Log.w(TAG, "读取所选模型文件信息失败", it) }
                    .getOrNull()
            }
            callback(picked)
        }
    }

    private fun queryPicked(context: Context, uri: Uri): PickedModelFile? {
        var name: String? = null
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) name = cursor.getString(index)
            }
        }
        val displayName = name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "model.gguf"
        return PickedModelFile(displayName = displayName, uri = uri.toString())
    }

    private companion object {
        const val TAG = "ReMeetModelPick"
    }
}
