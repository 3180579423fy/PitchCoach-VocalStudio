package com.pitchcoach.features.songstudio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pitchcoach.core.audio.AudioExportMode
import com.pitchcoach.core.pitch.FollowAlongScoreSummary
import com.pitchcoach.core.pitch.PitchIssueSpot
import com.pitchcoach.core.pitch.PitchMatchStatus
import com.pitchcoach.core.separation.SeparationMode
import com.pitchcoach.data.song.ImportedSong
import com.pitchcoach.data.song.MicSensitivityPreset
import com.pitchcoach.design.components.LevelBar
import com.pitchcoach.design.components.PitchTimelineCanvas
import kotlin.math.roundToInt

@Composable
fun SongStudioContent(
    uiState: SongStudioUiState,
    hasAudioPermission: Boolean,
    onImportAudioClick: () -> Unit,
    onImportLyricsClick: () -> Unit,
    onSelectSong: (ImportedSong) -> Unit,
    onDeleteSong: (String) -> Unit,
    onSelectSeparationMode: (SeparationMode) -> Unit,
    onToggleHardwareAccel: (Boolean) -> Unit,
    onStartSeparation: () -> Unit,
    onCancelSeparation: () -> Unit,
    onClearOriginalCache: (String) -> Unit,
    onExportAudio: (AudioExportMode) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onVocalVolumeChange: (Float) -> Unit,
    onAccompVolumeChange: (Float) -> Unit,
    onApplyPreset: (MixerPreset) -> Unit,
    onSemitoneShiftChange: (Int) -> Unit,
    onPlaybackSpeedChange: (Float) -> Unit,
    onResetTempoPitch: () -> Unit,
    onToggleAbLoop: () -> Unit,
    onToggleOctaveFlexible: (Boolean) -> Unit,
    onSelectMicSensitivity: (MicSensitivityPreset) -> Unit,
    onLatencyOffsetChange: (Int) -> Unit,
    onPracticeIssueSpot: (PitchIssueSpot) -> Unit,
    onStartPractice: () -> Unit,
    onStopPractice: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Header + Import Action
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "AI VOCAL STUDIO · 64-BIT OFFLINE",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "人声分离与跟唱",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Button(
                    onClick = onImportAudioClick,
                    enabled = !uiState.isImporting && !uiState.isSeparating,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.onBackground,
                        contentColor = MaterialTheme.colorScheme.background,
                    ),
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("导入音乐")
                }
            }
        }

        // Status / Info Banner
        item {
            AnimatedVisibility(visible = uiState.statusBanner != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = uiState.statusBanner.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismissBanner, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "关闭提示",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        if (uiState.isImporting) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("正在解码音频为 44.1kHz 立体声… ${(uiState.importProgress * 100).roundToInt()}%")
                        LinearProgressIndicator(
                            progress = { uiState.importProgress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                        )
                    }
                }
            }
        }

        if (uiState.songs.isEmpty()) {
            item {
                EmptySongLibraryCard(onImportAudioClick = onImportAudioClick)
            }
        } else {
            item {
                SongLibraryStrip(
                    songs = uiState.songs,
                    selectedSongId = uiState.selectedSong?.id,
                    onSelectSong = onSelectSong,
                    onDeleteSong = onDeleteSong,
                )
            }
        }

        val song = uiState.selectedSong
        if (song != null) {
            // 1. Offline AI Vocal Separation + Export Card
            item {
                VocalSeparationCard(
                    song = song,
                    isSeparating = uiState.isSeparating,
                    separatingSongId = uiState.separatingSongId,
                    separatingSongTitle = uiState.separatingSongTitle,
                    separationMode = uiState.separationMode,
                    isExporting = uiState.isExporting,
                    useHardwareAccel = uiState.useHardwareAcceleration,
                    progress = uiState.separationProgress,
                    statusText = uiState.separationStatusText,
                    onSelectSeparationMode = onSelectSeparationMode,
                    onToggleHardwareAccel = onToggleHardwareAccel,
                    onStartSeparation = onStartSeparation,
                    onCancelSeparation = onCancelSeparation,
                    onClearOriginalCache = { onClearOriginalCache(song.id) },
                    onExportAudio = onExportAudio,
                )
            }

            // 2. Dual-Track Mixer, Pitch Shift, Tempo & AB Loop Card
            item {
                DualTrackMixerCard(
                    song = song,
                    uiState = uiState,
                    onTogglePlayPause = onTogglePlayPause,
                    onSeekTo = onSeekTo,
                    onVocalVolumeChange = onVocalVolumeChange,
                    onAccompVolumeChange = onAccompVolumeChange,
                    onApplyPreset = onApplyPreset,
                    onSemitoneShiftChange = onSemitoneShiftChange,
                    onPlaybackSpeedChange = onPlaybackSpeedChange,
                    onResetTempoPitch = onResetTempoPitch,
                    onToggleAbLoop = onToggleAbLoop,
                )
            }

            // 3. Lyrics + Dual-Dimension Pitch/Loudness + Follow-Along Practice
            item {
                FollowAlongPracticeCard(
                    song = song,
                    uiState = uiState,
                    hasAudioPermission = hasAudioPermission,
                    onImportLyricsClick = onImportLyricsClick,
                    onToggleOctaveFlexible = onToggleOctaveFlexible,
                    onSelectMicSensitivity = onSelectMicSensitivity,
                    onLatencyOffsetChange = onLatencyOffsetChange,
                    onStartPractice = onStartPractice,
                    onStopPractice = onStopPractice,
                )
            }

            // 4. Score Report + Top 3 Off-Pitch Jump-to-AB-Loop Spots
            uiState.lastScoreSummary?.let { summary ->
                item {
                    FollowAlongScoreCard(
                        summary = summary,
                        issueSpots = uiState.worstIssueSpots,
                        onPracticeIssueSpot = onPracticeIssueSpot,
                    )
                }
            }
        }

        item { Spacer(Modifier.height(14.dp)) }
    }
}

@Composable
private fun EmptySongLibraryCard(onImportAudioClick: () -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                modifier = Modifier.size(56.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Text(
                text = "导入一首歌曲开始分离与练唱",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "支持 MP3 / WAV / M4A / FLAC / OGG。内置离线 UVR MDX-Net 64位 AI 模型，手机本地即可后台分离人声与伴奏、升降调/变速、同步歌词、导出成品并边录边唱打分。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onImportAudioClick,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            ) {
                Icon(Icons.Rounded.FileUpload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("选择手机里的音乐文件")
            }
        }
    }
}

@Composable
private fun SongLibraryStrip(
    songs: List<ImportedSong>,
    selectedSongId: String?,
    onSelectSong: (ImportedSong) -> Unit,
    onDeleteSong: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "已导入曲库 (${songs.size})",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            songs.forEach { song ->
                val selected = song.id == selectedSongId
                Surface(
                    onClick = { onSelectSong(song) },
                    shape = RoundedCornerShape(16.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.onBackground
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                    },
                    contentColor = if (selected) {
                        MaterialTheme.colorScheme.background
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.width(142.dp)) {
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${formatTimeMs(song.durationMs)} · ${song.separationModeLabel?.let { "已分离·$it" } ?: "未分离"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.78f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                            )
                        }
                        IconButton(
                            onClick = { onDeleteSong(song.id) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "删除歌曲",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VocalSeparationCard(
    song: ImportedSong,
    isSeparating: Boolean,
    separatingSongId: String?,
    separatingSongTitle: String?,
    separationMode: SeparationMode,
    isExporting: Boolean,
    useHardwareAccel: Boolean,
    progress: Float,
    statusText: String,
    onSelectSeparationMode: (SeparationMode) -> Unit,
    onToggleHardwareAccel: (Boolean) -> Unit,
    onStartSeparation: () -> Unit,
    onCancelSeparation: () -> Unit,
    onClearOriginalCache: () -> Unit,
    onExportAudio: (AudioExportMode) -> Unit,
) {
    val isSeparatingOtherSong = isSeparating && separatingSongId != null && separatingSongId != song.id

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (song.isSeparated) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                    )
                    Column {
                        Text(
                            text = if (song.isSeparated) {
                                "AI 人声与伴奏已分离（${song.separationModeLabel ?: "双轨"}）"
                            } else {
                                "离线 AI 人声与伴奏分离"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (song.isSeparated) {
                                "仅保留纯净人声与伴奏双轨，支持混音、练唱与导出"
                            } else {
                                "支持熄屏后台分离，通知栏实时显示进度"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!isSeparating) {
                    if (song.isSeparated) {
                        if (song.hasOriginalCache) {
                            TextButton(onClick = onStartSeparation) { Text("重新分离") }
                        }
                    } else if (song.hasOriginalCache) {
                        Button(
                            onClick = onStartSeparation,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text("开始分离")
                        }
                    }
                }
            }

            // Separation Mode Selector (Dual-HQ vs Fast Vocal)
            if (!isSeparating && song.hasOriginalCache) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SeparationMode.entries.forEach { mode ->
                            val selected = mode == separationMode
                            Surface(
                                onClick = { onSelectSeparationMode(mode) },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (mode == SeparationMode.DUAL_HQ) {
                                            "双模型直出 · 伴奏无毛躁"
                                        } else {
                                            "单模型 · 约 35 秒快速出轨"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = separationMode.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // NNAPI hardware acceleration option
            if (!isSeparating && song.hasOriginalCache) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "NNAPI 硬件加速（实验性，异常时自动回落 CPU）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = useHardwareAccel,
                        onCheckedChange = onToggleHardwareAccel,
                    )
                }
            }

            if (isSeparating) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isSeparatingOtherSong && !separatingSongTitle.isNullOrBlank()) {
                        Text(
                            text = "后台正在分离另一首歌曲：「$separatingSongTitle」",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = statusText.ifBlank { "正在分离…" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${(progress * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(CircleShape),
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onCancelSeparation) {
                            Text("取消分离", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // Export separated / custom mix WAV to Music/PitchCoach/ + optional cache cleanup
            if (song.isSeparated && !isSeparating) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AudioExportMode.entries.forEach { mode ->
                        FilledTonalButton(
                            onClick = { onExportAudio(mode) },
                            enabled = !isExporting,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(mode.label, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (song.hasOriginalCache && song.originalCacheBytes > 0L) {
                        val cacheMb = (song.originalCacheBytes / (1024.0 * 1024.0)).roundToInt().coerceAtLeast(1)
                        FilledTonalButton(
                            onClick = onClearOriginalCache,
                            enabled = !isExporting,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("清理原曲缓存 (~${cacheMb}MB)", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (!song.hasOriginalCache) {
                    Text(
                        text = "已清理原曲缓存，仅保留纯人声与纯伴奏双轨以节省手机空间",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun DualTrackMixerCard(
    song: ImportedSong,
    uiState: SongStudioUiState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onVocalVolumeChange: (Float) -> Unit,
    onAccompVolumeChange: (Float) -> Unit,
    onApplyPreset: (MixerPreset) -> Unit,
    onSemitoneShiftChange: (Int) -> Unit,
    onPlaybackSpeedChange: (Float) -> Unit,
    onResetTempoPitch: () -> Unit,
    onToggleAbLoop: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "双轨混音台 · 升降调与变速",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "${formatTimeMs(uiState.positionMs)} / ${formatTimeMs(uiState.durationMs)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Slider(
                value = if (uiState.durationMs > 0L) {
                    (uiState.positionMs.toFloat() / uiState.durationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                },
                onValueChange = { frac -> onSeekTo((frac * uiState.durationMs).toLong()) },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onTogglePlayPause,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.onBackground,
                        contentColor = MaterialTheme.colorScheme.background,
                    ),
                ) {
                    Icon(
                        if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (uiState.isPlaying) "暂停试听" else "播放试听")
                }

                val abLabel = when {
                    uiState.loopStartMs == null -> "设 A 点复读"
                    uiState.loopEndMs == null -> "A:${formatTimeMs(uiState.loopStartMs)} · 设 B 点"
                    else -> "AB 循环中 (点取消)"
                }
                FilledTonalButton(
                    onClick = onToggleAbLoop,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Rounded.Repeat, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(abLabel, maxLines = 1)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

            if (!song.isSeparated) {
                Text(
                    text = "提示：当前播放未分离原曲。点击上方「开始分离」后，下方两个滑块即可独立调节人声与伴奏大小。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MixerPreset.entries.forEach { preset ->
                    val active = song.isSeparated &&
                        kotlin.math.abs(uiState.vocalVolume - preset.vocalGain) < 0.04f &&
                        kotlin.math.abs(uiState.accompanimentVolume - preset.accompGain) < 0.04f
                    Surface(
                        onClick = { if (song.isSeparated) onApplyPreset(preset) },
                        shape = CircleShape,
                        color = if (active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (song.isSeparated) 0.7f else 0.35f)
                        },
                        contentColor = if (active) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            VolumeControlSlider(
                title = "人声音量（原唱）",
                value = uiState.vocalVolume,
                enabled = song.isSeparated,
                accentColor = MaterialTheme.colorScheme.primary,
                onValueChange = onVocalVolumeChange,
            )

            VolumeControlSlider(
                title = "伴奏音量（乐器背景）",
                value = uiState.accompanimentVolume,
                enabled = song.isSeparated,
                accentColor = MaterialTheme.colorScheme.secondary,
                onValueChange = onAccompVolumeChange,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

            // Pitch Shift (±6 semitones) + Speed (0.7x - 1.2x)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "升降调（音高曲线同步平移）",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val rec = uiState.recommendedSemitoneShift
                    if (rec != null && rec != uiState.semitoneShift) {
                        TextButton(
                            onClick = { onSemitoneShiftChange(rec) },
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                text = "贴合你的音域：建议 ${if (rec > 0) "升 +$rec" else "降 $rec"} 半音（点此应用）",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = { onSemitoneShiftChange(uiState.semitoneShift - 1) },
                        enabled = uiState.semitoneShift > -6,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Rounded.Remove, contentDescription = "降半音", modifier = Modifier.size(18.dp))
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = when {
                                uiState.semitoneShift == 0 -> "原调"
                                uiState.semitoneShift > 0 -> "+${uiState.semitoneShift} 半音"
                                else -> "${uiState.semitoneShift} 半音"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                    IconButton(
                        onClick = { onSemitoneShiftChange(uiState.semitoneShift + 1) },
                        enabled = uiState.semitoneShift < 6,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "升半音", modifier = Modifier.size(18.dp))
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("练唱语速（变速不变调）", style = MaterialTheme.typography.labelLarge)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "%.2fx".format(uiState.playbackSpeed),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (uiState.semitoneShift != 0 || kotlin.math.abs(uiState.playbackSpeed - 1.0f) > 0.01f) {
                            TextButton(
                                onClick = onResetTempoPitch,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text("还原", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                Slider(
                    value = uiState.playbackSpeed,
                    onValueChange = onPlaybackSpeedChange,
                    valueRange = 0.70f..1.20f,
                    steps = 9,
                )
            }
        }
    }
}

@Composable
private fun VolumeControlSlider(
    title: String,
    value: Float,
    enabled: Boolean,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "${(value * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = if (enabled) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1.5f,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
            ),
        )
    }
}

@Composable
private fun FollowAlongPracticeCard(
    song: ImportedSong,
    uiState: SongStudioUiState,
    hasAudioPermission: Boolean,
    onImportLyricsClick: () -> Unit,
    onToggleOctaveFlexible: (Boolean) -> Unit,
    onSelectMicSensitivity: (MicSensitivityPreset) -> Unit,
    onLatencyOffsetChange: (Int) -> Unit,
    onStartPractice: () -> Unit,
    onStopPractice: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "音高·音量双维曲线与跟唱",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (song.isSeparated) {
                            "蓝线：原唱人声 · 彩线粗细与底波：你的音准与气息"
                        } else {
                            "分离人声后音高曲线更纯净准确"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = onImportLyricsClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Lyrics, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (uiState.lyrics.isEmpty()) "导入歌词" else "换歌词", style = MaterialTheme.typography.labelMedium)
                    }
                    if (uiState.isPracticing) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = "${uiState.liveScore} 分",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            // Synced .lrc Lyrics Banner
            if (uiState.lyrics.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = uiState.currentLyricText ?: "♪ 间奏 / 等待人声进入 ♪",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                        uiState.nextLyricText?.let { next ->
                            Text(
                                text = next,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (uiState.isAnalyzingPitch) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "提取人声音高曲线… ${(uiState.pitchAnalysisProgress * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    LinearProgressIndicator(
                        progress = { uiState.pitchAnalysisProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            PitchTimelineCanvas(
                referencePoints = uiState.referencePitchPoints,
                userPoints = uiState.liveUserPitchPoints,
                currentTimeMs = uiState.positionMs,
                referenceSemitoneShift = uiState.semitoneShift,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PitchReadoutBox(
                    title = if (uiState.semitoneShift == 0) "原唱人声" else "目标音高(${if (uiState.semitoneShift > 0) "+${uiState.semitoneShift}" else "${uiState.semitoneShift}"})",
                    noteLabel = uiState.currentRefNoteLabel,
                    subText = "${uiState.currentRefFreqText} · ${uiState.currentRefDbText}",
                    loudnessPercent = uiState.currentRefLoudnessPercent,
                    accentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                val userAccent = when (uiState.liveMatchStatus) {
                    PitchMatchStatus.IN_TUNE -> MaterialTheme.colorScheme.secondary
                    PitchMatchStatus.FLAT -> MaterialTheme.colorScheme.tertiary
                    PitchMatchStatus.SHARP, PitchMatchStatus.CLOSE -> Color(0xFFF59E0B)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                PitchReadoutBox(
                    title = "我的人声",
                    noteLabel = uiState.liveUserNoteLabel,
                    subText = "${uiState.liveUserFreqText} · ${uiState.liveUserDbText}",
                    loudnessPercent = uiState.liveUserLoudnessPercent,
                    accentColor = userAccent,
                    modifier = Modifier.weight(1f),
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        if (uiState.isPracticing) Icons.Rounded.GraphicEq else Icons.Rounded.Headphones,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.liveFeedbackHint,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        if (uiState.isPracticing) {
                            Text(
                                text = "与目标音高偏差：${uiState.liveCentsDiffText}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("允许差八度跟唱匹配", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "男女声跨八度翻唱时，按同音名折算音准分",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = uiState.octaveFlexible,
                    onCheckedChange = onToggleOctaveFlexible,
                )
            }

            // Shared microphone sensitivity selector (synced with Pitch Meter calibration)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("收音灵敏度", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = "底噪：${uiState.micConfig.noiseFloorDbText}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MicSensitivityPreset.entries.forEach { preset ->
                        val selected = uiState.micConfig.preset == preset
                        Surface(
                            onClick = { onSelectMicSensitivity(preset) },
                            shape = CircleShape,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            // Recording/Bluetooth Latency Calibration Slider (-200ms .. +200ms)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("录放延迟校准（蓝牙耳机/机型补偿）", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = "${if (uiState.latencyOffsetMs >= 0) "+" else ""}${uiState.latencyOffsetMs} ms",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Slider(
                    value = uiState.latencyOffsetMs.toFloat(),
                    onValueChange = { onLatencyOffsetChange(it.roundToInt()) },
                    valueRange = -200f..200f,
                )
            }

            if (!uiState.isPracticing) {
                Button(
                    onClick = onStartPractice,
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(vertical = 14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (hasAudioPermission) "开始边录边唱（双轨音准对比）" else "授权麦克风并开始跟唱",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                Button(
                    onClick = onStopPractice,
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(vertical = 14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "结束跟唱 · 保存录音并生成评分",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun PitchReadoutBox(
    title: String,
    noteLabel: String,
    subText: String,
    loudnessPercent: Int,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = noteLabel,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = accentColor,
                maxLines = 1,
            )
            Text(
                text = subText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            LevelBar(percent = loudnessPercent, color = accentColor)
        }
    }
}

@Composable
private fun FollowAlongScoreCard(
    summary: FollowAlongScoreSummary,
    issueSpots: List<PitchIssueSpot>,
    onPracticeIssueSpot: (PitchIssueSpot) -> Unit,
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "本次跟唱音准报告",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = "${summary.score} / 100 分",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                ScoreStatPill("准音率", "${(summary.inTuneRate * 100).roundToInt()}%")
                ScoreStatPill("偏高率", "${(summary.sharpRate * 100).roundToInt()}%")
                ScoreStatPill("偏低率", "${(summary.flatRate * 100).roundToInt()}%")
                ScoreStatPill("平均偏差", "%.0f c".format(summary.averageAbsCents))
            }

            if (issueSpots.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.16f))
                Text(
                    text = "重点跑调乐句（点击直接跳回 AB 循环重练）：",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    issueSpots.forEach { spot ->
                        Surface(
                            onClick = { onPracticeIssueSpot(spot) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = spot.summaryText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = if (spot.isSharp) Color(0xFFD97706) else MaterialTheme.colorScheme.tertiary,
                                )
                                Text(
                                    text = "AB 重练 →",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScoreStatPill(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f),
        )
    }
}

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}
