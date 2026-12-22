package cn.helilab.remeet.shared.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import cn.helilab.remeet.shared.domain.DeviceProfile
import cn.helilab.remeet.shared.platform.DeviceProfileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 设备档位探测：内存（ActivityManager.MemoryInfo）、低内存标记、平板判定、CPU 核心数与性能核数推断。
 *
 * 性能核推断：读取各 CPU 的 `cpufreq/cpuinfo_max_freq`（回退 `scaling_max_freq`），
 * 以最高频率的 80% 为界，把高频核视为性能核（big.LITTLE 两簇模型）。
 * 任一环节失败均安全回退默认值，绝不抛出。
 */
class AndroidDeviceProfileProvider(context: Context) : DeviceProfileProvider {

    private val appContext: Context = context.applicationContext

    override suspend fun snapshot(): DeviceProfile = withContext(Dispatchers.IO) {
        val memory = readMemoryInfo()
        val isTablet = runCatching {
            appContext.resources.configuration.smallestScreenWidthDp >= TABLET_MIN_SMALLEST_WIDTH_DP
        }.getOrDefault(false)
        val cpuCount = runCatching { Runtime.getRuntime().availableProcessors() }
            .getOrDefault(0)
            .coerceAtLeast(1)
        val performanceCores = estimatePerformanceCores(cpuCount)

        DeviceProfile(
            totalRamMb = memory.totalRamMb,
            availRamMb = memory.availRamMb,
            isLowRamDevice = memory.isLowRamDevice,
            isTablet = isTablet,
            cpuCount = cpuCount,
            performanceCores = performanceCores,
            androidSdk = Build.VERSION.SDK_INT,
        )
    }

    private data class MemorySnapshot(
        val totalRamMb: Int,
        val availRamMb: Int,
        val isLowRamDevice: Boolean,
    )

    private fun readMemoryInfo(): MemorySnapshot {
        return try {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am == null) {
                MemorySnapshot(0, 0, false)
            } else {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                val totalMb = (info.totalMem / BYTES_PER_MB).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                val availMb = (info.availMem / BYTES_PER_MB).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                val lowRam = runCatching { am.isLowRamDevice }.getOrDefault(false)
                MemorySnapshot(totalMb, availMb, lowRam)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "读取内存信息失败", t)
            MemorySnapshot(0, 0, false)
        }
    }

    private fun estimatePerformanceCores(cpuCount: Int): Int {
        val safeCpu = cpuCount.coerceAtLeast(1)
        val fallback = (safeCpu / 2).coerceAtLeast(2).coerceIn(1, safeCpu)
        return try {
            val freqs = (0 until safeCpu).mapNotNull { readMaxFreqKhz(it) }
            if (freqs.isEmpty()) {
                fallback
            } else {
                val maxFreq = freqs.max()
                if (maxFreq <= 0L) {
                    fallback
                } else {
                    // 整数比较：freq >= max * 0.8  <=>  freq * 5 >= max * 4
                    val perf = freqs.count { it * 5L >= maxFreq * 4L }
                    perf.coerceIn(1, safeCpu)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "推断性能核数失败，使用回退值 $fallback", t)
            fallback
        }
    }

    /** 读取单个 CPU 的最大频率（kHz）；离线/不可读返回 null。 */
    private fun readMaxFreqKhz(cpu: Int): Long? {
        val base = "/sys/devices/system/cpu/cpu$cpu/cpufreq"
        val paths = arrayOf(
            "$base/cpuinfo_max_freq",
            "$base/scaling_max_freq",
        )
        for (path in paths) {
            val file = File(path)
            val value: Long? = try {
                if (file.isFile && file.canRead()) file.readText().trim().toLongOrNull() else null
            } catch (t: Throwable) {
                null
            }
            if (value != null && value > 0L) return value
        }
        return null
    }

    private companion object {
        const val TAG = "ReMeetDevice"
        const val TABLET_MIN_SMALLEST_WIDTH_DP = 600
        const val BYTES_PER_MB = 1024L * 1024L
    }
}
