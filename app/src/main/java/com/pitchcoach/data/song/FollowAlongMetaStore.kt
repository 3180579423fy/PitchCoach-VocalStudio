package com.pitchcoach.data.song

import java.io.File
import java.util.Properties

data class FollowAlongTakeMeta(
    val sessionId: String,
    val songId: String,
    val songTitle: String,
    val startOffsetMs: Long,
    val latencyOffsetMs: Int,
    val semitoneShift: Int,
    val playbackSpeed: Float,
    val score: Int,
)

/**
 * Stores sidecar metadata linking a recorded follow-along practice session back to its song
 * and accompaniment track so History can offer synchronized "Vocals + Accompaniment" combined replay.
 */
class FollowAlongMetaStore(
    private val sessionsDir: File,
) {
    fun save(meta: FollowAlongTakeMeta) {
        sessionsDir.mkdirs()
        val props = Properties().apply {
            setProperty("sessionId", meta.sessionId)
            setProperty("songId", meta.songId)
            setProperty("songTitle", meta.songTitle)
            setProperty("startOffsetMs", meta.startOffsetMs.toString())
            setProperty("latencyOffsetMs", meta.latencyOffsetMs.toString())
            setProperty("semitoneShift", meta.semitoneShift.toString())
            setProperty("playbackSpeed", meta.playbackSpeed.toString())
            setProperty("score", meta.score.toString())
        }
        metaFile(meta.sessionId).outputStream().use { props.store(it, "FollowAlong Take Metadata") }
    }

    fun load(sessionId: String): FollowAlongTakeMeta? {
        val file = metaFile(sessionId)
        if (!file.exists()) return null
        return runCatching {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            FollowAlongTakeMeta(
                sessionId = props.getProperty("sessionId") ?: sessionId,
                songId = props.getProperty("songId") ?: return null,
                songTitle = props.getProperty("songTitle") ?: "",
                startOffsetMs = props.getProperty("startOffsetMs")?.toLongOrNull() ?: 0L,
                latencyOffsetMs = props.getProperty("latencyOffsetMs")?.toIntOrNull() ?: 0,
                semitoneShift = props.getProperty("semitoneShift")?.toIntOrNull() ?: 0,
                playbackSpeed = props.getProperty("playbackSpeed")?.toFloatOrNull() ?: 1.0f,
                score = props.getProperty("score")?.toIntOrNull() ?: 0,
            )
        }.getOrNull()
    }

    fun delete(sessionId: String) {
        metaFile(sessionId).delete()
    }

    private fun metaFile(sessionId: String): File = File(sessionsDir, "$sessionId.follow.properties")
}
