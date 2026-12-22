package cn.helilab.remeet.shared.storage

import android.content.Context
import android.util.Log
import cn.helilab.remeet.shared.domain.AppSettings
import cn.helilab.remeet.shared.platform.SettingsStore
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 存储层共享的 JSON 配置（设置 / 会话存储共用；定义在此文件内避免新增文件）。
 *
 * - `encodeDefaults = true`：默认值全部落盘，后续字段增删更可控；
 * - `ignoreUnknownKeys = true`：旧版本 / 新版本字段互相兼容。
 */
internal object ReMeetStorageJson {
    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = false
    }
}

/**
 * 设置持久化：`filesDir/settings.json`。
 * 读写失败（文件不存在 / 损坏）一律安全降级：读取返回默认 [AppSettings]，写入仅记录日志不崩溃。
 */
class AndroidSettingsStore(context: Context) : SettingsStore {

    private val appContext: Context = context.applicationContext
    private val file: File = File(appContext.filesDir, FILE_NAME)
    private val lock = Any()

    override fun load(): AppSettings {
        synchronized(lock) {
            return try {
                if (!file.isFile) {
                    AppSettings()
                } else {
                    val text = file.readText(Charsets.UTF_8)
                    if (text.isBlank()) {
                        AppSettings()
                    } else {
                        ReMeetStorageJson.json.decodeFromString(AppSettings.serializer(), text)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "读取设置失败，回退为默认设置", t)
                AppSettings()
            }
        }
    }

    override fun save(settings: AppSettings) {
        synchronized(lock) {
            try {
                val dir = file.parentFile ?: appContext.filesDir
                if (!dir.isDirectory) dir.mkdirs()
                val payload = ReMeetStorageJson.json.encodeToString(AppSettings.serializer(), settings)
                // 先写临时文件再 rename，避免写一半损坏正式文件
                val tmp = File(dir, file.name + ".tmp")
                tmp.writeText(payload, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    // 某些文件系统上 rename 不能覆盖已存在文件：退化为覆盖写
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "保存设置失败", t)
            }
        }
    }

    private companion object {
        const val TAG = "ReMeetSettings"
        const val FILE_NAME = "settings.json"
    }
}
