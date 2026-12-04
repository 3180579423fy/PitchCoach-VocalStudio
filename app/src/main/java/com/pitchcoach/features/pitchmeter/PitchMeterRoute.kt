package com.pitchcoach.features.pitchmeter

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pitchcoach.features.songstudio.SongStudioViewModel

private enum class PendingAudioAction {
    NONE,
    START_METER,
    CALIBRATE_MIC,
    START_FOLLOW_ALONG,
}

@SuppressLint("MissingPermission")
@Composable
fun PitchMeterRoute(
    viewModel: PitchMeterViewModel,
    songStudioViewModel: SongStudioViewModel,
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val songStudioUiState by songStudioViewModel.uiState.collectAsStateWithLifecycle()
    val historyState by viewModel.historyState.collectAsStateWithLifecycle()

    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var pendingAction by remember { mutableStateOf(PendingAudioAction.NONE) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasAudioPermission = granted
        if (granted) {
            when (pendingAction) {
                PendingAudioAction.START_METER -> viewModel.startMetering()
                PendingAudioAction.CALIBRATE_MIC -> viewModel.calibrateMicrophone()
                PendingAudioAction.START_FOLLOW_ALONG -> songStudioViewModel.startFollowAlongPractice()
                PendingAudioAction.NONE -> Unit
            }
        }
        pendingAction = PendingAudioAction.NONE
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            songStudioViewModel.importAudioUri(uri)
        }
    }

    val lyricsPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            songStudioViewModel.importLyricsUri(uri)
        }
    }

    PitchMeterScreen(
        uiState = uiState,
        songStudioUiState = songStudioUiState,
        history = historyState,
        hasAudioPermission = hasAudioPermission,
        onStart = {
            if (hasAudioPermission) {
                viewModel.startMetering()
            } else {
                pendingAction = PendingAudioAction.START_METER
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onPauseToggle = viewModel::togglePause,
        onSave = viewModel::stopMetering,
        onDiscard = viewModel::discardMetering,
        onRestart = {
            if (hasAudioPermission) {
                viewModel.restartMetering()
            } else {
                pendingAction = PendingAudioAction.START_METER
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onDeleteSession = viewModel::deleteSession,
        onTogglePlayback = viewModel::togglePlayback,
        onToggleReplayWithAccompaniment = viewModel::setReplayWithAccompaniment,
        onModeSelected = viewModel::selectPracticeMode,
        onGuitarTuningSelected = viewModel::selectGuitarTuning,
        onGuitarStringSelected = viewModel::selectGuitarString,
        onToggleReferenceTone = viewModel::toggleReferenceTone,
        onSelectExercise = viewModel::selectExercise,
        onSelectExerciseRoot = viewModel::selectExerciseRoot,
        onToggleVocalExercise = viewModel::toggleVocalExercise,
        onToggleMetronome = viewModel::toggleMetronome,
        onMetronomeBpmChange = viewModel::setMetronomeBpm,
        onToggleMetronomeTimeSig = viewModel::toggleMetronomeTimeSignature,
        onResetVocalRange = viewModel::resetPersonalVocalRange,
        onSelectMicSensitivity = viewModel::selectMicSensitivity,
        onCalibrateMic = {
            if (hasAudioPermission) {
                viewModel.calibrateMicrophone()
            } else {
                pendingAction = PendingAudioAction.CALIBRATE_MIC
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onImportAudioClick = {
            audioPickerLauncher.launch(arrayOf("audio/*"))
        },
        onImportLyricsClick = {
            lyricsPickerLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
        },
        onSelectSong = songStudioViewModel::selectSong,
        onDeleteSong = songStudioViewModel::deleteSong,
        onSelectSeparationMode = songStudioViewModel::setSeparationMode,
        onToggleHardwareAccel = songStudioViewModel::setHardwareAcceleration,
        onStartSeparation = songStudioViewModel::startVocalSeparation,
        onCancelSeparation = songStudioViewModel::cancelSeparation,
        onClearOriginalCache = songStudioViewModel::clearOriginalCache,
        onExportAudio = songStudioViewModel::exportAudio,
        onSongTogglePlayPause = songStudioViewModel::togglePlayPause,
        onSongSeekTo = songStudioViewModel::seekTo,
        onSongVocalVolumeChange = songStudioViewModel::setVocalVolume,
        onSongAccompVolumeChange = songStudioViewModel::setAccompanimentVolume,
        onSongApplyPreset = songStudioViewModel::applyPreset,
        onSongSemitoneShiftChange = songStudioViewModel::setSemitoneShift,
        onSongPlaybackSpeedChange = songStudioViewModel::setPlaybackSpeed,
        onSongResetTempoPitch = songStudioViewModel::resetTempoAndPitch,
        onSongToggleAbLoop = songStudioViewModel::toggleAbLoopPoint,
        onSongToggleOctaveFlexible = songStudioViewModel::setOctaveFlexible,
        onSongSelectMicSensitivity = songStudioViewModel::setMicSensitivity,
        onSongLatencyOffsetChange = songStudioViewModel::setLatencyOffsetMs,
        onSongPracticeIssueSpot = songStudioViewModel::practiceIssueSpot,
        onSongStartPractice = {
            if (hasAudioPermission) {
                songStudioViewModel.startFollowAlongPractice()
            } else {
                pendingAction = PendingAudioAction.START_FOLLOW_ALONG
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onSongStopPractice = songStudioViewModel::stopFollowAlongPractice,
        onSongDismissBanner = songStudioViewModel::dismissBanner,
    )
}
