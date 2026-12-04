package com.pitchcoach.features.pitchmeter

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaPlayer
import android.os.SystemClock
import androidx.annotation.RequiresPermission
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.pitchcoach.R
import com.pitchcoach.core.audio.AdaptiveNoiseGate
import com.pitchcoach.core.audio.AudioRecordAudioRecorder
import com.pitchcoach.core.audio.AudioRecorder
import com.pitchcoach.core.audio.DualTrackAudioMixer
import com.pitchcoach.core.audio.MetronomePlayer
import com.pitchcoach.core.audio.MicSignalConditioner
import com.pitchcoach.core.audio.VocalBandpassFilter
import com.pitchcoach.core.music.GuitarTunings
import com.pitchcoach.core.music.NoteEstimate
import com.pitchcoach.core.music.PianoSynthPlayer
import com.pitchcoach.core.music.TargetPitchNormalizer
import com.pitchcoach.core.music.VocalExerciseEngine
import com.pitchcoach.core.music.VocalExerciseType
import com.pitchcoach.core.pitch.PitchAnalyzer
import com.pitchcoach.core.pitch.PitchAnalysisState
import com.pitchcoach.core.pitch.PitchDirection
import com.pitchcoach.core.pitch.PitchMatchStatus
import com.pitchcoach.core.pitch.TimedPitchPoint
import com.pitchcoach.core.session.PitchFrameSnapshot
import com.pitchcoach.data.repository.FilePracticeSessionRepository
import com.pitchcoach.data.repository.PracticeSessionRepository
import com.pitchcoach.data.song.FollowAlongMetaStore
import com.pitchcoach.data.song.MicCalibrationConfig
import com.pitchcoach.data.song.MicCalibrationStore
import com.pitchcoach.data.song.MicSensitivityPreset
import com.pitchcoach.data.song.SongLibraryRepository
import com.pitchcoach.data.song.VocalRangeStore
import com.pitchcoach.design.components.LiveUserPitchPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class PitchMeterViewModel(
    private val audioRecorder: AudioRecorder,
    private val analyzer: PitchAnalyzer,
    private val repository: PracticeSessionRepository? = null,
    private val guitarReferenceTonePlayer: GuitarReferenceTonePlayer,
    private val appContext: Context? = null,
    private val songRepository: SongLibraryRepository? = null,
    private val followAlongMetaStore: FollowAlongMetaStore? = null,
    private val vocalRangeStore: VocalRangeStore? = null,
    private val micCalibrationStore: MicCalibrationStore? = null,
) : ViewModel() {
    private val displayStabilizer = PitchDisplayStabilizer()
    private val pendingFrames = mutableListOf<PitchFrameSnapshot>()
    private val livePitchTrail = ArrayDeque<LiveUserPitchPoint>()
    private val metronome = MetronomePlayer(viewModelScope)
    private val replayMixer = DualTrackAudioMixer(viewModelScope, context = appContext)
    private val signalConditioner = MicSignalConditioner(sampleRate = AudioRecordAudioRecorder.DEFAULT_SAMPLE_RATE)
    private val vocalNoiseGate = AdaptiveNoiseGate(micCalibrationStore?.config?.value ?: MicCalibrationConfig())
    private val guitarNoiseGate = AdaptiveNoiseGate(micCalibrationStore?.config?.value ?: MicCalibrationConfig())
    private val vocalAnalyzer = PitchAnalyzer.forVocal(vocalNoiseGate)
    private val guitarAnalyzer = PitchAnalyzer.forGuitar(guitarNoiseGate)

    private var practiceMode: PitchPracticeMode = PitchPracticeMode.CHROMATIC
    private var selectedGuitarTuningId: String = GuitarTunings.standard.id
    private var selectedGuitarStringNumber: Int = 6
    private var mediaPlayer: MediaPlayer? = null
    private var referenceToneJob: Job? = null
    private var exerciseJob: Job? = null
    private val playingSessionId = MutableStateFlow<String?>(null)

    private val _uiState = MutableStateFlow(baseUiState())
    val uiState: StateFlow<PitchMeterUiState> = _uiState.asStateFlow()
    val historyState: StateFlow<List<SessionHistoryItemUiState>> =
        repository
            ?.observeSessions()
            ?.combine(playingSessionId) { sessions, playingId ->
                sessions.map { session ->
                    SessionHistoryItemUiState.fromEntity(
                        entity = session,
                        isPlaying = session.id == playingId,
                    )
                }
            }
            ?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
            ?: MutableStateFlow<List<SessionHistoryItemUiState>>(emptyList())

    private var meteringJob: Job? = null
    private var calibrationJob: Job? = null
    private var activeSessionId: String? = null
    @Volatile
    private var discardingSessionId: String? = null
    private var isRestarting: Boolean = false
    private var isPaused: Boolean = false
    private var lastUiEmitAtMs: Long? = null
    private var lastFrameFlushAtMs: Long? = null

    init {
        viewModelScope.launch {
            metronome.isRunning.collect { running ->
                _uiState.update { it.copy(isMetronomeRunning = running) }
            }
        }
        viewModelScope.launch {
            metronome.currentBeat.collect { beat ->
                _uiState.update { it.copy(metronomeCurrentBeat = beat) }
            }
        }
        replayMixer.setOnTrackCompleted {
            playingSessionId.value = null
        }
        micCalibrationStore?.let { store ->
            viewModelScope.launch {
                store.config.collect { cfg ->
                    vocalNoiseGate.updateConfig(cfg)
                    guitarNoiseGate.updateConfig(cfg)
                    _uiState.update { it.copy(micConfig = cfg) }
                }
            }
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startMetering(recordSession: Boolean = true) {
        if (meteringJob?.isActive == true || calibrationJob?.isActive == true) return

        displayStabilizer.reset()
        signalConditioner.reset()
        vocalAnalyzer.reset()
        guitarAnalyzer.reset()
        pendingFrames.clear()
        livePitchTrail.clear()
        isPaused = false
        lastUiEmitAtMs = null
        lastFrameFlushAtMs = null

        meteringJob = viewModelScope.launch {
            val sessionId = if (recordSession) repository?.startSession("pitch_meter") else null
            activeSessionId = sessionId

            try {
                audioRecorder
                    .start()
                    .catch { throwable ->
                        _uiState.update {
                            it.copy(
                                directionText = throwable.message ?: "麦克风暂时不可用",
                                isListening = false,
                            )
                        }
                        activeSessionId = null
                    }
                    .collect { rawFrame ->
                        if (isPaused) {
                            return@collect
                        }
                        val micCfg = micCalibrationStore?.config?.value ?: _uiState.value.micConfig
                        val conditioned = signalConditioner.process(
                            rawFrame = rawFrame,
                            recordingGain = micCfg.preset.recordingGain,
                        )
                        val activeAnalyzer = if (practiceMode == PitchPracticeMode.GUITAR) {
                            guitarAnalyzer
                        } else {
                            vocalAnalyzer
                        }
                        val analysis = activeAnalyzer.analyze(
                            frame = conditioned.analysisFrame,
                            measuredRms = conditioned.filteredRms,
                        )
                        val displayFrame = displayStabilizer.stabilize(analysis)
                        if (practiceMode == PitchPracticeMode.CHROMATIC &&
                            analysis.isVoiced &&
                            analysis.confidence >= 0.72f &&
                            analysis.note != null
                        ) {
                            val midi = analysis.note.midi + analysis.note.cents / 100f
                            vocalRangeStore?.recordSungMidi(midi)
                        }
                        emitUiIfNeeded(displayFrame)
                        if (sessionId != null) {
                            repository?.appendAudioFrame(sessionId, conditioned.recordingFrame)
                            appendAnalysisFrameBuffered(sessionId, analysis)
                        }
                    }
            } finally {
                if (sessionId != null && discardingSessionId != sessionId) {
                    withContext(NonCancellable) {
                        flushPendingFrames(sessionId)
                    }
                }
            }
        }
    }

    fun togglePause() {
        if (meteringJob?.isActive != true) return

        isPaused = !isPaused
        _uiState.update {
            it.copy(
                isPaused = isPaused,
                directionText = if (isPaused) {
                    "已暂停，当前音高已保留"
                } else {
                    "继续采集"
                },
            )
        }
    }

    fun selectPracticeMode(mode: PitchPracticeMode) {
        if (practiceMode == mode) return

        practiceMode = mode
        displayStabilizer.reset()
        vocalAnalyzer.reset()
        guitarAnalyzer.reset()
        stopReferenceTone()
        stopVocalExercise()
        _uiState.update { current ->
            baseUiState().copy(
                isListening = current.isListening,
                isPaused = current.isPaused,
                lastSummaryText = current.lastSummaryText,
                selectedExercise = current.selectedExercise,
                selectedExerciseRootMidi = current.selectedExerciseRootMidi,
                isMetronomeRunning = current.isMetronomeRunning,
                metronomeBpm = current.metronomeBpm,
                metronomeBeatsPerBar = current.metronomeBeatsPerBar,
                metronomeCurrentBeat = current.metronomeCurrentBeat,
                replayWithAccompaniment = current.replayWithAccompaniment,
            )
        }
    }

    fun selectGuitarTuning(tuningId: String) {
        selectedGuitarTuningId = GuitarTunings.find(tuningId).id
        displayStabilizer.reset()
        stopReferenceTone()
        _uiState.update { current ->
            baseUiState().copy(
                isListening = current.isListening,
                isPaused = current.isPaused,
                lastSummaryText = current.lastSummaryText,
                replayWithAccompaniment = current.replayWithAccompaniment,
            )
        }
    }

    fun selectGuitarString(stringNumber: Int) {
        selectedGuitarStringNumber = stringNumber.coerceIn(1, 6)
        displayStabilizer.reset()
        stopReferenceTone()
        _uiState.update { current ->
            baseUiState().copy(
                isListening = current.isListening,
                isPaused = current.isPaused,
                lastSummaryText = current.lastSummaryText,
                replayWithAccompaniment = current.replayWithAccompaniment,
            )
        }
    }

    fun toggleReferenceTone() {
        if (referenceToneJob?.isActive == true) {
            stopReferenceTone()
            _uiState.update { it.copy(isReferenceTonePlaying = false) }
            return
        }

        val frequency = selectedGuitarTarget().frequencyHz
        referenceToneJob = viewModelScope.launch(Dispatchers.Default) {
            guitarReferenceTonePlayer.play(frequency)
        }
        _uiState.update { it.copy(isReferenceTonePlaying = true) }
    }

    // --- Guided Vocal Warmup Piano ---
    fun selectExercise(type: VocalExerciseType) {
        _uiState.update { it.copy(selectedExercise = type) }
    }

    fun selectExerciseRoot(rootMidi: Int) {
        _uiState.update { it.copy(selectedExerciseRootMidi = rootMidi) }
    }

    fun toggleVocalExercise() {
        if (exerciseJob?.isActive == true) {
            stopVocalExercise()
            return
        }

        val state = _uiState.value
        val steps = VocalExerciseEngine.buildSteps(state.selectedExercise, state.selectedExerciseRootMidi)
        val anchorTimeMs = if (state.liveTimelineMs > 0L) state.liveTimelineMs else SystemClock.elapsedRealtime()
        val refTimeline = VocalExerciseEngine.buildReferenceTimeline(steps, timeOffsetMs = anchorTimeMs)

        _uiState.update {
            it.copy(
                isExercisePlaying = true,
                exerciseReferencePoints = refTimeline,
                exerciseCurrentTargetNote = steps.firstOrNull()?.noteName,
            )
        }

        exerciseJob = viewModelScope.launch {
            try {
                PianoSynthPlayer.playExercise(steps) { step, _ ->
                    _uiState.update { it.copy(exerciseCurrentTargetNote = step.noteName) }
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isExercisePlaying = false,
                        exerciseCurrentTargetNote = null,
                    )
                }
            }
        }
    }

    private fun stopVocalExercise() {
        exerciseJob?.cancel()
        exerciseJob = null
        _uiState.update {
            it.copy(
                isExercisePlaying = false,
                exerciseReferencePoints = emptyList(),
                exerciseCurrentTargetNote = null,
            )
        }
    }

    // --- Metronome ---
    fun toggleMetronome() {
        metronome.toggle()
    }

    fun setMetronomeBpm(bpm: Int) {
        val clamped = bpm.coerceIn(40, 200)
        metronome.setBpm(clamped)
        _uiState.update { it.copy(metronomeBpm = clamped) }
    }

    fun toggleMetronomeTimeSignature() {
        val next = if (_uiState.value.metronomeBeatsPerBar == 4) 3 else 4
        metronome.setBeatsPerBar(next)
        _uiState.update { it.copy(metronomeBeatsPerBar = next) }
    }

    // --- Personal Vocal Range & Mic Calibration ---
    fun resetPersonalVocalRange() {
        val resetRange = vocalRangeStore?.reset() ?: com.pitchcoach.data.song.PersonalVocalRange()
        _uiState.update { it.copy(personalVocalRange = resetRange) }
    }

    fun selectMicSensitivity(preset: MicSensitivityPreset) {
        val updated = micCalibrationStore?.setPreset(preset)
            ?: _uiState.value.micConfig.copy(preset = preset)
        vocalNoiseGate.updateConfig(updated)
        guitarNoiseGate.updateConfig(updated)
        _uiState.update { it.copy(micConfig = updated) }
    }

    /**
     * Captures ~1.5 seconds of ambient silence, computes the robust 60th-percentile noise floor,
     * and saves it to [micCalibrationStore] so both Pitch Meter and Follow-Along adapt to this room.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun calibrateMicrophone() {
        if (meteringJob?.isActive == true || calibrationJob?.isActive == true) return

        calibrationJob = viewModelScope.launch {
            val calConditioner = MicSignalConditioner(sampleRate = AudioRecordAudioRecorder.DEFAULT_SAMPLE_RATE)
            val rmsSamples = ArrayList<Float>(CALIBRATION_TARGET_FRAMES)
            _uiState.update {
                it.copy(
                    isCalibratingMic = true,
                    micCalibrationProgress = 0.04f,
                    directionText = "正在采样环境底噪，请保持安静 1.5 秒…",
                )
            }
            var calibrationError: String? = null
            try {
                withTimeoutOrNull(CALIBRATION_TIMEOUT_MS) {
                    audioRecorder
                        .start()
                        .take(CALIBRATION_TARGET_FRAMES)
                        .catch { err ->
                            calibrationError = err.message ?: "请检查录音权限"
                        }
                        .collect { rawFrame ->
                            val conditioned = calConditioner.process(rawFrame, recordingGain = 1.0f)
                            rmsSamples.add(conditioned.filteredRms)
                            val progress = (rmsSamples.size.toFloat() / CALIBRATION_TARGET_FRAMES).coerceIn(0f, 1f)
                            _uiState.update { it.copy(micCalibrationProgress = progress) }
                        }
                }

                if (calibrationError != null) {
                    _uiState.update {
                        it.copy(
                            isCalibratingMic = false,
                            micCalibrationProgress = 0f,
                            directionText = "等待声音",
                            lastSummaryText = "麦克风校准失败：$calibrationError",
                        )
                    }
                } else if (rmsSamples.size >= CALIBRATION_MIN_FRAMES) {
                    val floor = AdaptiveNoiseGate.computeCalibratedFloor(rmsSamples)
                    val updated = micCalibrationStore?.saveCalibration(floor)
                        ?: _uiState.value.micConfig.copy(
                            calibratedNoiseFloorRms = floor,
                            calibratedAtMs = System.currentTimeMillis(),
                        )
                    vocalNoiseGate.updateConfig(updated)
                    guitarNoiseGate.updateConfig(updated)
                    _uiState.update {
                        it.copy(
                            micConfig = updated,
                            isCalibratingMic = false,
                            micCalibrationProgress = 1f,
                            directionText = "等待声音",
                            lastSummaryText = "麦克风校准完成 · 环境底噪 ${updated.noiseFloorDbText}，清唱与跟唱已同步生效",
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isCalibratingMic = false,
                            micCalibrationProgress = 0f,
                            directionText = "等待声音",
                            lastSummaryText = "麦克风未采集到有效音频，请检查系统麦克风权限后重试",
                        )
                    }
                }
            } finally {
                audioRecorder.stop()
                calibrationJob = null
                _uiState.update {
                    it.copy(
                        isCalibratingMic = false,
                        micCalibrationProgress = 0f,
                        directionText = if (it.isListening) it.directionText else "等待声音",
                    )
                }
            }
        }
    }

    // --- History Replay (with optional combined accompaniment track!) ---
    fun setReplayWithAccompaniment(enabled: Boolean) {
        _uiState.update { it.copy(replayWithAccompaniment = enabled) }
    }

    fun deleteSession(sessionId: String) {
        if (sessionId == activeSessionId) return

        viewModelScope.launch {
            if (playingSessionId.value == sessionId) {
                stopPlayback()
            }
            followAlongMetaStore?.delete(sessionId)
            repository?.deleteSession(sessionId)
        }
    }

    fun togglePlayback(sessionId: String) {
        if (playingSessionId.value == sessionId) {
            viewModelScope.launch { stopPlayback() }
            return
        }

        viewModelScope.launch {
            stopPlayback()
            val audioPath = repository?.getAudioFilePath(sessionId)
            if (audioPath == null) {
                _uiState.update {
                    it.copy(lastSummaryText = "这条记录没有原声文件，保存新的练习后可以回放。")
                }
                return@launch
            }

            // If this is a follow-along take and combined replay is enabled, overlay accompaniment!
            val followMeta = followAlongMetaStore?.load(sessionId)
            val song = followMeta?.let { songRepository?.getSong(it.songId) }
            val accompFile = song?.accompanimentWavFile?.takeIf { it.exists() }
                ?: song?.originalWavFile?.takeIf { it.exists() }

            if (_uiState.value.replayWithAccompaniment && followMeta != null && accompFile != null) {
                runCatching {
                    val offsetMs = (followMeta.startOffsetMs + followMeta.latencyOffsetMs).coerceAtLeast(0L)
                    replayMixer.loadSeparatedTracks(
                        vocalsFile = File(audioPath),
                        accompanimentFile = accompFile,
                        secondaryStartOffsetMs = offsetMs,
                    )
                    replayMixer.setGains(vocalGain = 1.15f, accompanimentGain = 0.65f)
                    replayMixer.setTempoAndPitch(followMeta.playbackSpeed, followMeta.semitoneShift)
                    playingSessionId.value = sessionId
                    replayMixer.play()
                    return@launch
                }
            }

            // Fallback / dry vocal replay via MediaPlayer
            val player = MediaPlayer().apply {
                setDataSource(audioPath)
                setOnCompletionListener { viewModelScope.launch { stopPlayback() } }
                setOnErrorListener { _, _, _ ->
                    viewModelScope.launch { stopPlayback() }
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = player
            playingSessionId.value = sessionId
        }
    }

    fun stopMetering() {
        val sessionId = activeSessionId
        activeSessionId = null
        isPaused = false
        val job = meteringJob
        meteringJob = null
        audioRecorder.stop()

        if (sessionId != null || job != null) {
            viewModelScope.launch {
                job?.cancelAndJoin()
                val summary = if (sessionId != null) {
                    repository?.finishSession(sessionId)
                } else {
                    null
                }
                _uiState.update { current ->
                    current.copy(
                        isListening = false,
                        isPaused = false,
                        personalVocalRange = vocalRangeStore?.load() ?: current.personalVocalRange,
                        lastSummaryText = summary?.let {
                            "已保存文件 · 平均偏差 %.0f cents，稳定度 %.0f%%，有效帧 %d".format(
                                it.averageAbsCents,
                                it.stabilityScore,
                                it.voicedFrameCount,
                            )
                        },
                    )
                }
            }
        } else {
            _uiState.update { it.copy(isListening = false, isPaused = false) }
        }
    }

    /** Stops the active take and deletes its temporary WAV/CSV files without saving to history. */
    fun discardMetering() {
        val sessionId = activeSessionId
        activeSessionId = null
        discardingSessionId = sessionId
        isPaused = false
        val job = meteringJob
        meteringJob = null
        audioRecorder.stop()

        viewModelScope.launch {
            try {
                job?.cancelAndJoin()
                pendingFrames.clear()
                livePitchTrail.clear()
                displayStabilizer.reset()
                if (sessionId != null) {
                    repository?.deleteSession(sessionId)
                }
                _uiState.update { current ->
                    baseUiState().copy(
                        isListening = false,
                        isPaused = false,
                        lastSummaryText = "已取消保存，本次录音未写入记录",
                        selectedExercise = current.selectedExercise,
                        selectedExerciseRootMidi = current.selectedExerciseRootMidi,
                        isExercisePlaying = current.isExercisePlaying,
                        exerciseReferencePoints = current.exerciseReferencePoints,
                        exerciseCurrentTargetNote = current.exerciseCurrentTargetNote,
                        isMetronomeRunning = current.isMetronomeRunning,
                        metronomeBpm = current.metronomeBpm,
                        metronomeBeatsPerBar = current.metronomeBeatsPerBar,
                        metronomeCurrentBeat = current.metronomeCurrentBeat,
                        replayWithAccompaniment = current.replayWithAccompaniment,
                    )
                }
            } finally {
                if (discardingSessionId == sessionId) {
                    discardingSessionId = null
                }
            }
        }
    }

    /** Discards the active take cleanly and immediately begins a fresh recording session. */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun restartMetering() {
        if (isRestarting) return
        isRestarting = true
        val sessionId = activeSessionId
        activeSessionId = null
        discardingSessionId = sessionId
        isPaused = false
        val job = meteringJob
        meteringJob = null
        audioRecorder.stop()

        viewModelScope.launch {
            try {
                job?.cancelAndJoin()
                pendingFrames.clear()
                livePitchTrail.clear()
                displayStabilizer.reset()
                if (sessionId != null) {
                    repository?.deleteSession(sessionId)
                }
                _uiState.update { current ->
                    baseUiState().copy(
                        isListening = true,
                        isPaused = false,
                        directionText = "已重置，请重新发声",
                        lastSummaryText = "已放弃上一段录音，正在重新录制…",
                        selectedExercise = current.selectedExercise,
                        selectedExerciseRootMidi = current.selectedExerciseRootMidi,
                        isExercisePlaying = current.isExercisePlaying,
                        exerciseReferencePoints = current.exerciseReferencePoints,
                        exerciseCurrentTargetNote = current.exerciseCurrentTargetNote,
                        isMetronomeRunning = current.isMetronomeRunning,
                        metronomeBpm = current.metronomeBpm,
                        metronomeBeatsPerBar = current.metronomeBeatsPerBar,
                        metronomeCurrentBeat = current.metronomeCurrentBeat,
                        replayWithAccompaniment = current.replayWithAccompaniment,
                    )
                }
            } finally {
                if (discardingSessionId == sessionId) {
                    discardingSessionId = null
                }
                isRestarting = false
            }
            startMetering(recordSession = true)
        }
    }

    override fun onCleared() {
        calibrationJob?.cancel()
        stopReferenceTone()
        stopVocalExercise()
        metronome.stop()
        mediaPlayer?.let { runCatching { it.release() } }
        mediaPlayer = null
        stopMetering()
        super.onCleared()
    }

    private suspend fun stopPlayback() {
        replayMixer.stop()
        mediaPlayer?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
        }
        mediaPlayer = null
        playingSessionId.value = null
    }

    private fun emitUiIfNeeded(displayFrame: PitchDisplayFrame) {
        val timestampMs = displayFrame.analysis.timestampMs
        val lastEmit = lastUiEmitAtMs
        if (lastEmit != null && timestampMs - lastEmit < UI_UPDATE_INTERVAL_MS) {
            return
        }

        lastUiEmitAtMs = timestampMs
        val currentNote = displayFrame.analysis.note
        val currentMidi = if (displayFrame.analysis.isVoiced && currentNote != null) {
            currentNote.midi + currentNote.cents / 100f
        } else {
            null
        }
        val status = when (displayFrame.analysis.direction) {
            PitchDirection.IN_TUNE -> PitchMatchStatus.IN_TUNE
            PitchDirection.FLAT -> PitchMatchStatus.FLAT
            PitchDirection.SHARP -> PitchMatchStatus.SHARP
            PitchDirection.SILENT -> PitchMatchStatus.SILENT
            PitchDirection.UNKNOWN -> PitchMatchStatus.NO_REFERENCE
        }
        val loudnessNorm = VocalBandpassFilter.dbToMeterPercent(
            VocalBandpassFilter.rmsToDb(displayFrame.analysis.volumeRms)
        ) / 100f

        livePitchTrail.addLast(
            LiveUserPitchPoint(
                timeMs = timestampMs,
                midi = currentMidi,
                status = status,
                loudnessNorm = loudnessNorm,
            )
        )
        while (livePitchTrail.size > 160) {
            livePitchTrail.removeFirst()
        }

        val prev = _uiState.value
        _uiState.value = PitchMeterUiState.fromAnalysis(
            state = displayAnalysis(displayFrame.analysis),
            isListening = true,
            isPaused = false,
            isHoldingPitch = displayFrame.isHolding,
            practiceMode = practiceMode,
            inTuneRangeCents = IN_TUNE_RANGE_CENTS,
            noteLabelOverride = guitarNoteLabel(displayFrame.analysis),
            centsValueOverride = guitarCents(displayFrame.analysis),
            directionTextOverride = guitarDirectionText(displayFrame.analysis),
            selectedGuitarTuningId = selectedGuitarTuningId,
            selectedGuitarTuningName = selectedGuitarTuning().name,
            selectedGuitarTuningNotes = selectedGuitarTuning().noteSequence,
            selectedGuitarStringNumber = selectedGuitarTarget().number,
            selectedGuitarStringLabel = selectedGuitarTarget().displayName,
            selectedGuitarStringFrequencyText = "%.1f Hz".format(selectedGuitarTarget().frequencyHz),
            isReferenceTonePlaying = referenceToneJob?.isActive == true,
            guitarTunings = guitarTuningOptions(),
            guitarStrings = guitarStringStates(displayFrame.analysis),
            centsTrail = if (practiceMode == PitchPracticeMode.GUITAR) {
                listOf(guitarCents(displayFrame.analysis))
            } else {
                displayFrame.centsTrail
            },
            livePitchTrail = livePitchTrail.toList(),
            liveTimelineMs = timestampMs,
        ).copy(
            selectedExercise = prev.selectedExercise,
            selectedExerciseRootMidi = prev.selectedExerciseRootMidi,
            isExercisePlaying = prev.isExercisePlaying,
            exerciseReferencePoints = prev.exerciseReferencePoints,
            exerciseCurrentTargetNote = prev.exerciseCurrentTargetNote,
            isMetronomeRunning = prev.isMetronomeRunning,
            metronomeBpm = prev.metronomeBpm,
            metronomeBeatsPerBar = prev.metronomeBeatsPerBar,
            metronomeCurrentBeat = prev.metronomeCurrentBeat,
            personalVocalRange = vocalRangeStore?.load() ?: prev.personalVocalRange,
            micConfig = micCalibrationStore?.config?.value ?: prev.micConfig,
            isCalibratingMic = prev.isCalibratingMic,
            micCalibrationProgress = prev.micCalibrationProgress,
            replayWithAccompaniment = prev.replayWithAccompaniment,
        )
    }

    private fun displayAnalysis(state: PitchAnalysisState): PitchAnalysisState {
        if (practiceMode != PitchPracticeMode.GUITAR) return state

        val frequency = state.frequencyHz ?: return state.copy(note = null, direction = PitchDirection.UNKNOWN)
        val target = selectedGuitarTarget()
        val cents = TargetPitchNormalizer.centsToTargetOctave(frequency, target.frequencyHz)
            ?: return state.copy(note = null, direction = PitchDirection.UNKNOWN)

        return state.copy(
            note = NoteEstimate(
                noteName = target.noteName,
                octave = target.octave,
                midi = target.midi,
                cents = cents,
                frequencyHz = target.frequencyHz,
            ),
            direction = directionForCents(cents),
            isVoiced = state.isVoiced,
        )
    }

    private fun guitarNoteLabel(state: PitchAnalysisState): String? {
        if (practiceMode != PitchPracticeMode.GUITAR) return null
        return selectedGuitarTarget().displayName
    }

    private fun guitarCents(state: PitchAnalysisState): Float? {
        if (practiceMode != PitchPracticeMode.GUITAR) return null
        return state.frequencyHz?.let { frequency ->
            TargetPitchNormalizer.centsToTargetOctave(
                actualFrequencyHz = frequency,
                targetFrequencyHz = selectedGuitarTarget().frequencyHz,
            )
        }
    }

    private fun guitarDirectionText(state: PitchAnalysisState): String? {
        if (practiceMode != PitchPracticeMode.GUITAR) return null
        val cents = guitarCents(state) ?: return "拨一根弦"
        return when {
            kotlin.math.abs(cents) <= IN_TUNE_RANGE_CENTS -> "在合格区间内"
            cents < 0f -> "偏低，拧紧一点"
            else -> "偏高，放松一点"
        }
    }

    private fun guitarStringStates(state: PitchAnalysisState? = null): List<GuitarStringUiState> {
        val tuning = selectedGuitarTuning()
        val selectedCents = guitarCents(state ?: return tuning.strings.map { target ->
            GuitarStringUiState(
                number = target.number,
                noteLabel = target.displayName,
                frequencyText = "%.1f Hz".format(target.frequencyHz),
                cents = null,
                isActive = target.number == selectedGuitarStringNumber,
                isSelected = target.number == selectedGuitarStringNumber,
            )
        })
        return tuning.strings.map { target ->
            GuitarStringUiState(
                number = target.number,
                noteLabel = target.displayName,
                frequencyText = "%.1f Hz".format(target.frequencyHz),
                cents = if (target.number == selectedGuitarStringNumber) selectedCents else null,
                isActive = target.number == selectedGuitarStringNumber,
                isSelected = target.number == selectedGuitarStringNumber,
            )
        }
    }

    private fun directionForCents(cents: Float): PitchDirection = when {
        kotlin.math.abs(cents) <= IN_TUNE_RANGE_CENTS -> PitchDirection.IN_TUNE
        cents < 0f -> PitchDirection.FLAT
        else -> PitchDirection.SHARP
    }

    private fun baseUiState(): PitchMeterUiState {
        val tuning = selectedGuitarTuning()
        return PitchMeterUiState(
            practiceMode = practiceMode,
            inTuneRangeCents = IN_TUNE_RANGE_CENTS,
            selectedGuitarTuningId = tuning.id,
            selectedGuitarTuningName = tuning.name,
            selectedGuitarTuningNotes = tuning.noteSequence,
            selectedGuitarStringNumber = selectedGuitarTarget().number,
            selectedGuitarStringLabel = selectedGuitarTarget().displayName,
            selectedGuitarStringFrequencyText = "%.1f Hz".format(selectedGuitarTarget().frequencyHz),
            isReferenceTonePlaying = referenceToneJob?.isActive == true,
            guitarTunings = guitarTuningOptions(),
            guitarStrings = guitarStringStates(),
            personalVocalRange = vocalRangeStore?.load() ?: com.pitchcoach.data.song.PersonalVocalRange(),
            micConfig = micCalibrationStore?.config?.value ?: MicCalibrationConfig(),
        )
    }

    private fun selectedGuitarTuning() = GuitarTunings.find(selectedGuitarTuningId)

    private fun selectedGuitarTarget() = selectedGuitarTuning()
        .strings
        .firstOrNull { string -> string.number == selectedGuitarStringNumber }
        ?: selectedGuitarTuning().strings.first()

    private fun guitarTuningOptions(): List<GuitarTuningOptionUiState> {
        return GuitarTunings.all.map { tuning ->
            GuitarTuningOptionUiState(
                id = tuning.id,
                name = tuning.name,
                shortName = tuning.shortName,
            )
        }
    }

    private fun stopReferenceTone() {
        referenceToneJob?.cancel()
        referenceToneJob = null
    }

    private suspend fun appendAnalysisFrameBuffered(sessionId: String, state: PitchAnalysisState) {
        pendingFrames.add(state.toSnapshot())

        val lastFlush = lastFrameFlushAtMs
        val shouldFlush = pendingFrames.size >= FRAME_BATCH_SIZE ||
            (lastFlush != null && state.timestampMs - lastFlush >= FRAME_FLUSH_INTERVAL_MS)

        if (lastFlush == null) {
            lastFrameFlushAtMs = state.timestampMs
        } else if (shouldFlush) {
            flushPendingFrames(sessionId)
        }
    }

    private suspend fun flushPendingFrames(sessionId: String) {
        if (pendingFrames.isEmpty()) return

        val frames = pendingFrames.toList()
        pendingFrames.clear()
        repository?.appendFrames(sessionId, frames)
        lastFrameFlushAtMs = frames.lastOrNull()?.timestampMs
    }

    private fun PitchAnalysisState.toSnapshot(): PitchFrameSnapshot {
        val note = note
        return PitchFrameSnapshot(
            timestampMs = timestampMs,
            frequencyHz = frequencyHz,
            midi = note?.let { it.midi + it.cents / 100f },
            cents = note?.cents,
            confidence = confidence,
            volumeRms = volumeRms,
            isVoiced = isVoiced,
        )
    }

    companion object {
        private const val UI_UPDATE_INTERVAL_MS = 120L
        private const val FRAME_BATCH_SIZE = 24
        private const val FRAME_FLUSH_INTERVAL_MS = 1_000L
        private const val IN_TUNE_RANGE_CENTS = 10f
        private const val CALIBRATION_TARGET_FRAMES = 32 // ~1.48s at 44.1kHz / 2048
        private const val CALIBRATION_MIN_FRAMES = 10
        private const val CALIBRATION_TIMEOUT_MS = 4_500L

        @SuppressLint("MissingPermission")
        fun factory(
            context: Context,
            sharedRepository: PracticeSessionRepository? = null,
            songRepository: SongLibraryRepository? = null,
            followAlongMetaStore: FollowAlongMetaStore? = null,
            vocalRangeStore: VocalRangeStore? = null,
            micCalibrationStore: MicCalibrationStore? = null,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appContext = context.applicationContext
                val sessionDir = File(appContext.filesDir, "practice-sessions")
                PitchMeterViewModel(
                    audioRecorder = AudioRecordAudioRecorder(),
                    analyzer = PitchAnalyzer(),
                    repository = sharedRepository ?: FilePracticeSessionRepository(sessionDir),
                    guitarReferenceTonePlayer = GuitarReferenceTonePlayer(
                        sample = GuitarReferenceSample.fromRawResource(
                            context = appContext,
                            resourceId = R.raw.acoustic_guitar_gc,
                        ),
                    ),
                    appContext = appContext,
                    songRepository = songRepository,
                    followAlongMetaStore = followAlongMetaStore,
                    vocalRangeStore = vocalRangeStore,
                    micCalibrationStore = micCalibrationStore,
                )
            }
        }
    }
}
