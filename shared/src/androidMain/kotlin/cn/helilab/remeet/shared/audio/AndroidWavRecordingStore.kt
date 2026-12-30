package cn.helilab.remeet.shared.audio

import android.content.Context
import android.util.Log
import cn.helilab.remeet.shared.platform.AudioRecordingStore
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android 会议录音落盘：把采集线程送来的 PCM16 帧写成标准 16 kHz / mono / PCM16 WAV。
 *
 * 目录约定：
 *  - 进行中：`filesDir/recordings/<sessionId>.wav.part`
 *  - 完成后：`filesDir/recordings/<sessionId>.wav`（回填 44 字节 WAV 头）
 *
 * 线程模型：
 *  - [appendPcm] 由采集线程高频调用，只做「加锁 + 写字节 + 计数」，不做耗时计算；
 *  - [start] / [finish] / [discard] 在协程 IO 调度器调用，与采集线程共享同一把锁；
 *  - 文件头在 [finish] 时回填 data/riff 长度，因此未完成文件带 `.part` 后缀。
 */
class AndroidWavRecordingStore(context: Context) : AudioRecordingStore {

    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, DIR_RECORDINGS)
    private val lock = Any()
    private val finishedPaths = ConcurrentHashMap<String, String>()

    @Volatile
    private var currentSessionId: String? = null

    @Volatile
    private var output: FileOutputStream? = null

    @Volatile
    private var partFile: File? = null

    @Volatile
    private var dataBytes: Long = 0L

    override fun start(sessionId: String): Boolean = synchronized(lock) {
        closeCurrentLocked()
        if (!dir.isDirectory && !dir.mkdirs()) {
            Log.e(TAG, "无法创建录音目录：${dir.absolutePath}")
            return false
        }
        val part = File(dir, "$sessionId$PART_SUFFIX")
        return try {
            val out = FileOutputStream(part, false)
            // 先写 44 字节占位头；finish 时按实际数据长度回填
            out.write(WAV_HEADER_PLACEHOLDER)
            out.flush()
            output = out
            partFile = part
            currentSessionId = sessionId
            dataBytes = 0L
            Log.i(TAG, "开始录音落盘：$sessionId -> ${part.absolutePath}")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "创建录音文件失败：$sessionId", t)
            runCatching { part.delete() }
            false
        }
    }

    override fun appendPcm(pcm: ShortArray) {
        if (pcm.isEmpty()) return
        synchronized(lock) {
            val out = output ?: return
            val buffer = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in pcm) buffer.putShort(s)
            try {
                out.write(buffer.array())
                dataBytes += pcm.size * 2L
            } catch (t: Throwable) {
                Log.w(TAG, "写入录音帧失败", t)
            }
        }
    }

    override fun finish(): String? = synchronized(lock) {
        val sessionId = currentSessionId ?: return null
        val out = output
        val part = partFile ?: runCatching { File(dir, "$sessionId$PART_SUFFIX") }.getOrNull()
        if (out == null || part == null) {
            closeCurrentLocked()
            return null
        }
        val target = File(dir, "$sessionId$WAV_SUFFIX")
        val dataLength = dataBytes
        try {
            out.flush()
            runCatching { out.fd.sync() }
            if (dataLength <= 0L) {
                // 没有任何 PCM 数据：丢弃空文件，不生成 WAV
                runCatching { part.delete() }
                return null
            }

            // 回填 WAV 头（RIFF 长度 = 36 + data；data 长度 = 采样字节数）
            val riffLength = 36L + dataLength
            val raf = RandomAccessFile(part, "rw")
            try {
                raf.seek(4L)
                raf.write(intLittleEndian(riffLength.toInt()))
                raf.seek(40L)
                raf.write(intLittleEndian(dataLength.toInt()))
            } finally {
                raf.close()
            }

            if (target.exists()) runCatching { target.delete() }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                runCatching { part.delete() }
            }
            finishedPaths[sessionId] = target.absolutePath
            Log.i(TAG, "录音完成：$sessionId -> ${target.absolutePath}（$dataLength bytes PCM）")
            target.absolutePath
        } catch (t: Throwable) {
            Log.e(TAG, "写入录音头失败：$sessionId", t)
            null
        } finally {
            runCatching { out.close() }
            output = null
            partFile = null
            currentSessionId = null
            dataBytes = 0L
        }
    }

    override fun discard() = synchronized(lock) {
        closeCurrentLocked()
    }

    override fun saveImported(sessionId: String, pcm: ShortArray): String? = synchronized(lock) {
        if (pcm.isEmpty()) return null
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val target = File(dir, "$sessionId$WAV_SUFFIX")
        val temp = File(dir, "$sessionId$WAV_SUFFIX.import")
        try {
            val dataBytes = pcm.size * 2L
            FileOutputStream(temp).use { out ->
                out.write(buildWavHeader(dataBytes))
                val buffer = ByteBuffer.allocate(minOf(pcm.size, 32_768) * 2).order(ByteOrder.LITTLE_ENDIAN)
                var offset = 0
                while (offset < pcm.size) {
                    val count = minOf(pcm.size - offset, 32_768)
                    buffer.clear()
                    for (i in 0 until count) buffer.putShort(pcm[offset + i])
                    out.write(buffer.array(), 0, count * 2)
                    offset += count
                }
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (target.exists()) runCatching { target.delete() }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                runCatching { temp.delete() }
            }
            finishedPaths[sessionId] = target.absolutePath
            Log.i(TAG, "导入录音已写成 WAV：$sessionId（$dataBytes bytes PCM）")
            target.absolutePath
        } catch (t: Throwable) {
            Log.e(TAG, "写入导入录音失败：$sessionId", t)
            runCatching { temp.delete() }
            null
        }
    }

    override fun delete(sessionId: String) {
        synchronized(lock) {
            finishedPaths.remove(sessionId)
            File(dir, "$sessionId$WAV_SUFFIX").let { if (it.exists()) runCatching { it.delete() } }
            File(dir, "$sessionId$WAV_SUFFIX.import").let { if (it.exists()) runCatching { it.delete() } }
            File(dir, "$sessionId$PART_SUFFIX").let { if (it.exists()) runCatching { it.delete() } }
        }
    }

    override fun path(sessionId: String): String? {
        finishedPaths[sessionId]?.let { cached ->
            if (File(cached).isFile) return cached
        }
        val file = File(dir, "$sessionId$WAV_SUFFIX")
        return if (file.isFile) file.absolutePath else null
    }

    override suspend fun forEachPcmChunk(
        sessionId: String,
        chunkSamples: Int,
        onChunk: suspend (ShortArray) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        val path = path(sessionId) ?: return@withContext false
        val file = File(path)
        if (!file.isFile || chunkSamples <= 0) return@withContext false
        try {
            BufferedInputStream(FileInputStream(file)).use { input ->
                // 跳过 44 字节标准 WAV 头（与 buildWavHeader 对应）
                var toSkip = 44L
                while (toSkip > 0L) {
                    val skipped = input.skip(toSkip)
                    if (skipped <= 0L) return@withContext false
                    toSkip -= skipped
                }
                val bytes = ByteArray(chunkSamples * 2)
                var seenAny = false
                while (true) {
                    var total = 0
                    while (total < bytes.size) {
                        val read = input.read(bytes, total, bytes.size - total)
                        if (read < 0) break
                        total += read
                    }
                    if (total < 2) break
                    seenAny = true
                    val samples = total / 2
                    val pcm = ShortArray(samples)
                    var offset = 0
                    for (i in 0 until samples) {
                        val lo = bytes[offset].toInt() and 0xFF
                        val hi = bytes[offset + 1].toInt()
                        pcm[i] = ((hi shl 8) or lo).toShort()
                        offset += 2
                    }
                    onChunk(pcm)
                    if (total < bytes.size) break
                }
                seenAny
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "读取录音 PCM 失败：$sessionId", t)
            false
        }
    }

    /** 调用方必须持有 [lock]。 */
    private fun closeCurrentLocked() {
        runCatching { output?.close() }
        partFile?.let { runCatching { if (it.exists()) it.delete() } }
        output = null
        partFile = null
        currentSessionId = null
        dataBytes = 0L
    }

    private fun intLittleEndian(value: Int): ByteArray =
        byteArrayOf(
            (value and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 24) and 0xFF).toByte(),
        )

    private companion object {
        const val TAG = "ReMeetWav"
        const val DIR_RECORDINGS = "recordings"
        const val WAV_SUFFIX = ".wav"
        const val PART_SUFFIX = ".wav.part"

        /** 44 字节标准 WAV 头（16 kHz / mono / 16-bit PCM），长度字段先占位。 */
        val WAV_HEADER_PLACEHOLDER: ByteArray = buildWavHeader(0L)

        fun buildWavHeader(dataLength: Long): ByteArray {
            val riffLength = 36L + dataLength
            val byteRate = SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8
            val blockAlign = CHANNELS * BITS_PER_SAMPLE / 8
            val out = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray(Charsets.US_ASCII))
            out.putInt(riffLength.toInt())
            out.put("WAVE".toByteArray(Charsets.US_ASCII))
            out.put("fmt ".toByteArray(Charsets.US_ASCII))
            out.putInt(16) // fmt chunk size
            out.putShort(1) // PCM
            out.putShort(CHANNELS.toShort())
            out.putInt(SAMPLE_RATE)
            out.putInt(byteRate)
            out.putShort(blockAlign.toShort())
            out.putShort(BITS_PER_SAMPLE.toShort())
            out.put("data".toByteArray(Charsets.US_ASCII))
            out.putInt(dataLength.toInt())
            return out.array()
        }

        const val SAMPLE_RATE = 16_000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
    }
}
