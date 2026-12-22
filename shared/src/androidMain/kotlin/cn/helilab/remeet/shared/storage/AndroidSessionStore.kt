package cn.helilab.remeet.shared.storage

import android.content.Context
import android.util.Log
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.platform.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * 会议历史持久化：`filesDir/sessions.json`（整表 JSON 数组）。
 * 所有读写串行化（[Mutex] + IO 调度器）；文件损坏时降级为空列表，不影响启动。
 */
class AndroidSessionStore(context: Context) : SessionStore {

    private val appContext: Context = context.applicationContext
    private val file: File = File(appContext.filesDir, FILE_NAME)
    private val mutex = Mutex()

    override suspend fun loadAll(): List<MeetingSession> = mutex.withLock {
        withContext(Dispatchers.IO) { readAll() }
    }

    override suspend fun save(session: MeetingSession) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val sessions = readAll().toMutableList()
                val index = sessions.indexOfFirst { it.id == session.id }
                if (index >= 0) {
                    sessions[index] = session
                } else {
                    sessions.add(session)
                }
                writeAll(sessions)
            }
        }
    }

    override suspend fun delete(sessionId: String) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val sessions = readAll()
                val remaining = sessions.filterNot { it.id == sessionId }
                if (remaining.size != sessions.size) {
                    writeAll(remaining)
                }
            }
        }
    }

    private fun readAll(): List<MeetingSession> {
        return try {
            if (!file.isFile) {
                emptyList()
            } else {
                val text = file.readText(Charsets.UTF_8)
                if (text.isBlank()) {
                    emptyList()
                } else {
                    ReMeetStorageJson.json.decodeFromString(
                        ListSerializer(MeetingSession.serializer()),
                        text,
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "读取会议历史失败，返回空列表", t)
            emptyList()
        }
    }

    private fun writeAll(sessions: List<MeetingSession>) {
        try {
            val dir = file.parentFile ?: appContext.filesDir
            if (!dir.isDirectory) dir.mkdirs()
            val payload = ReMeetStorageJson.json.encodeToString(
                ListSerializer(MeetingSession.serializer()),
                sessions,
            )
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "写入会议历史失败", t)
        }
    }

    private companion object {
        const val TAG = "ReMeetSessions"
        const val FILE_NAME = "sessions.json"
    }
}
