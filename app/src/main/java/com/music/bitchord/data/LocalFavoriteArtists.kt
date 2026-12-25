package com.music.bitchord.data

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A Local Music artist or album-artist pinned/favorited by the user to their Library.
 *
 * Stored as JSON inside [com.music.bitchord.data.settings.AppSettings] so favorites survive
 * offline use, signed-out / Local-Only mode, and local or Google Drive backups automatically.
 */
@Immutable
@Serializable
data class FavoriteLocalArtist(
    val browseId: String,
    val title: String,
    val thumbnailUrl: String? = null,
)

private val favoriteLocalArtistsJson = Json { ignoreUnknownKeys = true }

internal fun serializeFavoriteLocalArtists(artists: List<FavoriteLocalArtist>): String =
    favoriteLocalArtistsJson.encodeToString(
        ListSerializer(FavoriteLocalArtist.serializer()),
        artists,
    )

internal fun parseFavoriteLocalArtists(raw: String?): List<FavoriteLocalArtist> {
    if (raw.isNullOrBlank()) return emptyList()
    val decoded = runCatching {
        favoriteLocalArtistsJson.decodeFromString(
            ListSerializer(FavoriteLocalArtist.serializer()),
            raw.trim(),
        )
    }.getOrNull() ?: return emptyList()
    val seen = LinkedHashSet<String>(decoded.size)
    return decoded.mapNotNull { entry ->
        val id = entry.browseId.trim()
        val title = entry.title.trim()
        if (!LocalGroups.isArtist(id) || title.isEmpty() || !seen.add(id)) {
            null
        } else {
            FavoriteLocalArtist(
                browseId = id,
                title = title,
                thumbnailUrl = entry.thumbnailUrl?.takeIf(String::isNotBlank),
            )
        }
    }
}

/**
 * Toggles [artist] in [current]: removes it when already present by [FavoriteLocalArtist.browseId],
 * or prepends it (newest first) when absent. Non-artist browse IDs or blank titles are ignored.
 */
internal fun toggleFavoriteLocalArtistList(
    current: List<FavoriteLocalArtist>,
    artist: FavoriteLocalArtist,
): List<FavoriteLocalArtist> {
    val id = artist.browseId.trim()
    if (!LocalGroups.isArtist(id)) return current
    if (current.any { it.browseId == id }) {
        return current.filterNot { it.browseId == id }
    }
    val title = artist.title.trim()
    if (title.isEmpty()) return current
    val normalized = FavoriteLocalArtist(
        browseId = id,
        title = title,
        thumbnailUrl = artist.thumbnailUrl?.takeIf(String::isNotBlank),
    )
    return listOf(normalized) + current
}
