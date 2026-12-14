/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
)

package com.metrolist.android.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.metrolist.android.LocalMiniPlayerBottomInset
import com.metrolist.android.fork.ForkUpdater
import com.metrolist.android.localmusic.DeviceMusic
import com.metrolist.android.playback.LocalPlayerConnection
import com.metrolist.android.utils.startActivitySafely
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.add_to_queue
import com.metrolist.shared.generated.resources.back
import com.metrolist.shared.generated.resources.device_music
import com.metrolist.shared.generated.resources.device_music_empty
import com.metrolist.shared.generated.resources.device_music_grant_permission
import com.metrolist.shared.generated.resources.device_music_open_settings
import com.metrolist.shared.generated.resources.device_music_permission_description
import com.metrolist.shared.generated.resources.device_music_permission_title
import com.metrolist.shared.generated.resources.device_music_rescan
import com.metrolist.shared.generated.resources.more
import com.metrolist.shared.generated.resources.play_next
import com.metrolist.shared.generated.resources.updates_check
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.ui.components.RefreshIndicator
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.screens.PlaylistContent
import com.metrolist.shared.ui.screens.playlistContentText
import com.metrolist.shared.ui.tv.tvFocusHighlight
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import android.provider.Settings as AndroidSettings

@Composable
fun DeviceMusicScreen(onBackClick: () -> Unit = {}) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val playerConnection = LocalPlayerConnection.current
    val scope = rememberCoroutineScope()
    val miniPlayerInset = LocalMiniPlayerBottomInset.current
    val currentSong by playerConnection?.currentSong?.collectAsState(initial = null)
        ?: remember { mutableStateOf(null) }
    val isPlaying by playerConnection?.isPlaying?.collectAsState()
        ?: remember { mutableStateOf(false) }

    val title = stringResource(Res.string.device_music)
    var hasPermission by remember { mutableStateOf(DeviceMusic.hasPermission(context)) }
    var permissionAsked by remember { mutableStateOf(false) }
    val scannedSongs by DeviceMusic.songs.collectAsState()
    var scanning by remember { mutableStateOf(false) }
    var menuSongId by remember { mutableStateOf<String?>(null) }

    fun rescan() {
        if (scanning) return
        scanning = true
        scope.launch {
            try {
                DeviceMusic.scan(context)
            } finally {
                scanning = false
            }
        }
    }

    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionAsked = true
            hasPermission = granted
            if (granted) rescan()
        }

    // Pick up a permission granted from system settings, and files added while Metrolist was in the background.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val granted = DeviceMusic.hasPermission(context)
            val newlyGranted = granted && !hasPermission
            hasPermission = granted
            if (granted && (newlyGranted || DeviceMusic.songs.value == null)) rescan()
        }
    }

    val songs = scannedSongs.orEmpty()

    fun playFrom(song: SongItem) {
        val index = songs.indexOfFirst { it.id == song.id }
        if (index >= 0) playerConnection?.playQueue(songs, index, title, finite = true)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.tvFocusHighlight(CircleShape),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(MetrolistIcons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.back))
                    }
                },
                actions = {
                    if (remember(context) { ForkUpdater.isEnabled(context) }) {
                        IconButton(
                            onClick = ForkUpdater::requestCheck,
                            modifier = Modifier.tvFocusHighlight(CircleShape),
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(MetrolistIcons.Outlined.Update, contentDescription = stringResource(Res.string.updates_check))
                        }
                    }
                    if (hasPermission) {
                        IconButton(
                            onClick = ::rescan,
                            enabled = !scanning,
                            modifier = Modifier.tvFocusHighlight(CircleShape),
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(MetrolistIcons.Outlined.Refresh, contentDescription = stringResource(Res.string.device_music_rescan))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { paddingValues ->
        when {
            !hasPermission -> {
                PermissionRequest(
                    modifier = Modifier.fillMaxSize().padding(paddingValues),
                    showSettings = permissionAsked,
                    onRequest = { permissionLauncher.launch(DeviceMusic.permission) },
                    onOpenSettings = {
                        context.startActivitySafely(
                            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                )
            }

            scannedSongs == null -> {
                Box(Modifier.fillMaxSize().padding(paddingValues), contentAlignment = Alignment.Center) {
                    LoadingIndicator(Modifier.size(48.dp))
                }
            }

            else -> {
                val pullToRefreshState = rememberPullToRefreshState()
                PullToRefreshBox(
                    isRefreshing = scanning,
                    onRefresh = ::rescan,
                    state = pullToRefreshState,
                    indicator = {
                        RefreshIndicator(
                            state = pullToRefreshState,
                            isRefreshing = scanning,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    PlaylistContent(
                        playlist =
                            PlaylistItem(
                                id = DeviceMusic.COLLECTION_TYPE,
                                title = title,
                                thumbnail = null,
                            ),
                        songs = songs,
                        fallbackIcon = MetrolistIcons.Outlined.PhoneAndroid,
                        text = playlistContentText(),
                        onPlayAll = {
                            if (songs.isNotEmpty()) playerConnection?.playQueue(songs, 0, title, finite = true)
                        },
                        onShuffle = {
                            if (songs.isNotEmpty()) playerConnection?.shuffleQueue(songs, title, finite = true)
                        },
                        onTrackClick = { song, _ -> playFrom(song) },
                        onTrackMenuClick = { song, _ -> menuSongId = song.id },
                        trackTrailingContent = { song, _ ->
                            Box {
                                IconButton(
                                    onClick = { menuSongId = song.id },
                                    shapes = IconButtonDefaults.shapes(),
                                ) {
                                    Icon(MetrolistIcons.Default.MoreVert, stringResource(Res.string.more))
                                }
                                DropdownMenu(
                                    expanded = menuSongId == song.id,
                                    onDismissRequest = { menuSongId = null },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.play_next)) },
                                        onClick = {
                                            menuSongId = null
                                            playerConnection?.addToQueue(listOf(song), playNext = true)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.add_to_queue)) },
                                        onClick = {
                                            menuSongId = null
                                            playerConnection?.addToQueue(listOf(song), playNext = false)
                                        },
                                    )
                                }
                            }
                        },
                        emptyContent = {
                            Text(
                                text = stringResource(Res.string.device_music_empty),
                                modifier = Modifier.padding(16.dp),
                            )
                        },
                        contentPadding =
                            PaddingValues(
                                top = paddingValues.calculateTopPadding(),
                                bottom = paddingValues.calculateBottomPadding() + miniPlayerInset,
                            ),
                        currentSongId = currentSong?.id,
                        isPlaying = isPlaying,
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionRequest(
    modifier: Modifier,
    showSettings: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = modifier.padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            MetrolistIcons.Outlined.PhoneAndroid,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(Res.string.device_music_permission_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(Res.string.device_music_permission_description),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onRequest) {
            Text(stringResource(Res.string.device_music_grant_permission))
        }
        if (showSettings) {
            OutlinedButton(onClick = onOpenSettings) {
                Text(stringResource(Res.string.device_music_open_settings))
            }
        }
    }
}
