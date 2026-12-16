package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LocalMusicPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var hasPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.READ_MEDIA_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
        )
    }

    fun scan() {
        scanning = true
        scope.launch {
            tracks = withContext(Dispatchers.IO) { scanMediaStore(context) }
            scanning = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (granted) scan() else vm.toast("没有音频权限，可用导入方式添加")
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri -> readImported(context, uri) }
                }
                tracks = (imported + tracks).distinctBy { it.key }
                vm.toast("已导入 ${imported.size} 首")
            }
        }
    }

    LaunchedEffect(hasPermission) { if (hasPermission) scan() }
    val onMore = rememberTrackActionSheet(vm)

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "本地音乐") {
                GlassCircleButton(Icons.Outlined.Refresh, "重新扫描") {
                    if (hasPermission) scan()
                    else if (Build.VERSION.SDK_INT >= 33) {
                        scope.launch {
                            if (vm.confirmSystemFirstUse(SystemGates.MEDIA_AUDIO)) {
                                permissionLauncher.launch(
                                    Manifest.permission.READ_MEDIA_AUDIO)
                            } else vm.toast(systemGateDeclinedText(SystemGates.MEDIA_AUDIO))
                        }
                    }
                }
            }
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.FolderOpen, "导入音频文件", "从文件管理器选择 MP3/FLAC 等") {
                    scope.launch {
                        if (vm.confirmSystemFirstUse(SystemGates.STORAGE_FILES)) {
                            importLauncher.launch(arrayOf("audio/*"))
                        } else vm.toast(systemGateDeclinedText(SystemGates.STORAGE_FILES))
                    }
                }
                if (!hasPermission) {
                    EntryRow(Icons.Outlined.LibraryMusic, "扫描设备音乐", "需要音频读取权限") {
                        if (Build.VERSION.SDK_INT >= 33) {
                            scope.launch {
                                if (vm.confirmSystemFirstUse(SystemGates.MEDIA_AUDIO)) {
                                    permissionLauncher.launch(
                                        Manifest.permission.READ_MEDIA_AUDIO)
                                } else vm.toast(
                                    systemGateDeclinedText(SystemGates.MEDIA_AUDIO))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        when {
            scanning -> item { TrackSkeletonRows(rows = 5, label = "正在扫描本地音乐…") }
            tracks.isEmpty() -> item {
                EmptyState(
                    "没有本地歌曲", "扫描设备音乐，或导入音频文件。",
                    icon = Icons.Outlined.LibraryMusic, action = "导入音频文件",
                ) { importLauncher.launch(arrayOf("audio/*")) }
            }
            else -> {
                item {
                    PlayAllButton(tracks.size) { vm.player.playQueue(tracks, 0) }
                    Spacer(Modifier.height(16.dp))
                }
                trackRows(
                    tracks = tracks, coverOf = { vm.coverOf(it) },
                    isFavorite = { vm.store.isFavorite(it) }, keyPrefix = "local",
                    onPlay = { i -> tracks.getOrNull(i)?.let { vm.player.playClicked(tracks, it, i) } },
                    onToggleFavorite = { vm.store.toggleFavorite(it) },
                    onMore = onMore,
                )
            }
        }
    }
}

private fun scanMediaStore(context: android.content.Context): List<Track> {
    val result = mutableListOf<Track>()
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.ALBUM_ID,
    )
    try {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0",
            null,
            "${MediaStore.Audio.Media.TITLE} ASC",
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val albumIdIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val uri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                val albumId = cursor.getLong(albumIdIdx)
                val cover = ContentUris.withAppendedId(
                    Uri.parse("content://media/external/audio/albumart"), albumId)
                result.add(
                    Track(
                        id = "local-$id",
                        name = cursor.getString(titleIdx) ?: "未知歌曲",
                        artists = listOf(cursor.getString(artistIdx) ?: "未知歌手"),
                        album = cursor.getString(albumIdx) ?: "",
                        source = "local",
                        durationMs = cursor.getLong(durIdx),
                        coverUrl = cover.toString(),
                        localUri = uri.toString(),
                    )
                )
            }
        }
    } catch (e: Exception) { /* 无权限时返回空 */ }
    return result
}

private fun readImported(context: android.content.Context, uri: Uri): Track? {
    return try {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) { }
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(context, uri)
        val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
        val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
        val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0
        retriever.release()
        Track(
            id = "import-${uri.hashCode()}",
            name = title ?: uri.lastPathSegment ?: "导入的歌曲",
            artists = listOf(artist ?: "未知歌手"),
            album = album ?: "",
            source = "local",
            durationMs = duration,
            localUri = uri.toString(),
        )
    } catch (e: Exception) { null }
}
