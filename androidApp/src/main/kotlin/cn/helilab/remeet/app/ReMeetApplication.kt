package cn.helilab.remeet.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 应用入口：进程启动时初始化 [AppGraph]（创建进程级 AppController 与平台服务）。
 *
 * 另注册一个仅用于开发诊断的广播接收器：收到 `cn.helilab.remeet.app.DEBUG_RUN_AUDIO`
 * 时读取 `wav_path` 指定的 WAV（16 kHz / 单声道 / PCM16），把 PCM 直接喂给
 * [AppController.debugRunAudio]，用于无麦克风环境下验证
 * ASR → 分段 → 翻译 → 历史保存的完整链路。该入口不出现在 UI 中。
 */
class ReMeetApplication : Application() {

    private val debugScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val debugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_DEBUG_RUN_AUDIO) return
            val path = intent.getStringExtra(EXTRA_WAV_PATH) ?: return
            debugScope.launch {
                runCatching { loadPcm16Mono(File(path)) }
                    .onSuccess { pcm ->
                        Log.i(TAG, "DEBUG_RUN_AUDIO: 载入 ${pcm.size} samples，送入编排器")
                        runCatching { AppGraph.controller.debugRunAudio("诊断音频", pcm) }
                            .onFailure { Log.e(TAG, "DEBUG_RUN_AUDIO 执行失败", it) }
                    }
                    .onFailure { Log.e(TAG, "DEBUG_RUN_AUDIO 读取 WAV 失败: ${it.message}", it) }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        val filter = IntentFilter(ACTION_DEBUG_RUN_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(debugReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(debugReceiver, filter)
        }
    }

    /** 读取 16-bit PCM WAV，跳过 RIFF chunk 头，返回单声道样本。 */
    private suspend fun loadPcm16Mono(file: File): ShortArray = withContext(Dispatchers.IO) {
        val bytes = file.readBytes()
        require(bytes.size > 44) { "WAV 文件过小" }
        require(String(bytes, 0, 4) == "RIFF") { "不是 RIFF WAV" }
        require(String(bytes, 8, 4) == "WAVE") { "不是 WAVE" }

        var offset = 12
        var fmtFound = false
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4)
            val size = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val body = offset + 8
            when (id) {
                "fmt " -> {
                    require(size >= 16) { "fmt chunk 异常" }
                    channels = ByteBuffer.wrap(bytes, body + 2, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                    bitsPerSample = ByteBuffer.wrap(bytes, body + 14, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                    fmtFound = true
                }

                "data" -> {
                    dataOffset = body
                    dataSize = size
                }
            }
            offset = body + size + (size and 1)
        }
        require(fmtFound) { "缺少 fmt chunk" }
        require(channels == 1) { "需要单声道，实际 $channels 声道" }
        require(bitsPerSample == 16) { "需要 16-bit PCM，实际 $bitsPerSample bit" }
        require(dataOffset >= 0 && dataSize > 0) { "缺少 data chunk" }
        val usable = minOf(dataSize, bytes.size - dataOffset)
        val out = ShortArray(usable / 2)
        val bb = ByteBuffer.wrap(bytes, dataOffset, out.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in out.indices) out[i] = bb.short
        out
    }

    private companion object {
        const val TAG = "ReMeetDebug"
        const val ACTION_DEBUG_RUN_AUDIO = "cn.helilab.remeet.app.DEBUG_RUN_AUDIO"
        const val EXTRA_WAV_PATH = "wav_path"
    }
}
