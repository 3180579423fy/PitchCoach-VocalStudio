package com.pitchcoach.data.song

import com.pitchcoach.core.pitch.TimedPitchPoint
import com.pitchcoach.core.separation.SeparationMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Properties
import java.util.UUID

data class ImportedSong(
    val id: String,
    val title: String,
    val durationMs: Long,
    val importedAtMs: Long,
    val originalWavFile: File,
    val vocalsWavFile: File?,
    val accompanimentWavFile: File?,
    val pitchTrackFile: File?,
    val isSeparated: Boolean,
    val separationModeId: String? = null,
    val hasOriginalCache: Boolean = originalWavFile.exists() && originalWavFile.length() > 44L,
    val originalCacheBytes: Long = if (hasOriginalCache) originalWavFile.length() else 0L,
) {
    val separationModeLabel: String?
        get() = if (isSeparated) {
            when (separationModeId) {
                SeparationMode.DUAL_HQ.id -> SeparationMode.DUAL_HQ.shortLabel
                SeparationMode.FAST_VOCAL.id -> SeparationMode.FAST_VOCAL.shortLabel
                else -> "双轨"
            }
        } else {
            null
        }
}

/**
 * Local file-based repository storing imported songs, separated stems (vocals & accompaniment WAVs),
 * and cached vocal pitch timelines under `filesDir/songs/<songId>/`.
 */
class SongLibraryRepository(
    private val rootDir: File,
) {
    private val _songs = MutableStateFlow<List<ImportedSong>>(emptyList())
    val songs: Flow<List<ImportedSong>> = _songs.asStateFlow()

    init {
        rootDir.mkdirs()
        cleanupOrphanTempFiles()
        _songs.value = scanSongs()
    }

    fun createSongWorkspace(): Pair<String, File> {
        val id = UUID.randomUUID().toString()
        val dir = File(rootDir, id).apply { mkdirs() }
        return id to dir
    }

    fun originalWavFile(songId: String): File = File(File(rootDir, songId), "original.wav")
    fun vocalsWavFile(songId: String): File = File(File(rootDir, songId), "vocals.wav")
    fun accompanimentWavFile(songId: String): File = File(File(rootDir, songId), "accompaniment.wav")
    fun vocalPitchFile(songId: String): File = File(File(rootDir, songId), "vocal_pitch.csv")
    fun originalPitchFile(songId: String): File = File(File(rootDir, songId), "original_pitch.csv")
    fun lyricsFile(songId: String): File = File(File(rootDir, songId), "lyrics.lrc")

    suspend fun saveLyrics(songId: String, bytes: ByteArray): File = withContext(Dispatchers.IO) {
        val file = lyricsFile(songId)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        file
    }

    suspend fun saveSongMetadata(
        songId: String,
        title: String,
        durationMs: Long,
        importedAtMs: Long = System.currentTimeMillis(),
        isSeparated: Boolean = false,
        separationModeId: String? = null,
    ): ImportedSong = withContext(Dispatchers.IO) {
        val dir = File(rootDir, songId).apply { mkdirs() }
        val props = Properties().apply {
            setProperty("id", songId)
            setProperty("title", title)
            setProperty("durationMs", durationMs.toString())
            setProperty("importedAtMs", importedAtMs.toString())
            setProperty("isSeparated", isSeparated.toString())
            if (!separationModeId.isNullOrBlank()) {
                setProperty("separationModeId", separationModeId)
            }
        }
        File(dir, META_FILE).outputStream().use { out ->
            props.store(out, "PitchCoach Song Metadata")
        }
        val list = scanSongs()
        _songs.value = list
        list.first { it.id == songId }
    }

    /**
     * Deletes the redundant `original.wav` cache after a song has valid separated vocals &
     * accompaniment WAV files, reclaiming ~40 MB per song while preserving full playback/export.
     * Returns the number of bytes freed.
     */
    suspend fun clearOriginalCache(songId: String): Long = withContext(Dispatchers.IO) {
        val orig = originalWavFile(songId)
        val vocals = vocalsWavFile(songId)
        val accomp = accompanimentWavFile(songId)
        if (!vocals.exists() || vocals.length() <= 44L || !accomp.exists() || accomp.length() <= 44L) {
            return@withContext 0L
        }
        val bytes = if (orig.exists()) orig.length() else 0L
        if (orig.exists() && orig.delete()) {
            _songs.value = scanSongs()
            bytes
        } else {
            0L
        }
    }

    suspend fun savePitchTrack(
        songId: String,
        points: List<TimedPitchPoint>,
        isSeparatedVocal: Boolean,
    ): File = withContext(Dispatchers.IO) {
        val file = if (isSeparatedVocal) vocalPitchFile(songId) else originalPitchFile(songId)
        file.parentFile?.mkdirs()
        file.bufferedWriter().use { writer ->
            writer.appendLine("timeMs,frequencyHz,midi,noteName,rms,db,confidence,isVoiced")
            for (p in points) {
                writer.appendLine(
                    listOf(
                        p.timeMs.toString(),
                        p.frequencyHz?.toString().orEmpty(),
                        p.midi?.toString().orEmpty(),
                        p.noteName.orEmpty(),
                        p.rms.toString(),
                        p.db.toString(),
                        p.confidence.toString(),
                        p.isVoiced.toString(),
                    ).joinToString(",")
                )
            }
        }
        _songs.value = scanSongs()
        file
    }

    suspend fun loadPitchTrack(song: ImportedSong): List<TimedPitchPoint> = withContext(Dispatchers.IO) {
        val file = listOfNotNull(
            vocalPitchFile(song.id).takeIf { it.exists() },
            originalPitchFile(song.id).takeIf { it.exists() },
        ).firstOrNull() ?: return@withContext emptyList()

        val result = ArrayList<TimedPitchPoint>()
        file.useLines { lines ->
            lines.drop(1).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split(",")
                if (parts.size >= 8) {
                    runCatching {
                        result.add(
                            TimedPitchPoint(
                                timeMs = parts[0].toLong(),
                                frequencyHz = parts[1].takeIf { it.isNotBlank() }?.toFloat(),
                                midi = parts[2].takeIf { it.isNotBlank() }?.toFloat(),
                                noteName = parts[3].takeIf { it.isNotBlank() },
                                rms = parts[4].toFloat(),
                                db = parts[5].toFloat(),
                                confidence = parts[6].toFloat(),
                                isVoiced = parts[7].toBoolean(),
                            )
                        )
                    }
                }
            }
        }
        result
    }

    suspend fun deleteSong(songId: String) = withContext(Dispatchers.IO) {
        File(rootDir, songId).deleteRecursively()
        _songs.value = scanSongs()
    }

    fun getSong(songId: String): ImportedSong? = _songs.value.firstOrNull { it.id == songId }

    private fun cleanupOrphanTempFiles() {
        val dirs = rootDir.listFiles { file -> file.isDirectory }.orEmpty()
        for (dir in dirs) {
            dir.listFiles { file -> file.isFile && file.name.endsWith(".tmp") }
                .orEmpty()
                .forEach { it.delete() }
        }
    }

    private fun scanSongs(): List<ImportedSong> {
        val dirs = rootDir.listFiles { file -> file.isDirectory }.orEmpty()
        return dirs.mapNotNull { dir ->
            val metaFile = File(dir, META_FILE)
            val origFile = File(dir, "original.wav")
            val vocals = File(dir, "vocals.wav").takeIf { it.exists() && it.length() > 44L }
            val accomp = File(dir, "accompaniment.wav").takeIf { it.exists() && it.length() > 44L }
            val hasOrig = origFile.exists() && origFile.length() > 44L
            val hasDual = vocals != null && accomp != null
            if (!metaFile.exists() || (!hasOrig && !hasDual)) return@mapNotNull null

            runCatching {
                val props = Properties()
                metaFile.inputStream().use { props.load(it) }
                val id = props.getProperty("id") ?: dir.name
                val title = props.getProperty("title") ?: "未命名歌曲"
                val durationMs = props.getProperty("durationMs")?.toLongOrNull() ?: 0L
                val importedAtMs = props.getProperty("importedAtMs")?.toLongOrNull() ?: metaFile.lastModified()
                val separated = (props.getProperty("isSeparated")?.toBoolean() ?: false) && hasDual
                val modeId = props.getProperty("separationModeId")?.takeIf { it.isNotBlank() }
                val pitchFile = File(dir, "vocal_pitch.csv").takeIf { it.exists() }
                    ?: File(dir, "original_pitch.csv").takeIf { it.exists() }

                ImportedSong(
                    id = id,
                    title = title,
                    durationMs = durationMs,
                    importedAtMs = importedAtMs,
                    originalWavFile = origFile,
                    vocalsWavFile = vocals,
                    accompanimentWavFile = accomp,
                    pitchTrackFile = pitchFile,
                    isSeparated = separated,
                    separationModeId = modeId,
                    hasOriginalCache = hasOrig,
                    originalCacheBytes = if (hasOrig) origFile.length() else 0L,
                )
            }.getOrNull()
        }.sortedByDescending { it.importedAtMs }
    }

    companion object {
        private const val META_FILE = "meta.properties"
    }
}
