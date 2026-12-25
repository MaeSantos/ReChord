package com.music.bitchord.ui.components

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.LocalLyricsSaver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.tags.LocalTagStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dialog for saving resolved lyrics for a local audio track as synced `.lrc`,
 * plain `.txt` sidecar, or embedded container metadata.
 */
@Composable
internal fun SaveLocalLyricsDialog(
    song: Song,
    onDismiss: () -> Unit,
    onNotice: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember(song.videoId) { mutableStateOf(true) }
    var busy by remember(song.videoId) { mutableStateOf(false) }
    var prepared by remember(song.videoId) { mutableStateOf<LocalLyricsSaver.PreparedLyrics?>(null) }
    var pendingSafContent by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSafExt by rememberSaveable { mutableStateOf("lrc") }
    val isCueSlice = remember(song.videoId, song.localPath, song.localUri) {
        LocalLyricsSaver.isCueVirtualSlice(song)
    }

    LaunchedEffect(song.videoId) {
        loading = true
        prepared = LocalLyricsSaver.resolveForSong(context, song)
        loading = false
    }

    val createLrcLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val content = pendingSafContent
        pendingSafContent = null
        if (uri == null || content == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val ok = withContext(Dispatchers.IO) { LocalLyricsSaver.writeToUri(context, uri, content) }
            busy = false
            if (ok) {
                onNotice(context.getString(R.string.local_lyrics_saved_sidecar, pendingSafExt))
                onDismiss()
            } else {
                Toast.makeText(context, R.string.local_lyrics_save_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val createTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = pendingSafContent
        pendingSafContent = null
        if (uri == null || content == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val ok = withContext(Dispatchers.IO) { LocalLyricsSaver.writeToUri(context, uri, content) }
            busy = false
            if (ok) {
                onNotice(context.getString(R.string.local_lyrics_saved_sidecar, pendingSafExt))
                onDismiss()
            } else {
                Toast.makeText(context, R.string.local_lyrics_save_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun runEmbed(afterGrant: Boolean) {
        val lyrics = prepared ?: return
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                LocalLyricsSaver.embedIntoFile(context, song, lyrics, afterSystemGrant = afterGrant)
            }
            busy = false
            when (result) {
                is LocalTagStorage.CommitResult.Committed -> {
                    onNotice(context.getString(R.string.local_lyrics_embedded))
                    onDismiss()
                }
                is LocalTagStorage.CommitResult.NeedsWritePermission -> {
                    Toast.makeText(context, R.string.local_lyrics_save_failed, Toast.LENGTH_SHORT).show()
                }
                is LocalTagStorage.CommitResult.Failed -> {
                    Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val writePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK) {
            runEmbed(afterGrant = true)
        } else {
            Toast.makeText(context, R.string.local_lyrics_save_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun startEmbed() {
        val lyrics = prepared ?: return
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                LocalLyricsSaver.embedIntoFile(context, song, lyrics, afterSystemGrant = false)
            }
            busy = false
            when (result) {
                is LocalTagStorage.CommitResult.Committed -> {
                    onNotice(context.getString(R.string.local_lyrics_embedded))
                    onDismiss()
                }
                is LocalTagStorage.CommitResult.NeedsWritePermission -> {
                    writePermissionLauncher.launch(IntentSenderRequest.Builder(result.intentSender).build())
                }
                is LocalTagStorage.CommitResult.Failed -> {
                    Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun saveSidecar(extension: String, content: String) {
        scope.launch {
            busy = true
            val direct = withContext(Dispatchers.IO) {
                LocalLyricsSaver.writeSidecarDirect(song, extension, content)
            }
            busy = false
            if (direct != null) {
                onNotice(context.getString(R.string.local_lyrics_saved_sidecar, extension))
                onDismiss()
            } else {
                pendingSafContent = content
                pendingSafExt = extension
                val filename = LocalLyricsSaver.sidecarFilename(song, extension)
                if (extension.equals("lrc", ignoreCase = true)) {
                    createLrcLauncher.launch(filename)
                } else {
                    createTxtLauncher.launch(filename)
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                text = stringResource(R.string.local_save_lyrics),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                when {
                    loading || busy -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = stringResource(
                                    if (loading) R.string.local_lyrics_loading else R.string.local_lyrics_saving,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    prepared == null -> {
                        Text(
                            text = stringResource(R.string.local_lyrics_unavailable),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    else -> {
                        val data = prepared!!
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        SaveLyricsOptionRow(
                            icon = Icons.Rounded.Subtitles,
                            title = stringResource(R.string.local_lyrics_save_lrc),
                            subtitle = if (data.isSynced) {
                                stringResource(R.string.local_lyrics_save_lrc_subtitle)
                            } else {
                                stringResource(R.string.local_lyrics_no_synced_available)
                            },
                            enabled = data.isSynced,
                            onClick = { data.sidecarLrcText?.let { saveSidecar("lrc", it) } },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        SaveLyricsOptionRow(
                            icon = Icons.AutoMirrored.Rounded.Notes,
                            title = stringResource(R.string.local_lyrics_save_txt),
                            subtitle = stringResource(R.string.local_lyrics_save_txt_subtitle),
                            enabled = true,
                            onClick = { saveSidecar("txt", data.plainText) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        SaveLyricsOptionRow(
                            icon = Icons.Rounded.AudioFile,
                            title = stringResource(R.string.local_lyrics_embed_file),
                            subtitle = if (isCueSlice) {
                                stringResource(R.string.local_lyrics_embed_cue_disabled)
                            } else {
                                stringResource(R.string.local_lyrics_embed_file_subtitle)
                            },
                            enabled = !isCueSlice,
                            onClick = { startEmbed() },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text(stringResource(R.string.cancel), maxLines = 1, softWrap = false)
            }
        },
    )
}

@Composable
private fun SaveLyricsOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
