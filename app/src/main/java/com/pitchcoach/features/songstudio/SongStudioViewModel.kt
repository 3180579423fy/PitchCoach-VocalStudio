package com.pitchcoach.features.songstudio

import android.Manifest
import android.content.Context
import android.net.Uri
import androidx.annotation.RequiresPermission
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.pitchcoach.core.audio.AdaptiveNoiseGate
import com.pitchcoach.core.audio.AudioExportMode
import com.pitchcoach.core.audio.AudioExporter
import com.pitchcoach.core.audio.AudioFileDecoder
import com.pitchcoach.core.audio.AudioRecordAudioRecorder
import com.pitchcoach.core.audio.AudioRecorder
import com.pitchcoach.core.audio.DualTrackAudioMixer
import com.pitchcoach.core.audio.MicSignalConditioner
import com.pitchcoach.core.audio.SilenceDetector
import com.pitchcoach.core.audio.VocalBandpassFilter
import com.pitchcoach.core.audio.VolumeAnalyzer
import com.pitchcoach.core.lyrics.LrcParser
import com.pitchcoach.core.music.NoteMapper
import com.pitchcoach.core.pitch.FollowAlongScorer
import com.pitchcoach.core.pitch.HybridPitchDetector
import com.pitchcoach.core.pitch.MpmPitchDetector
import com.pitchcoach.core.pitch.PitchAnalyzer
import com.pitchcoach.core.pitch.PitchIssueSpot
import com.pitchcoach.core.pitch.PitchIssueSpotter
import com.pitchcoach.core.pitch.PitchMatchStatus
import com.pitchcoach.core.pitch.PitchSmoother
import com.pitchcoach.core.pitch.TimedFollowFeedback
import com.pitchcoach.core.pitch.TimedPitchPoint
import com.pitchcoach.core.pitch.TrackPitchExtractor
import com.pitchcoach.core.pitch.WindowedPitchDetector
import com.pitchcoach.core.pitch.YinPitchDetector
import com.pitchcoach.core.separation.SeparationForegroundService
import com.pitchcoach.core.separation.SeparationMode
import com.pitchcoach.core.separation.UvrVocalSeparator
import com.pitchcoach.core.session.PitchFrameSnapshot
import com.pitchcoach.data.repository.PracticeSessionRepository
import com.pitchcoach.data.song.FollowAlongMetaStore
import com.pitchcoach.data.song.FollowAlongTakeMeta
import com.pitchcoach.data.song.ImportedSong
import com.pitchcoach.data.song.MicCalibrationConfig
import com.pitchcoach.data.song.MicCalibrationStore
import com.pitchcoach.data.song.MicSensitivityPreset
import com.pitchcoach.data.song.SongLibraryRepository
import com.pitchcoach.data.song.VocalRangeStore
import com.pitchcoach.design.components.LiveUserPitchPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.pow
import kotlin.math.roundToInt

class SongStudioViewModel(
    private val appContext: Context,
    private val songRepository: SongLibraryRepository,
    private val separator: UvrVocalSeparator,
    private val sessionRepository: PracticeSessionRepository,
    private val followAlongMetaStore: FollowAlongMetaStore,
    private val vocalRangeStore: VocalRangeStore,
    private val micCalibrationStore: MicCalibrationStore? = null,
    private val audioRecorder: AudioRecorder = AudioRecordAudioRecorder(),
) : ViewModel() {

    private val mixer = DualTrackAudioMixer(viewModelScope, context = appContext)
    private val micConditioner = MicSignalConditioner(sampleRate = AudioRecordAudioRecorder.DEFAULT_SAMPLE_RATE)
    private val vocalBandpass = VocalBandpassFilter(sampleRate = AudioRecordAudioRecorder.DEFAULT_SAMPLE_RATE)
    private val followAlongNoiseGate = AdaptiveNoiseGate(micCalibrationStore?.config?.value ?: MicCalibrationConfig())
    private val vocalAnalyzer = PitchAnalyzer.forVocal(followAlongNoiseGate)

    private val _uiState = MutableStateFlow(
        SongStudioUiState(micConfig = micCalibrationStore?.config?.value ?: MicCalibrationConfig())
    )
    val uiState: StateFlow<SongStudioUiState> = _uiState.asStateFlow()

    private var separationJob: Job? = null
    private var analysisJob: Job? = null
    private var practiceJob: Job? = null
    private var activePracticeSessionId: String? = null
    private var practiceStartSongMs: Long = 0L
    private val timedFeedbackBuffer = mutableListOf<TimedFollowFeedback>()
    private val pendingSnapshots = mutableListOf<PitchFrameSnapshot>()

    init {
        viewModelScope.launch {
            songRepository.songs.collect { list ->
                val currentId = _uiState.value.selectedSong?.id
                val updatedSelected = list.firstOrNull { it.id == currentId } ?: list.firstOrNull()
                val selectionChanged = updatedSelected?.id != currentId
                _uiState.update { it.copy(songs = list, selectedSong = updatedSelected) }
                if (selectionChanged && updatedSelected != null) {
                    loadSongIntoStudio(updatedSelected)
                } else if (updatedSelected == null) {
                    mixer.stop()
                    _uiState.update {
                        it.copy(
                            referencePitchPoints = emptyList(),
                            lyrics = emptyList(),
                            currentLyricText = null,
                            nextLyricText = null,
                            durationMs = 0L,
                            positionMs = 0L,
                        )
                    }
                }
            }
        }

        viewModelScope.launch {
            mixer.isPlaying.collect { playing ->
                _uiState.update { it.copy(isPlaying = playing) }
            }
        }

        viewModelScope.launch {
            mixer.positionMs.collect { posMs ->
                val state = _uiState.value
                val refPoint = TrackPitchExtractor.findAtTime(state.referencePitchPoints, posMs)
                val shift = state.semitoneShift
                val shiftedMidi = refPoint?.takeIf { it.isVoiced }?.midi?.let { it + shift }
                val refNote = shiftedMidi?.roundToInt()?.let { NoteMapper.noteNameWithOctave(it) } ?: "--"
                val refFreq = refPoint?.takeIf { it.isVoiced }?.frequencyHz?.let { hz ->
                    val shiftedHz = hz * 2.0.pow(shift / 12.0).toFloat()
                    "%.1f Hz".format(shiftedHz)
                } ?: "-- Hz"
                val refDbVal = refPoint?.db ?: VocalBandpassFilter.MIN_DB
                val refDbText = if (refPoint != null) "%.0f dB".format(refDbVal) else "-- dB"
                val refPercent = if (refPoint != null) VocalBandpassFilter.dbToMeterPercent(refDbVal) else 0

                val (currLyric, nextLyric) = LrcParser.findCurrentAndNext(state.lyrics, posMs)

                _uiState.update {
                    it.copy(
                        positionMs = posMs,
                        currentRefNoteLabel = refNote,
                        currentRefFreqText = refFreq,
                        currentRefDbText = refDbText,
                        currentRefLoudnessPercent = refPercent,
                        currentLyricText = currLyric?.text,
                        nextLyricText = nextLyric?.text,
                    )
                }
            }
        }

        viewModelScope.launch {
            mixer.durationMs.collect { dur ->
                _uiState.update { it.copy(durationMs = dur) }
            }
        }

        mixer.setOnTrackCompleted {
            if (_uiState.value.isPracticing) {
                viewModelScope.launch {
                    stopFollowAlongPractice()
                }
            }
        }

        micCalibrationStore?.let { store ->
            viewModelScope.launch {
                store.config.collect { cfg ->
                    followAlongNoiseGate.updateConfig(cfg)
                    _uiState.update { it.copy(micConfig = cfg) }
                }
            }
        }
    }

    fun importAudioUri(uri: Uri) {
        if (_uiState.value.isImporting) return
        viewModelScope.launch {
            stopFollowAlongPractice()
            mixer.stop()
            _uiState.update {
                it.copy(
                    isImporting = true,
                    importProgress = 0.05f,
                    statusBanner = "正在解码并导入本地音乐…",
                )
            }
            val (songId, _) = songRepository.createSongWorkspace()
            try {
                val decoded = AudioFileDecoder.decodeToStereo44kWav(
                    context = appContext,
                    uri = uri,
                    outputWavFile = songRepository.originalWavFile(songId),
                    onProgress = { p -> _uiState.update { it.copy(importProgress = p) } },
                )
                val cleanTitle = decoded.displayName.substringBeforeLast('.')
                val savedSong = songRepository.saveSongMetadata(
                    songId = songId,
                    title = cleanTitle,
                    durationMs = decoded.durationMs,
                    isSeparated = false,
                )
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        importProgress = 1f,
                        selectedSong = savedSong,
                        statusBanner = "已导入「$cleanTitle」，可点击「开始分离」离线提取人声与伴奏",
                    )
                }
                loadSongIntoStudio(savedSong)
                analyzeCurrentSongPitch(savedSong, preferVocals = false)
            } catch (e: CancellationException) {
                songRepository.deleteSong(songId)
                throw e
            } catch (t: Throwable) {
                songRepository.deleteSong(songId)
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        statusBanner = "导入失败：${t.message ?: "不支持的音频格式"}",
                    )
                }
            }
        }
    }

    fun importLyricsUri(uri: Uri) {
        val song = _uiState.value.selectedSong ?: return
        viewModelScope.launch {
            try {
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取歌词文件")
                val parsed = LrcParser.parseBytes(bytes)
                if (parsed.isEmpty()) {
                    _uiState.update { it.copy(statusBanner = "未在文件中识别到标准 [mm:ss] 时间轴歌词") }
                    return@launch
                }
                songRepository.saveLyrics(song.id, bytes)
                _uiState.update {
                    it.copy(
                        lyrics = parsed,
                        statusBanner = "已导入 ${parsed.size} 句同步歌词",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update { it.copy(statusBanner = "歌词导入失败：${t.message ?: "文件不可读"}") }
            }
        }
    }

    fun selectSong(song: ImportedSong) {
        if (_uiState.value.selectedSong?.id == song.id) return
        viewModelScope.launch {
            stopFollowAlongPractice()
            _uiState.update {
                it.copy(
                    selectedSong = song,
                    lastScoreSummary = null,
                    worstIssueSpots = emptyList(),
                    liveUserPitchPoints = emptyList(),
                    semitoneShift = 0,
                    playbackSpeed = 1.0f,
                    loopStartMs = null,
                    loopEndMs = null,
                )
            }
            mixer.setTempoAndPitch(1.0f, 0)
            loadSongIntoStudio(song)
        }
    }

    fun deleteSong(songId: String) {
        viewModelScope.launch {
            if (_uiState.value.separatingSongId == songId) {
                val job = separationJob
                separationJob = null
                job?.cancelAndJoin()
                SeparationForegroundService.stop(appContext)
            }
            if (_uiState.value.selectedSong?.id == songId) {
                stopFollowAlongPractice()
                mixer.stop()
            }
            songRepository.deleteSong(songId)
        }
    }

    fun setSeparationMode(mode: SeparationMode) {
        if (_uiState.value.isSeparating) return
        _uiState.update { it.copy(separationMode = mode) }
    }

    fun setHardwareAcceleration(enabled: Boolean) {
        if (_uiState.value.isSeparating) return
        _uiState.update { it.copy(useHardwareAcceleration = enabled) }
    }

    fun clearOriginalCache(songId: String) {
        if (_uiState.value.isSeparating && _uiState.value.separatingSongId == songId) {
            _uiState.update { it.copy(statusBanner = "正在分离该歌曲，请等待分离完成后再清理缓存") }
            return
        }
        viewModelScope.launch {
            val freedBytes = songRepository.clearOriginalCache(songId)
            if (freedBytes > 0L) {
                val mb = freedBytes / (1024.0 * 1024.0)
                _uiState.update {
                    it.copy(statusBanner = "已清理原曲缓存，释放 %.1f MB 存储空间（不影响双轨播放与导出）".format(mb))
                }
            }
        }
    }

    fun startVocalSeparation() {
        val song = _uiState.value.selectedSong ?: return
        if (_uiState.value.isSeparating) return
        if (!song.hasOriginalCache || !song.originalWavFile.exists()) {
            _uiState.update {
                it.copy(statusBanner = "原曲缓存已清理，如需重新分离请重新导入该歌曲")
            }
            return
        }

        val mode = _uiState.value.separationMode
        val useNnapi = _uiState.value.useHardwareAcceleration
        separationJob = viewModelScope.launch {
            stopFollowAlongPractice()
            mixer.stop()
            _uiState.update {
                it.copy(
                    isSeparating = true,
                    separatingSongId = song.id,
                    separatingSongTitle = song.title,
                    separationProgress = 0.02f,
                    separationStatusText = "准备${mode.shortLabel}离线引擎…",
                    statusBanner = null,
                )
            }
            SeparationForegroundService.startOrUpdate(
                context = appContext,
                title = "正在离线分离（${mode.shortLabel}）：${song.title}",
                text = "准备 UVR MDX-Net 64位引擎…",
                progressPercent = 2,
            )
            try {
                val result = separator.separate(
                    inputWavFile = song.originalWavFile,
                    vocalsOutputFile = songRepository.vocalsWavFile(song.id),
                    accompanimentOutputFile = songRepository.accompanimentWavFile(song.id),
                    mode = mode,
                    useHardwareAcceleration = useNnapi,
                    onProgress = { progress, status ->
                        val pct = (progress * 100f).roundToInt()
                        SeparationForegroundService.startOrUpdate(
                            context = appContext,
                            title = "正在离线分离（${mode.shortLabel}）：${song.title}",
                            text = status,
                            progressPercent = pct,
                        )
                        _uiState.update {
                            it.copy(
                                separationProgress = progress,
                                separationStatusText = status,
                            )
                        }
                    },
                )
                val updated = songRepository.saveSongMetadata(
                    songId = song.id,
                    title = song.title,
                    durationMs = song.durationMs,
                    importedAtMs = song.importedAtMs,
                    isSeparated = true,
                    separationModeId = mode.id,
                )
                val stillSelected = _uiState.value.selectedSong?.id == song.id
                val fallbackNote = if (result.fellBackToCpu) "（NNAPI 不兼容已自动切换 CPU）" else ""
                val elapsedSec = (result.elapsedMs / 1000L).coerceAtLeast(1L)
                _uiState.update {
                    it.copy(
                        selectedSong = if (stillSelected) updated else it.selectedSong,
                        isSeparating = false,
                        separatingSongId = null,
                        separatingSongTitle = null,
                        separationProgress = 1f,
                        separationStatusText = "${mode.shortLabel}分离完成（耗时 ${elapsedSec}s）",
                        statusBanner = "「${song.title}」${mode.shortLabel}分离完成（${elapsedSec}s）$fallbackNote！仅保留纯净人声与伴奏双轨",
                    )
                }
                if (stillSelected) {
                    loadSongIntoStudio(updated)
                    analyzeCurrentSongPitch(updated, preferVocals = true)
                }
            } catch (e: CancellationException) {
                _uiState.update {
                    it.copy(
                        isSeparating = false,
                        separatingSongId = null,
                        separatingSongTitle = null,
                        separationProgress = 0f,
                        separationStatusText = "",
                        statusBanner = "已取消人声分离，临时文件已自动清理",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isSeparating = false,
                        separatingSongId = null,
                        separatingSongTitle = null,
                        separationProgress = 0f,
                        separationStatusText = "",
                        statusBanner = "人声分离失败：${t.message ?: "请检查手机存储或内存空间"}",
                    )
                }
            } finally {
                SeparationForegroundService.stop(appContext)
            }
        }
    }

    fun cancelSeparation() {
        separationJob?.cancel()
        separationJob = null
        SeparationForegroundService.stop(appContext)
    }

    fun exportAudio(mode: AudioExportMode) {
        val song = _uiState.value.selectedSong ?: return
        val vocals = song.vocalsWavFile ?: return
        val accomp = song.accompanimentWavFile ?: return
        if (_uiState.value.isExporting) return

        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, statusBanner = "正在${mode.label}到手机音乐目录…") }
            try {
                val path = AudioExporter.export(
                    context = appContext,
                    songTitle = song.title,
                    vocalsFile = vocals,
                    accompanimentFile = accomp,
                    mode = mode,
                    vocalGain = _uiState.value.vocalVolume,
                    accompGain = _uiState.value.accompanimentVolume,
                )
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        statusBanner = "导出成功！已保存至 $path",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        statusBanner = "导出失败：${t.message ?: "请稍后重试"}",
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        if (_uiState.value.selectedSong == null) return
        viewModelScope.launch {
            if (mixer.isPlaying.value) {
                mixer.pause()
            } else {
                mixer.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        mixer.seekTo(positionMs)
    }

    fun setVocalVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1.5f)
        _uiState.update { it.copy(vocalVolume = clamped) }
        mixer.setGains(clamped, _uiState.value.accompanimentVolume)
    }

    fun setAccompanimentVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1.5f)
        _uiState.update { it.copy(accompanimentVolume = clamped) }
        mixer.setGains(_uiState.value.vocalVolume, clamped)
    }

    fun applyPreset(preset: MixerPreset) {
        _uiState.update {
            it.copy(
                vocalVolume = preset.vocalGain,
                accompanimentVolume = preset.accompGain,
            )
        }
        mixer.setGains(preset.vocalGain, preset.accompGain)
    }

    fun setSemitoneShift(semitones: Int) {
        val clamped = semitones.coerceIn(-6, 6)
        _uiState.update { it.copy(semitoneShift = clamped) }
        mixer.setTempoAndPitch(_uiState.value.playbackSpeed, clamped)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = (speed * 20f).roundToInt() / 20f // 0.05 steps
        val bounded = clamped.coerceIn(0.70f, 1.20f)
        _uiState.update { it.copy(playbackSpeed = bounded) }
        mixer.setTempoAndPitch(bounded, _uiState.value.semitoneShift)
    }

    fun resetTempoAndPitch() {
        _uiState.update { it.copy(semitoneShift = 0, playbackSpeed = 1.0f) }
        mixer.setTempoAndPitch(1.0f, 0)
    }

    fun setLatencyOffsetMs(offsetMs: Int) {
        _uiState.update { it.copy(latencyOffsetMs = offsetMs.coerceIn(-200, 200)) }
    }

    fun toggleAbLoopPoint() {
        val state = _uiState.value
        val pos = state.positionMs
        when {
            state.loopStartMs == null -> {
                _uiState.update { it.copy(loopStartMs = pos, loopEndMs = null) }
                mixer.setLoopRange(null, null)
            }
            state.loopEndMs == null && pos > state.loopStartMs + 500L -> {
                _uiState.update { it.copy(loopEndMs = pos) }
                mixer.setLoopRange(state.loopStartMs, pos)
            }
            else -> {
                _uiState.update { it.copy(loopStartMs = null, loopEndMs = null) }
                mixer.setLoopRange(null, null)
            }
        }
    }

    /** Jumps directly to a spotted off-pitch phrase and activates a focused AB loop around it. */
    fun practiceIssueSpot(spot: PitchIssueSpot) {
        val dur = _uiState.value.durationMs
        if (dur <= 0L) return
        val start = (spot.startMs - 2_000L).coerceAtLeast(0L)
        val end = (spot.endMs + 3_000L).coerceAtMost(dur).coerceAtLeast((start + 2_000L).coerceAtMost(dur))
        _uiState.update {
            it.copy(
                loopStartMs = start,
                loopEndMs = end,
                statusBanner = "已锁定跑调乐句 AB 循环（${spot.summaryText}），可反复练唱",
            )
        }
        mixer.setLoopRange(start, end)
        mixer.seekTo(start)
        if (!mixer.isPlaying.value) {
            mixer.play()
        }
    }

    fun setOctaveFlexible(enabled: Boolean) {
        _uiState.update { it.copy(octaveFlexible = enabled) }
    }

    fun setMicSensitivity(preset: MicSensitivityPreset) {
        val updated = micCalibrationStore?.setPreset(preset)
            ?: _uiState.value.micConfig.copy(preset = preset)
        followAlongNoiseGate.updateConfig(updated)
        _uiState.update { it.copy(micConfig = updated) }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startFollowAlongPractice() {
        val song = _uiState.value.selectedSong ?: return
        if (_uiState.value.isPracticing) return

        if (song.isSeparated && _uiState.value.vocalVolume >= 0.95f && _uiState.value.accompanimentVolume >= 0.95f) {
            applyPreset(MixerPreset.LOW_VOCAL)
        }

        timedFeedbackBuffer.clear()
        pendingSnapshots.clear()
        micConditioner.reset()
        vocalBandpass.reset()
        vocalAnalyzer.reset()
        practiceStartSongMs = mixer.positionMs.value

        _uiState.update {
            it.copy(
                isPracticing = true,
                liveUserPitchPoints = emptyList(),
                liveScore = 0,
                lastScoreSummary = null,
                worstIssueSpots = emptyList(),
                liveFeedbackHint = "正在边录边唱 · 建议佩戴耳机防伴奏串音",
            )
        }

        practiceJob = viewModelScope.launch {
            val sessionId = sessionRepository.startSession("follow_along:${song.title}")
            activePracticeSessionId = sessionId

            if (!mixer.isPlaying.value) {
                mixer.play()
            }

            try {
                val userTrail = ArrayDeque<LiveUserPitchPoint>()
                audioRecorder
                    .start()
                    .catch { err ->
                        _uiState.update {
                            it.copy(
                                isPracticing = false,
                                statusBanner = "麦克风启动失败：${err.message ?: "请检查录音权限"}",
                            )
                        }
                    }
                    .collect { rawFrame ->
                        val micCfg = micCalibrationStore?.config?.value ?: _uiState.value.micConfig
                        val conditioned = micConditioner.process(
                            rawFrame = rawFrame,
                            recordingGain = micCfg.preset.recordingGain,
                        )
                        sessionRepository.appendAudioFrame(sessionId, conditioned.recordingFrame)

                        val bandpassed = vocalBandpass.process(rawFrame.samples)
                        val bandRms = VolumeAnalyzer.rms(bandpassed)
                        val normGain = if (bandRms > 0.0005f) {
                            (0.14f / bandRms).coerceIn(1f, 8f)
                        } else {
                            1f
                        }
                        val analysisSamples = if (normGain > 1.02f) {
                            FloatArray(bandpassed.size) { i -> (bandpassed[i] * normGain).coerceIn(-1f, 1f) }
                        } else {
                            bandpassed
                        }
                        val analysisFrame = rawFrame.copy(
                            samples = analysisSamples,
                            rms = if (normGain > 1.02f) VolumeAnalyzer.rms(analysisSamples) else bandRms,
                        )

                        val analysis = vocalAnalyzer.analyze(analysisFrame, measuredRms = bandRms)
                        val state = _uiState.value
                        val calibratedSongTimeMs = (mixer.positionMs.value - state.latencyOffsetMs).coerceAtLeast(0L)
                        val db = VocalBandpassFilter.rmsToDb(conditioned.filteredRms)
                        val loudnessPercent = VocalBandpassFilter.dbToMeterPercent(db)

                        val userMidi = analysis.note?.let { it.midi + it.cents / 100f }
                        if (analysis.isVoiced && userMidi != null && analysis.confidence >= 0.72f) {
                            vocalRangeStore.recordSungMidi(userMidi)
                        }

                        val refPoint = TrackPitchExtractor.findAtTime(
                            state.referencePitchPoints,
                            calibratedSongTimeMs,
                        )
                        // Shift reference MIDI by current semitone transposition!
                        val refMidi = refPoint?.takeIf { it.isVoiced }?.midi?.let { it + state.semitoneShift }

                        val feedback = FollowAlongScorer.compareFrame(
                            userMidi = if (analysis.isVoiced) userMidi else null,
                            referenceMidi = refMidi,
                            octaveFlexible = state.octaveFlexible,
                        )

                        if (feedback.centsDiff != null) {
                            timedFeedbackBuffer.add(TimedFollowFeedback(calibratedSongTimeMs, feedback))
                        }

                        userTrail.addLast(
                            LiveUserPitchPoint(
                                timeMs = calibratedSongTimeMs,
                                midi = if (analysis.isVoiced) userMidi else null,
                                status = feedback.status,
                                loudnessNorm = loudnessPercent / 100f,
                            )
                        )
                        while (userTrail.size > MAX_LIVE_TRAIL_POINTS) {
                            userTrail.removeFirst()
                        }

                        pendingSnapshots.add(
                            PitchFrameSnapshot(
                                timestampMs = rawFrame.timestampMs,
                                frequencyHz = analysis.frequencyHz,
                                midi = userMidi,
                                cents = feedback.centsDiff ?: analysis.note?.cents,
                                confidence = analysis.confidence,
                                volumeRms = rawFrame.rms,
                                isVoiced = analysis.isVoiced,
                            )
                        )
                        if (pendingSnapshots.size >= 24) {
                            val batch = pendingSnapshots.toList()
                            pendingSnapshots.clear()
                            sessionRepository.appendFrames(sessionId, batch)
                        }

                        val runningSummary = if (timedFeedbackBuffer.size >= 3) {
                            FollowAlongScorer.summarize(timedFeedbackBuffer.map { it.feedback })
                        } else {
                            null
                        }

                        val noteLabel = when {
                            analysis.isSilent -> "等待人声"
                            analysis.note != null -> "${analysis.note.noteName}${analysis.note.octave}"
                            else -> "--"
                        }
                        val freqText = analysis.frequencyHz?.let { "%.1f Hz".format(it) } ?: "-- Hz"
                        val centsDiffText = feedback.centsDiff?.let { "%+.0f cents".format(it) }
                            ?: analysis.note?.cents?.let { "%+.0f cents".format(it) }
                            ?: "--"

                        val hint = when (feedback.status) {
                            PitchMatchStatus.IN_TUNE -> "音准很稳！"
                            PitchMatchStatus.CLOSE -> if ((feedback.centsDiff ?: 0f) > 0f) "略微偏高一点" else "略微偏低一点"
                            PitchMatchStatus.SHARP -> "偏高了，稍微放低一点"
                            PitchMatchStatus.FLAT -> "偏低了，稍微抬高一点"
                            PitchMatchStatus.NO_REFERENCE -> if (analysis.isVoiced) "已识别人声：$noteLabel" else "等待开口…"
                            PitchMatchStatus.SILENT -> "跟唱中 · 请开口发声"
                        }

                        _uiState.update {
                            it.copy(
                                liveUserPitchPoints = userTrail.toList(),
                                liveUserNoteLabel = noteLabel,
                                liveUserFreqText = freqText,
                                liveUserDbText = "%.0f dB".format(db),
                                liveUserLoudnessPercent = loudnessPercent,
                                liveCentsDiffText = centsDiffText,
                                liveMatchStatus = feedback.status,
                                liveFeedbackHint = hint,
                                liveScore = runningSummary?.score ?: it.liveScore,
                            )
                        }
                    }
            } finally {
                withContext(NonCancellable) {
                    if (pendingSnapshots.isNotEmpty()) {
                        val remaining = pendingSnapshots.toList()
                        pendingSnapshots.clear()
                        sessionRepository.appendFrames(sessionId, remaining)
                    }
                }
            }
        }
    }

    fun stopFollowAlongPractice() {
        val job = practiceJob
        val sessionId = activePracticeSessionId
        val song = _uiState.value.selectedSong
        if (job == null && sessionId == null && !_uiState.value.isPracticing) return

        practiceJob = null
        activePracticeSessionId = null
        audioRecorder.stop()

        viewModelScope.launch {
            mixer.pause()
            job?.cancelAndJoin()
            val summary = FollowAlongScorer.summarize(timedFeedbackBuffer.map { it.feedback })
            val worstSpots = PitchIssueSpotter.findWorstSpots(timedFeedbackBuffer, maxCount = 3)

            if (sessionId != null) {
                sessionRepository.finishSession(sessionId)
                if (song != null) {
                    followAlongMetaStore.save(
                        FollowAlongTakeMeta(
                            sessionId = sessionId,
                            songId = song.id,
                            songTitle = song.title,
                            startOffsetMs = practiceStartSongMs,
                            latencyOffsetMs = _uiState.value.latencyOffsetMs,
                            semitoneShift = _uiState.value.semitoneShift,
                            playbackSpeed = _uiState.value.playbackSpeed,
                            score = summary.score,
                        )
                    )
                }
            }
            val banner = if (summary.matchedFrames > 0) {
                "跟唱录音已保存！音准得分 ${summary.score} 分 · 可在「记录」页合轨回放或点击下方跑调片段重练"
            } else {
                "练唱录音已保存，可在「记录」页回放复盘"
            }
            _uiState.update {
                it.copy(
                    isPracticing = false,
                    lastScoreSummary = summary.takeIf { s -> s.matchedFrames > 0 },
                    worstIssueSpots = worstSpots,
                    statusBanner = banner,
                )
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    private suspend fun loadSongIntoStudio(song: ImportedSong) {
        if (song.isSeparated && song.vocalsWavFile != null && song.accompanimentWavFile != null) {
            mixer.loadSeparatedTracks(song.vocalsWavFile, song.accompanimentWavFile)
        } else if (song.originalWavFile.exists()) {
            mixer.loadSingleTrack(song.originalWavFile)
        } else {
            mixer.stop()
        }
        mixer.setGains(_uiState.value.vocalVolume, _uiState.value.accompanimentVolume)
        mixer.setTempoAndPitch(_uiState.value.playbackSpeed, _uiState.value.semitoneShift)

        val loadedLyrics = LrcParser.parseFile(songRepository.lyricsFile(song.id))
        val cachedPitch = songRepository.loadPitchTrack(song)
        val recommendedShift = computeRecommendedShift(cachedPitch)
        _uiState.update {
            it.copy(
                referencePitchPoints = cachedPitch,
                lyrics = loadedLyrics,
                recommendedSemitoneShift = recommendedShift,
            )
        }
        if (cachedPitch.isEmpty() || (song.isSeparated && !songRepository.vocalPitchFile(song.id).exists())) {
            analyzeCurrentSongPitch(song, preferVocals = song.isSeparated)
        }
    }

    private fun computeRecommendedShift(points: List<TimedPitchPoint>): Int? {
        val voicedMidis = points.mapNotNull { it.takeIf { p -> p.isVoiced }?.midi?.roundToInt() }.sorted()
        if (voicedMidis.size < 10) return null
        // Use 5th and 95th percentile so stray outliers don't skew song range
        val p5 = voicedMidis[(voicedMidis.size * 0.05).toInt()]
        val p95 = voicedMidis[(voicedMidis.size * 0.95).toInt().coerceAtMost(voicedMidis.lastIndex)]
        return vocalRangeStore.load().recommendShiftForSong(p5, p95)
    }

    private fun analyzeCurrentSongPitch(song: ImportedSong, preferVocals: Boolean) {
        analysisJob?.cancel()
        analysisJob = viewModelScope.launch {
            val targetWav = when {
                preferVocals && song.vocalsWavFile?.exists() == true -> song.vocalsWavFile
                song.originalWavFile.exists() -> song.originalWavFile
                song.vocalsWavFile?.exists() == true -> song.vocalsWavFile
                else -> return@launch
            }
            _uiState.update { it.copy(isAnalyzingPitch = true, pitchAnalysisProgress = 0f) }
            try {
                val points = TrackPitchExtractor.extract(targetWav) { p ->
                    _uiState.update { it.copy(pitchAnalysisProgress = p) }
                }
                songRepository.savePitchTrack(song.id, points, isSeparatedVocal = preferVocals)
                if (_uiState.value.selectedSong?.id == song.id) {
                    _uiState.update {
                        it.copy(
                            referencePitchPoints = points,
                            recommendedSemitoneShift = computeRecommendedShift(points),
                            isAnalyzingPitch = false,
                            pitchAnalysisProgress = 1f,
                        )
                    }
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(isAnalyzingPitch = false) }
            } catch (_: Throwable) {
                _uiState.update { it.copy(isAnalyzingPitch = false) }
            }
        }
    }

    override fun onCleared() {
        separationJob?.cancel()
        analysisJob?.cancel()
        SeparationForegroundService.stop(appContext)
        audioRecorder.stop()
        super.onCleared()
    }

    companion object {
        private const val MAX_LIVE_TRAIL_POINTS = 320

        fun factory(
            context: Context,
            sessionRepository: PracticeSessionRepository,
            songRepository: SongLibraryRepository,
            followAlongMetaStore: FollowAlongMetaStore,
            vocalRangeStore: VocalRangeStore,
            micCalibrationStore: MicCalibrationStore? = null,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appContext = context.applicationContext
                SongStudioViewModel(
                    appContext = appContext,
                    songRepository = songRepository,
                    separator = UvrVocalSeparator(appContext),
                    sessionRepository = sessionRepository,
                    followAlongMetaStore = followAlongMetaStore,
                    vocalRangeStore = vocalRangeStore,
                    micCalibrationStore = micCalibrationStore,
                )
            }
        }
    }
}
