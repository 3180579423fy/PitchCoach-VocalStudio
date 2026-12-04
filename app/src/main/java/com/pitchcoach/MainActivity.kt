package com.pitchcoach

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pitchcoach.data.repository.FilePracticeSessionRepository
import com.pitchcoach.data.song.FollowAlongMetaStore
import com.pitchcoach.data.song.MicCalibrationStore
import com.pitchcoach.data.song.SongLibraryRepository
import com.pitchcoach.data.song.VocalRangeStore
import com.pitchcoach.design.theme.PitchCoachTheme
import com.pitchcoach.features.pitchmeter.PitchMeterRoute
import com.pitchcoach.features.pitchmeter.PitchMeterViewModel
import com.pitchcoach.features.songstudio.SongStudioViewModel
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PitchCoachTheme {
                val context = LocalContext.current
                val appContext = context.applicationContext
                val sessionsDir = remember(appContext) { File(appContext.filesDir, "practice-sessions") }
                val sharedRepository = remember(sessionsDir) { FilePracticeSessionRepository(sessionsDir) }
                val songRepository = remember(appContext) { SongLibraryRepository(File(appContext.filesDir, "songs")) }
                val followAlongMetaStore = remember(sessionsDir) { FollowAlongMetaStore(sessionsDir) }
                val vocalRangeStore = remember(appContext) { VocalRangeStore(File(appContext.filesDir, "vocal_range.properties")) }
                val micCalibrationStore = remember(appContext) { MicCalibrationStore(File(appContext.filesDir, "mic_calibration.properties")) }

                val viewModel: PitchMeterViewModel = viewModel(
                    factory = PitchMeterViewModel.factory(
                        context = appContext,
                        sharedRepository = sharedRepository,
                        songRepository = songRepository,
                        followAlongMetaStore = followAlongMetaStore,
                        vocalRangeStore = vocalRangeStore,
                        micCalibrationStore = micCalibrationStore,
                    ),
                )
                val songStudioViewModel: SongStudioViewModel = viewModel(
                    factory = SongStudioViewModel.factory(
                        context = appContext,
                        sessionRepository = sharedRepository,
                        songRepository = songRepository,
                        followAlongMetaStore = followAlongMetaStore,
                        vocalRangeStore = vocalRangeStore,
                        micCalibrationStore = micCalibrationStore,
                    ),
                )
                PitchMeterRoute(
                    viewModel = viewModel,
                    songStudioViewModel = songStudioViewModel,
                )
            }
        }
    }
}
