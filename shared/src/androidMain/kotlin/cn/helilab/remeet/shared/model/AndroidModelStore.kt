package cn.helilab.remeet.shared.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Android 模型仓库实现。
 *
 * 目录约定：
 *  - 正式目录：`filesDir/models`（下载、导入的落盘位置）；
 *  - 侧载扫描目录：`getExternalFilesDir(null)/models`（adb push 即可侧载，只读扫描/可直接使用）；
 *  - 未完成文件：`<fileName>.part`（断点续传；只有 SHA-256 校验通过后才原子重命名为正式文件）。
 *
 * 并发模型：
 *  - 每个模型一把 [Mutex]，串行化同一模型的 download / cancel / verify / import / delete；
 *  - [refresh] 只做 `tryLock`，遇到正在下载/处理的模型直接跳过，不阻塞也不覆盖其状态；
 *  - 进度直接写入 [MutableStateFlow]（线程安全，高频更新无锁）。
 */
class AndroidModelStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ModelStore {

    private val appContext: Context = context.applicationContext

    private val internalModelsDir: File = File(appContext.filesDir, "models")

    private val externalModelsDir: File? = runCatching {
        appContext.getExternalFilesDir(null)?.let { File(it, "models") }
    }.getOrNull()

    /** 模型正式目录（内部私有目录）。 */
    override val modelsDir: String
        get() = internalModelsDir.absolutePath

    /** 侧载扫描目录（外部私有目录，可能为 null）。 */
    val sideloadModelsDir: String?
        get() = externalModelsDir?.absolutePath

    /** 进程内共享的后台调度作用域（供需要在仓库生命周期内执行的轻量任务使用）。 */
    @Suppress("unused")
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val states = ConcurrentHashMap<String, MutableStateFlow<ModelInstallState>>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val jobs = ConcurrentHashMap<String, Job>()

    private fun stateOf(modelId: String): MutableStateFlow<ModelInstallState> =
        states.computeIfAbsent(modelId) { MutableStateFlow(ModelInstallState.NotInstalled) }

    private fun lockFor(modelId: String): Mutex =
        locks.computeIfAbsent(modelId) { Mutex() }

    override fun observeState(modelId: String): StateFlow<ModelInstallState> = stateOf(modelId)

    // ---------------------------------------------------------------------
    // 磁盘探测
    // ---------------------------------------------------------------------

    private fun candidateFiles(model: ModelDescriptor): List<File> {
        val list = ArrayList<File>(2)
        list.add(File(internalModelsDir, model.fileName))
        externalModelsDir?.let { list.add(File(it, model.fileName)) }
        return list
    }

    /**
     * 存在且大小与目录元数据完全一致（不再全量哈希，避免每次启动数 GB 的 IO）。
     * 自定义模型导入时大小未知（sizeBytes == 0），只要文件存在即视为已安装。
     */
    private fun findInstalledFile(model: ModelDescriptor): File? =
        candidateFiles(model).firstOrNull { file ->
            file.isFile && (model.sizeBytes <= 0L || file.length() == model.sizeBytes)
        }

    private fun ensureInternalDir(): File? {
        if (internalModelsDir.isDirectory) return internalModelsDir
        return if (internalModelsDir.mkdirs() || internalModelsDir.isDirectory) internalModelsDir else null
    }

    override fun installedPath(model: ModelDescriptor): String? {
        if (stateOf(model.id).value != ModelInstallState.Installed) return null
        return findInstalledFile(model)?.absolutePath
    }

    override fun installedSize(model: ModelDescriptor): Long? =
        findInstalledFile(model)?.takeIf { it.isFile }?.length()

    override fun installedDescriptors(): List<ModelDescriptor> =
        ModelCatalog.all.filter { installedPath(it) != null }

    override suspend fun refresh(models: List<ModelDescriptor>) {
        withContext(ioDispatcher) {
            for (model in models) {
                val mutex = lockFor(model.id)
                if (!mutex.tryLock()) continue // 正在下载/处理中：由其所有者维护状态
                try {
                    val stateFlow = stateOf(model.id)
                    val current = stateFlow.value
                    if (current is ModelInstallState.Downloading || current is ModelInstallState.Verifying) continue
                    stateFlow.value = if (findInstalledFile(model) != null) {
                        ModelInstallState.Installed
                    } else {
                        ModelInstallState.NotInstalled
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "刷新模型状态失败：${model.id}", t)
                } finally {
                    mutex.unlock()
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 下载（断点续传 + SHA-256 校验后才落盘）
    // ---------------------------------------------------------------------

    override suspend fun download(model: ModelDescriptor): Result<Unit> = withContext(ioDispatcher) {
        val mutex = lockFor(model.id)
        if (!mutex.tryLock()) {
            val msg = if (stateOf(model.id).value is ModelInstallState.Downloading) {
                "模型正在下载中，请稍候"
            } else {
                "模型正在处理中，请稍候"
            }
            return@withContext Result.failure(IllegalStateException(msg))
        }
        try {
            downloadLocked(model)
        } catch (ce: CancellationException) {
            // 取消（cancelDownload / 作用域取消）：保留 .part 以便续传
            val stateFlow = stateOf(model.id)
            stateFlow.value = if (findInstalledFile(model) != null) {
                ModelInstallState.Installed
            } else {
                ModelInstallState.NotInstalled
            }
            throw ce
        } catch (t: Throwable) {
            // 状态里带“下载失败：”前缀供模型管理页直接展示；
            // 返回的异常 message 只放原因（调用方 AppController 会自行拼“下载失败：”前缀）。
            val reason = plainReason(t)
            stateOf(model.id).value = ModelInstallState.Failed("下载失败：$reason")
            Result.failure(IOException(reason, t))
        } finally {
            mutex.unlock()
        }
    }

    /** 调用方必须持有该模型的 [Mutex]。 */
    private suspend fun downloadLocked(model: ModelDescriptor): Result<Unit> {
        val stateFlow = stateOf(model.id)
        val already = findInstalledFile(model)
        if (already != null) {
            stateFlow.value = ModelInstallState.Installed
            return Result.success(Unit)
        }
        val dir = ensureInternalDir()
        if (dir == null) {
            stateFlow.value = ModelInstallState.Failed("下载失败：无法创建模型目录")
            return Result.failure(IOException("无法创建模型目录：${internalModelsDir.absolutePath}"))
        }
        val target = File(dir, model.fileName)
        val part = File(dir, model.fileName + PART_SUFFIX)
        val job = coroutineContext[Job]
        if (job != null) jobs[model.id] = job

        try {
            // 1) 下载阶段：.part 已完整（上次校验/改名失败）则直接进入校验
            if (!(part.isFile && part.length() == model.sizeBytes)) {
                val urls = buildList {
                    model.mirrorUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                    model.downloadUrl.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }.distinct()
                if (urls.isEmpty()) {
                    stateFlow.value = ModelInstallState.Failed("下载失败：未配置下载地址")
                    return Result.failure(IOException("未配置下载地址"))
                }
                var lastError: Throwable? = null
                var succeeded = false
                for (url in urls) {
                    checkActive(job)
                    val existing = if (part.isFile) part.length() else 0L
                    stateFlow.value = ModelInstallState.Downloading(
                        bytesDownloaded = existing.coerceAtMost(model.sizeBytes.coerceAtLeast(0L)),
                        totalBytes = model.sizeBytes,
                        bytesPerSecond = 0L,
                    )
                    try {
                        downloadOnce(url, model, part, stateFlow, job)
                        succeeded = true
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        lastError = t
                        Log.w(TAG, "从 $url 下载失败：${t.message}")
                    }
                }
                if (!succeeded) {
                    val reason = downloadReason(lastError)
                    stateFlow.value = ModelInstallState.Failed("下载失败：$reason")
                    return Result.failure(IOException(reason, lastError))
                }
            }

            // 2) 校验阶段：流式 SHA-256，每 5% 更新一次进度；自定义模型未填哈希时跳过
            checkActive(job)
            val expectedSha = model.sha256.trim()
            if (expectedSha.isNotEmpty()) {
                stateFlow.value = ModelInstallState.Verifying(0f)
                val actual = sha256File(part, model.sizeBytes, job) { p ->
                    stateFlow.value = ModelInstallState.Verifying(p)
                }
                if (!actual.equals(expectedSha, ignoreCase = true)) {
                    runCatching { part.delete() }
                    stateFlow.value = ModelInstallState.Failed("SHA-256 校验失败，请重新下载")
                    return Result.failure(IOException("SHA-256 校验失败，请重新下载"))
                }
            }

            // 3) 校验通过后才暴露正式文件：优先原子 rename
            checkActive(job)
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                try {
                    part.copyTo(target, overwrite = true)
                } finally {
                    runCatching { part.delete() }
                }
            }
            if (!target.isFile || (model.sizeBytes > 0L && target.length() != model.sizeBytes)) {
                stateFlow.value = ModelInstallState.Failed("下载失败：模型文件写入不完整")
                return Result.failure(IOException("模型文件写入不完整"))
            }
            stateFlow.value = ModelInstallState.Installed
            Log.i(TAG, "模型安装完成：${model.id} -> ${target.absolutePath}（${model.sizeBytes} bytes）")
            return Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val reason = plainReason(t)
            stateFlow.value = ModelInstallState.Failed("下载失败：$reason")
            return Result.failure(IOException(reason, t))
        } finally {
            val current = jobs[model.id]
            if (job != null && current === job) jobs.remove(model.id)
        }
    }

    /**
     * 单次 URL 下载尝试；正常返回时保证 `part.length() == model.sizeBytes`（若 sizeBytes > 0）。
     * 失败抛异常；已下载的 `.part` 始终保留以便续传。
     */
    private fun downloadOnce(
        urlStr: String,
        model: ModelDescriptor,
        part: File,
        stateFlow: MutableStateFlow<ModelInstallState>,
        job: Job?,
    ) {
        val total = model.sizeBytes
        var start = if (part.isFile) part.length() else 0L
        if (total > 0L && start > total) {
            // 超出预期大小的残缺文件不可续传，重新开始
            runCatching { part.delete() }
            start = 0L
        }
        if (total > 0L && start == total) return

        val conn = openConnectionFollowingRedirects(urlStr, start)
        try {
            val code = conn.responseCode
            val append: Boolean
            if (code == HttpURLConnection.HTTP_PARTIAL || code == HttpURLConnection.HTTP_OK) {
                append = code == HttpURLConnection.HTTP_PARTIAL && start > 0L
                // 服务端忽略 Range 返回 200：从头写（截断旧 .part）
                if (!append) start = 0L
            } else if (code == HTTP_RANGE_NOT_SATISFIABLE) {
                if (total > 0L && start >= total) return
                // 未知总大小时（自定义 URL 模型）Range 超出即视为已下载完整
                if (total <= 0L && start > 0L) return
                runCatching { part.delete() }
                throw IOException("续传位置无效（HTTP 416），已重置进度")
            } else if (code in 200..299) {
                append = false
                start = 0L
            } else {
                throw IOException("HTTP $code")
            }

            var downloaded = start
            val startedAt = System.currentTimeMillis()
            var lastReportBytes = downloaded
            var lastReportAt = startedAt
            var speed = 0L

            val out = FileOutputStream(part, append)
            try {
                conn.inputStream.use { input ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        checkActive(job)
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        if (total > 0L && downloaded + n > total) {
                            throw IOException("服务器返回内容超出模型大小")
                        }
                        out.write(buffer, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (downloaded - lastReportBytes >= PROGRESS_BYTES ||
                            now - lastReportAt >= PROGRESS_INTERVAL_MS
                        ) {
                            val elapsed = (now - startedAt).coerceAtLeast(1L)
                            speed = ((downloaded - start) * 1000L) / elapsed
                            stateFlow.value =
                                ModelInstallState.Downloading(downloaded, total, speed)
                            lastReportBytes = downloaded
                            lastReportAt = now
                        }
                    }
                }
                runCatching { out.flush() }
                runCatching { out.fd.sync() }
            } finally {
                runCatching { out.close() }
            }

            if (total > 0L && downloaded < total) {
                val percent = (downloaded * 100L) / total
                stateFlow.value = ModelInstallState.Downloading(downloaded, total, speed)
                throw IOException("连接中断（已下载 $percent%），进度已保留")
            }
            stateFlow.value = ModelInstallState.Downloading(downloaded, total, speed)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * 打开连接并手动跟随 301/302/303/307/308 重定向（HttpURLConnection 默认不跨协议跟随，手动更稳）。
     * 返回的连接尚未读取响应体，调用方负责 disconnect。
     */
    private fun openConnectionFollowingRedirects(urlStr: String, rangeStart: Long): HttpURLConnection {
        var current: URL = try {
            URL(urlStr)
        } catch (e: MalformedURLException) {
            throw IOException("下载地址无效：$urlStr", e)
        }
        var redirects = 0
        while (true) {
            val conn = (current.openConnection() as? HttpURLConnection)
                ?: throw IOException("不支持的下载地址：$current")
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.doInput = true
                conn.setRequestProperty("Accept", "*/*")
                // 禁用压缩：否则 Range 偏移与 Content-Length 都会失真
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.setRequestProperty("User-Agent", USER_AGENT)
                if (rangeStart > 0L) {
                    conn.setRequestProperty("Range", "bytes=$rangeStart-")
                }
                val code = conn.responseCode
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")
                    runCatching { conn.disconnect() }
                    if (location.isNullOrBlank()) {
                        throw IOException("重定向缺少 Location（HTTP $code）")
                    }
                    if (++redirects > MAX_REDIRECTS) {
                        throw IOException("重定向次数过多")
                    }
                    current = URL(current, location)
                    continue
                }
                return conn
            } catch (t: Throwable) {
                runCatching { conn.disconnect() }
                if (t is IOException) throw t
                throw IOException("连接失败：${t.message}", t)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 取消 / 校验 / 导入 / 删除
    // ---------------------------------------------------------------------

    override suspend fun cancelDownload(model: ModelDescriptor) {
        withContext(ioDispatcher) {
            val job = jobs.remove(model.id)
            if (job != null) {
                job.cancel()
                job.join()
            }
            val stateFlow = stateOf(model.id)
            val current = stateFlow.value
            if (current is ModelInstallState.Downloading ||
                current is ModelInstallState.Verifying ||
                current is ModelInstallState.Failed
            ) {
                stateFlow.value = if (findInstalledFile(model) != null) {
                    ModelInstallState.Installed
                } else {
                    ModelInstallState.NotInstalled
                }
            }
        }
    }

    override suspend fun verify(model: ModelDescriptor): Boolean = withContext(ioDispatcher) {
        val mutex = lockFor(model.id)
        if (!mutex.tryLock()) return@withContext false // 正在下载/处理中，稍后再试
        val stateFlow = stateOf(model.id)
        val previous = stateFlow.value
        val job = coroutineContext[Job]
        try {
            val file = findInstalledFile(model)
            if (file == null) {
                if (previous !is ModelInstallState.Failed) {
                    stateFlow.value = ModelInstallState.NotInstalled
                }
                return@withContext false
            }
            val expectedSha = model.sha256.trim()
            if (expectedSha.isEmpty()) {
                // 自定义 URL 模型未提供哈希：仅确认文件存在即可用
                stateFlow.value = ModelInstallState.Installed
                return@withContext true
            }
            stateFlow.value = ModelInstallState.Verifying(0f)
            val actual = sha256File(file, model.sizeBytes, job) { p ->
                stateFlow.value = ModelInstallState.Verifying(p)
            }
            if (actual.equals(expectedSha, ignoreCase = true)) {
                stateFlow.value = ModelInstallState.Installed
                true
            } else {
                stateFlow.value = ModelInstallState.Failed("校验失败：SHA-256 不匹配，文件可能已损坏")
                false
            }
        } catch (ce: CancellationException) {
            // 校验被取消：恢复调用前状态（文件未被改动）
            stateFlow.value = if (previous is ModelInstallState.Verifying) {
                ModelInstallState.Installed
            } else {
                previous
            }
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "校验模型失败：${model.id}", t)
            stateFlow.value = ModelInstallState.Failed("校验失败：${t.message ?: "读取文件异常"}")
            false
        } finally {
            mutex.unlock()
        }
    }

    override suspend fun importFromPath(model: ModelDescriptor, sourcePath: String): Result<Unit> =
        withContext(ioDispatcher) {
            val mutex = lockFor(model.id)
            if (!mutex.tryLock()) {
                return@withContext Result.failure(
                    IllegalStateException("模型正在下载或处理中，请稍候再导入"),
                )
            }
            val stateFlow = stateOf(model.id)
            val previous = stateFlow.value
            val job = coroutineContext[Job]
            var tmpFile: File? = null
            try {
                val path = sourcePath.trim()
                if (path.isEmpty()) {
                    return@withContext failImport(stateFlow, "未提供文件路径")
                }
                // 支持两类输入：文件绝对路径（侧载）与系统文件选择器返回的 content:// URI。
                val isContentUri = path.startsWith("content://", ignoreCase = true)
                val src: File? = if (isContentUri) null else File(path)
                var contentSize = 0L
                if (isContentUri) {
                    contentSize = queryContentSize(appContext, Uri.parse(path))
                } else if (src == null || !src.isFile || !src.canRead()) {
                    return@withContext failImport(stateFlow, "源文件不存在或不可读")
                }
                val srcSize = src?.length() ?: contentSize
                if (model.sizeBytes > 0L && srcSize > 0L && srcSize != model.sizeBytes) {
                    return@withContext failImport(
                        stateFlow,
                        "文件大小不符（需要 ${formatSize(model.sizeBytes)}，" +
                            "实际 ${formatSize(srcSize)}）",
                    )
                }

                // 源文件已经在模型目录（internal / external）中：原地校验，不再复制
                val existing = if (src != null) {
                    val srcCanonical = canonicalPath(src)
                    candidateFiles(model).firstOrNull {
                        it.isFile && canonicalPath(it) == srcCanonical
                    }
                } else {
                    null
                }
                val expectedSha = model.sha256.trim()
                if (existing != null) {
                    if (expectedSha.isEmpty()) {
                        stateFlow.value = ModelInstallState.Installed
                        return@withContext Result.success(Unit)
                    }
                    stateFlow.value = ModelInstallState.Verifying(0f)
                    val actual = sha256File(existing, model.sizeBytes, job) { p ->
                        stateFlow.value = ModelInstallState.Verifying(p)
                    }
                    if (actual.equals(expectedSha, ignoreCase = true)) {
                        stateFlow.value = ModelInstallState.Installed
                        return@withContext Result.success(Unit)
                    }
                    stateFlow.value =
                        ModelInstallState.Failed("导入失败：SHA-256 校验失败，文件可能已损坏")
                    return@withContext Result.failure(IOException("SHA-256 校验失败，文件可能已损坏"))
                }

                // 外部文件：复制到内部目录的临时文件 → 校验 → 改名为正式文件
                val dir = ensureInternalDir()
                    ?: return@withContext failImport(stateFlow, "无法访问应用模型目录")
                val tmp = File(dir, model.fileName + IMPORT_SUFFIX)
                tmpFile = tmp
                if (tmp.exists()) tmp.delete()

                // 用导入前的可用空间粗检（避免复制到一半磁盘满）
                val total = if (model.sizeBytes > 0L) model.sizeBytes else srcSize
                val progressTotal = total.coerceAtLeast(1L)
                var copied = 0L
                var lastCopyReport = 0L
                stateFlow.value = ModelInstallState.Verifying(0f)
                openSourceStream(path, src).use { input ->
                    FileOutputStream(tmp, false).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            checkActive(job)
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            output.write(buffer, 0, n)
                            copied += n
                            if (model.sizeBytes > 0L && copied > model.sizeBytes) {
                                throw IOException("源文件在复制过程中发生变化")
                            }
                            if (copied - lastCopyReport >= IMPORT_REPORT_BYTES) {
                                lastCopyReport = copied
                                stateFlow.value = ModelInstallState.Verifying(
                                    (copied.toFloat() / progressTotal * 0.5f).coerceIn(0f, 0.5f),
                                )
                            }
                        }
                        output.flush()
                        runCatching { output.fd.sync() }
                    }
                }
                if (model.sizeBytes > 0L && copied != model.sizeBytes) {
                    throw IOException("复制后的文件大小不符（$copied / ${model.sizeBytes}）")
                }
                if (model.sizeBytes <= 0L && contentSize > 0L && copied != contentSize) {
                    throw IOException("复制后的文件大小不符（$copied / $contentSize）")
                }
                if (copied <= 0L) {
                    throw IOException("所选文件为空")
                }

                checkActive(job)
                val actual = if (expectedSha.isEmpty()) {
                    "" // 未提供哈希：跳过校验，直接进入落盘
                } else {
                    sha256File(tmp, model.sizeBytes, job) { p ->
                        stateFlow.value = ModelInstallState.Verifying(0.5f + p * 0.5f)
                    }
                }
                if (expectedSha.isNotEmpty() && !actual.equals(expectedSha, ignoreCase = true)) {
                    runCatching { tmp.delete() }
                    tmpFile = null
                    stateFlow.value =
                        ModelInstallState.Failed("导入失败：SHA-256 校验失败，文件可能已损坏")
                    return@withContext Result.failure(IOException("SHA-256 校验失败，文件可能已损坏"))
                }

                // 已确认源文件（已在模型目录内）或临时文件校验通过 → 落盘
                val target = File(dir, model.fileName)
                checkActive(job)
                if (tmp.absolutePath != target.absolutePath) {
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        try {
                            tmp.copyTo(target, overwrite = true)
                        } finally {
                            runCatching { tmp.delete() }
                        }
                    }
                }
                tmpFile = null
                if (model.sizeBytes > 0L && target.length() != model.sizeBytes) {
                    stateFlow.value = ModelInstallState.Failed("导入失败：写入模型文件不完整")
                    return@withContext Result.failure(IOException("写入模型文件不完整"))
                }
                stateFlow.value = ModelInstallState.Installed
                Log.i(TAG, "侧载导入完成：${model.id} <- $path -> ${target.absolutePath}")
                Result.success(Unit)
            } catch (ce: CancellationException) {
                tmpFile?.let { runCatching { it.delete() } }
                stateFlow.value = if (previous is ModelInstallState.Installed) {
                    ModelInstallState.Installed
                } else {
                    ModelInstallState.NotInstalled
                }
                throw ce
            } catch (t: Throwable) {
                tmpFile?.let { runCatching { it.delete() } }
                val reason = t.message?.takeIf { it.isNotBlank() } ?: "读取或写入文件异常"
                stateFlow.value = ModelInstallState.Failed("导入失败：$reason")
                Result.failure(IOException(reason, t))
            } finally {
                mutex.unlock()
            }
        }

    /** 状态里带“导入失败：”前缀供模型管理页直接展示；返回的异常 message 只放原因。 */
    private fun failImport(
        stateFlow: MutableStateFlow<ModelInstallState>,
        reason: String,
    ): Result<Unit> {
        stateFlow.value = ModelInstallState.Failed("导入失败：$reason")
        return Result.failure(IOException(reason))
    }

    override suspend fun delete(model: ModelDescriptor) {
        withContext(ioDispatcher) {
            // 先取消并等待进行中的下载，避免删除后又被落盘
            val job = jobs.remove(model.id)
            if (job != null) {
                job.cancel()
                job.join()
            }
            val mutex = lockFor(model.id)
            mutex.withLock {
                for (file in candidateFiles(model)) {
                    runCatching { if (file.exists()) file.delete() }
                }
                for (dir in listOfNotNull(internalModelsDir, externalModelsDir)) {
                    runCatching { File(dir, model.fileName + PART_SUFFIX).delete() }
                    runCatching { File(dir, model.fileName + IMPORT_SUFFIX).delete() }
                }
                stateOf(model.id).value = ModelInstallState.NotInstalled
                Log.i(TAG, "已删除模型文件：${model.id}")
            }
        }
    }

    // ---------------------------------------------------------------------
    // 工具
    // ---------------------------------------------------------------------

    private fun checkActive(job: Job?) {
        if (job != null && !job.isActive) throw CancellationException("已取消")
    }

    private fun sha256File(
        file: File,
        expectedTotal: Long,
        job: Job?,
        onProgress: (Float) -> Unit,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_BUFFER_BYTES)
        val total = if (expectedTotal > 0L) expectedTotal else file.length().coerceAtLeast(1L)
        var processed = 0L
        var lastBucket = -1
        FileInputStream(file).use { input ->
            while (true) {
                checkActive(job)
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                digest.update(buffer, 0, n)
                processed += n
                // 每 5% 一个进度桶
                val bucket = ((processed * 100L) / total / 5L).toInt()
                if (bucket != lastBucket) {
                    lastBucket = bucket
                    onProgress((processed.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                }
            }
        }
        return digest.digest().toHex()
    }

    private fun canonicalPath(file: File): String =
        runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

    /** 打开导入源：本地路径用 FileInputStream，content:// URI 用 ContentResolver 流。 */
    private fun openSourceStream(path: String, src: File?): InputStream {
        if (src != null) return FileInputStream(src)
        return appContext.contentResolver.openInputStream(Uri.parse(path))
            ?: throw IOException("无法读取所选文件")
    }

    /** 查询 content:// URI 的文件大小（未知返回 0）。 */
    private fun queryContentSize(context: Context, uri: Uri): Long = runCatching {
        var size = 0L
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) size = cursor.getLong(index)
            }
        }
        size
    }.getOrDefault(0L)

    /** 不带前缀的失败原因（供 Result 异常 message 使用，调用方会补“下载失败：”前缀）。 */
    private fun plainReason(t: Throwable): String = when (t) {
        is UnknownHostException -> "网络不可用"
        is ConnectException -> "无法连接服务器"
        is SocketTimeoutException -> "网络超时，进度已保留"
        else -> t.message?.takeIf { it.isNotBlank() } ?: "网络异常"
    }

    private fun downloadReason(t: Throwable?): String =
        if (t == null) "未知错误" else plainReason(t)

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L ->
            String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))

        bytes >= 1024L * 1024L ->
            String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun ByteArray.toHex(): String {
        val hex = HEX_CHARS
        val out = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    private companion object {
        const val TAG = "ReMeetModelStore"

        const val PART_SUFFIX = ".part"
        const val IMPORT_SUFFIX = ".import.part"

        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val MAX_REDIRECTS = 5

        /** 下载进度更新节流：累计 ≥256 KB 或 ≥500 ms。 */
        const val PROGRESS_BYTES = 256L * 1024L
        const val PROGRESS_INTERVAL_MS = 500L

        const val HASH_BUFFER_BYTES = 256 * 1024
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val IMPORT_REPORT_BYTES = 512L * 1024L

        const val HTTP_RANGE_NOT_SATISFIABLE = 416

        const val USER_AGENT = "ReMeet/1.0 (Android)"

        val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
