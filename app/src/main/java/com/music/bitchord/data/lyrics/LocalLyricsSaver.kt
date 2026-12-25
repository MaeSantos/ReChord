package com.music.bitchord.data.lyrics

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.AudioFileFormats
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.tags.ExtraTagPayload
import com.music.bitchord.data.tags.LocalTagStorage
import com.music.bitchord.data.tags.TagWriteFailureReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Resolves and persists lyrics for local device tracks in three formats:
 * 1. Synced `.lrc` sidecar file alongside the audio file (or via SAF `CreateDocument`)
 * 2. Plain `.txt` sidecar file (timestamps stripped)
 * 3. Embedded container metadata (FLAC / M4A / MP4 / MKV / OGG / OPUS / MP3) via [LocalTagStorage]
 */
internal object LocalLyricsSaver {

    const val MAX_LYRICS_CHARS = 64_000
    private const val LOOKUP_TIMEOUT_MS = 20_000L

    data class PreparedLyrics(
        val syncedLrc: String?,
        val enhancedLrc: String?,
        val plainText: String,
        val sourceLabel: String,
        /** Raw local `.lrc` text when loaded from disk, preserving headers & word timings on sidecar save. */
        val rawSyncedSidecar: String? = null,
    ) {
        val isSynced: Boolean get() = !syncedLrc.isNullOrBlank()
        val sidecarLrcText: String? get() = rawSyncedSidecar ?: syncedLrc
        val embedText: String get() = syncedLrc ?: plainText
    }

    /** True when the song is a virtual `.cue` sheet slice sharing a single container file. */
    fun isCueVirtualSlice(song: Song): Boolean {
        val path = song.localPath.orEmpty()
        val uri = song.localUri.orEmpty()
        return path.contains("#cue:", ignoreCase = true) ||
            uri.contains("#cue:", ignoreCase = true) ||
            song.videoId.contains("#cue:", ignoreCase = true)
    }

    /** Formats plain lyrics (no timestamps) from parsed [LyricLine]s. */
    fun formatPlainText(lines: List<LyricLine>): String {
        return lines
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .take(MAX_LYRICS_CHARS)
    }

    /** Formats synced `[mm:ss.xx]` LRC when lines contain timestamps; returns null if unsynced. */
    fun formatSyncedLrc(lines: List<LyricLine>): String? {
        if (lines.none { it.text.isNotBlank() } || lines.none { it.timeMs > 0L }) return null
        val lrc = lines.toLrc()
        if (lrc.isBlank() || lrc.length > MAX_LYRICS_CHARS) return null
        return lrc
    }

    /** Suggested sidecar filename (`<audio-basename>.<extension>`, or per-track title for CUE slices). */
    fun sidecarFilename(song: Song, extension: String): String {
        val cleanExt = extension.trimStart('.').lowercase()
        val sanitizedTitle = song.title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
        if (isCueVirtualSlice(song)) {
            val base = sanitizedTitle.ifEmpty { "track" }
            return "$base.$cleanExt"
        }
        val fromPath = song.localPath?.let { File(it).name }
            ?.substringBeforeLast('.', "")
            ?.takeIf { it.isNotBlank() }
        val base = fromPath ?: sanitizedTitle.ifEmpty { "lyrics" }
        return "$base.$cleanExt"
    }

    /**
     * Resolves lyrics for [song]: checks existing embedded/sidecar lyrics first,
     * then queries [LyricsRepository] using the user's configured sources.
     */
    suspend fun resolveForSong(context: Context, song: Song): PreparedLyrics? = withContext(Dispatchers.IO) {
        val localRaw = if (isCueVirtualSlice(song)) {
            null
        } else {
            val uri = song.localUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
                ?: song.localPath?.let { Uri.fromFile(File(it)) }
            EmbeddedLyrics.sidecar(song.localPath)
                ?: uri?.let { EmbeddedLyrics.read(context, it) }
                ?: readPlainTxtSidecar(song.localPath)
        }
        if (!localRaw.isNullOrBlank()) {
            val parsed = LrcLib.parseLrc(localRaw)
            if (parsed.any { it.text.isNotBlank() }) {
                val plain = formatPlainText(parsed)
                if (plain.isNotBlank()) {
                    val synced = formatSyncedLrc(parsed)
                    val enhanced = parsed.toEnhancedLrc()
                        .takeIf { synced != null && it.isNotBlank() && it.length <= MAX_LYRICS_CHARS * 2 }
                    return@withContext PreparedLyrics(
                        syncedLrc = synced,
                        enhancedLrc = enhanced,
                        plainText = plain,
                        sourceLabel = "Local",
                        rawSyncedSidecar = if (synced != null) localRaw.take(MAX_LYRICS_CHARS * 2) else null,
                    )
                }
            }
        }

        val sources = AppSettings.lyricsSources.value
        if (sources.isEmpty()) return@withContext null

        val found = try {
            withTimeoutOrNull(LOOKUP_TIMEOUT_MS) {
                LyricsRepository.lyrics(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.lyricsArtist(),
                    durationMs = song.durationMillis(),
                    album = song.albumName,
                    sources = sources,
                    order = AppSettings.lyricsSourceOrder.value,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return@withContext null

        if (found.lines.none { it.text.isNotBlank() }) return@withContext null
        val plain = formatPlainText(found.lines)
        if (plain.isBlank()) return@withContext null
        val synced = formatSyncedLrc(found.lines)
        val enhanced = found.lines.toEnhancedLrc()
            .takeIf { synced != null && it.isNotBlank() && it.length <= MAX_LYRICS_CHARS * 2 }

        PreparedLyrics(
            syncedLrc = synced,
            enhancedLrc = enhanced,
            plainText = plain,
            sourceLabel = found.source.label,
        )
    }

    /**
     * Attempts a direct sibling write next to [song.localPath]. Returns the written [File]
     * on success, or null when Scoped Storage blocks direct folder writes (caller should
     * fall back to `ActivityResultContracts.CreateDocument`).
     */
    fun writeSidecarDirect(song: Song, extension: String, content: String): File? {
        val path = song.localPath?.takeIf { it.isNotBlank() } ?: return null
        val audioFile = File(path)
        val parent = audioFile.parentFile ?: return null
        if (!parent.exists() || !parent.isDirectory || !parent.canWrite()) return null
        val target = File(parent, sidecarFilename(song, extension))
        val tmp = File(parent, ".${target.name}.rechord.${System.nanoTime()}.tmp")
        val bytes = content.toByteArray(Charsets.UTF_8)
        return runCatching {
            if (target.isFile && !target.readBytes().contentEquals(bytes)) {
                var backup = File(parent, "${target.name}.bak")
                var n = 1
                while (backup.exists()) backup = File(parent, "${target.name}.bak${n++}")
                target.copyTo(backup)
            }
            tmp.writeBytes(bytes)
            if (tmp.renameTo(target)) {
                target
            } else {
                // Atomic rename failed (e.g. FAT/exFAT overwrite restriction); write directly without pre-deleting.
                target.writeBytes(bytes)
                runCatching { tmp.delete() }
                target
            }
        }.onFailure {
            runCatching { tmp.delete() }
        }.getOrNull()
    }

    private fun readPlainTxtSidecar(path: String?): String? {
        if (path == null || path.contains("#cue:", ignoreCase = true)) return null
        val source = File(path)
        val parent = source.parentFile ?: return null
        val base = source.name.substringBeforeLast('.', source.name)
        val file = File(parent, "$base.txt")
        if (!file.isFile || file.length() !in 1..MAX_LYRICS_CHARS.toLong()) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Writes [content] to a user-selected SAF document [uri]. */
    fun writeToUri(context: Context, uri: Uri, content: String): Boolean = runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
        } != null
    }.getOrDefault(false)

    /**
     * Embeds [prepared] lyrics into [song]'s audio container using [LocalTagStorage].
     * Preserves all existing metadata tags and cover art. Refuses split `.cue` slices.
     */
    fun embedIntoFile(
        context: Context,
        song: Song,
        prepared: PreparedLyrics,
        afterSystemGrant: Boolean,
    ): LocalTagStorage.CommitResult {
        if (isCueVirtualSlice(song)) {
            return LocalTagStorage.CommitResult.Failed(
                reason = TagWriteFailureReason.UNSUPPORTED_LAYOUT,
                message = "Cannot embed lyrics into a split CUE slice; save a .lrc sidecar instead",
                canOfferAllFilesSettings = false,
            )
        }
        val ext = AudioFileFormats.extensionOf(song.localPath)
            .ifBlank { AudioFileFormats.extensionOf(song.localUri?.substringBefore('?')) }
            .ifBlank { null }
        val extras = ExtraTagPayload(
            plainLyrics = prepared.embedText,
            wordLyrics = prepared.enhancedLrc,
            preserveBlankTags = true,
        )
        return LocalTagStorage.rewriteAndCommit(
            context = context,
            song = song,
            extHint = ext,
            tags = null,
            afterSystemGrant = afterSystemGrant,
            extras = extras,
        )
    }
}
