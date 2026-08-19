package com.kutedev.easemusicplayer.core

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.core.text.isDigitsOnly
import androidx.media3.common.C.TIME_UNSET
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.flac.PictureFrame
import androidx.media3.extractor.metadata.flac.VorbisComment
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.extractor.metadata.id3.BinaryFrame
import com.kutedev.easemusicplayer.singleton.Bridge
import com.kutedev.easemusicplayer.singleton.DEFAULT_COVER_BASE64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import uniffi.ease_client_backend.ArgUpdateMusicCover
import uniffi.ease_client_backend.ArgUpdateMusicDuration
import uniffi.ease_client_backend.LrcMetadata
import uniffi.ease_client_backend.LyricLine
import uniffi.ease_client_backend.Lyrics
import uniffi.ease_client_backend.Music
import uniffi.ease_client_backend.MusicAbstract
import uniffi.ease_client_backend.ctGetMusic
import uniffi.ease_client_backend.ctsUpdateMusicCover
import uniffi.ease_client_backend.ctsUpdateMusicDuration
import uniffi.ease_client_schema.MusicId
import java.time.Duration


@OptIn(UnstableApi::class)
private fun extractCurrentTracksCover(player: Player): ByteArray? {
    player.currentTracks.groups.forEach { trackGroup ->
        (0 until trackGroup.length).forEach { i ->
            val format = trackGroup.getTrackFormat(i)
            val metadata = format.metadata
            if (metadata != null) {
                (0 until metadata.length()).forEach { j ->
                    val entry = metadata.get(j)
                    if (entry is ApicFrame) {
                        // ID3
                        return entry.pictureData
                    } else if (entry is PictureFrame) {
                        // FLAC
                        return entry.pictureData
                    }
                }
            }
        }
    }
    return null
}

/**
 * Decode the payload of an ID3v2 USLT frame (surfaced by Media3 as a BinaryFrame).
 *
 * Layout: encoding byte, 3-byte language, a NUL-terminated description, then the lyric text.
 * encoding: 0=ISO-8859-1, 1=UTF-16 w/ BOM, 2=UTF-16BE, 3=UTF-8.
 */
fun decodeUslt(data: ByteArray): String? {
    if (data.size < 4) {
        return null
    }
    val encoding = data[0].toInt() and 0xFF
    // Skip encoding byte + 3 language bytes.
    val start = 4
    val result = if (encoding == 1 || encoding == 2) {
        decodeUsltUtf16(data, encoding == 1)
    } else {
        // ISO-8859-1 (0) or UTF-8 (3): description terminated by a single 0x00.
        var end = start
        while (end < data.size && (data[end].toInt() and 0xFF) != 0) {
            end++
        }
        val lyricStart = if (end < data.size) end + 1 else end
        if (lyricStart >= data.size) {
            return null
        }
        val body = data.copyOfRange(lyricStart, data.size)
        if (encoding == 0) {
            String(body, Charsets.ISO_8859_1)
        } else {
            String(body, Charsets.UTF_8)
        }
    }
    return result?.trim('\u0000', ' ', '\t', '\r', '\n')?.takeIf { it.isNotEmpty() }
}

private fun decodeUsltUtf16(data: ByteArray, hasBom: Boolean): String? {
    // Normalize to little-endian with BOM (Media3 passes raw bytes; detect FFFE/FEFF).
    var offset = 4
    if (offset + 1 >= data.size) {
        return null
    }
    val bom = data[offset].toInt() and 0xFF
    var littleEndian = true
    if (bom == 0xFE && (data[offset + 1].toInt() and 0xFF) == 0xFF) {
        littleEndian = false // UTF-16BE BOM
        offset += 2
    } else if (bom == 0xFF && (data[offset + 1].toInt() and 0xFF) == 0xFE) {
        littleEndian = true // UTF-16LE BOM
        offset += 2
    } else if (!hasBom) {
        return null
    }
    val remaining = data.copyOfRange(offset, data.size)
    // Description then lyrics, all UTF-16 code units; split at the first 0x0000 terminator.
    val mutable = remaining
    var i = 0
    while (i + 1 < mutable.size) {
        val cu0 = mutable[i].toInt() and 0xFF
        val cu1 = mutable[i + 1].toInt() and 0xFF
        val unit = if (littleEndian) (cu0 or (cu1 shl 8)) else ((cu0 shl 8) or cu1)
        if (unit == 0) {
            i += 2
            break
        }
        i += 2
    }
    val lyricBytes = mutable.copyOfRange(i, mutable.size)
    val charset = if (littleEndian) Charsets.UTF_16LE else Charsets.UTF_16BE
    return String(lyricBytes, charset).trim('\u0000', ' ', '\t', '\r', '\n')
}


@OptIn(UnstableApi::class)
fun extractEmbeddedLyric(player: Player): Lyrics? {
    val rawTexts = mutableListOf<String>()
    player.currentTracks.groups.forEach { trackGroup ->
        (0 until trackGroup.length).forEach { i ->
            val format = trackGroup.getTrackFormat(i)
            val metadata = format.metadata
            if (metadata != null) {
                (0 until metadata.length()).forEach { j ->
                    val entry = metadata.get(j)
                    when (entry) {
                        is BinaryFrame -> {
                            // ID3v2 USLT (Unsynchronized lyrics, usually MP3). Media3 decodes
                            // USLT into a generic BinaryFrame whose `id` is "USLT"; the frame
                            // `data` holds the encoding byte, language, description and the
                            // actual lyric text (typically LRC-formatted).
                            if (entry.id == "USLT") {
                                decodeUslt(entry.data)?.let {
                                    if (it.isNotBlank()) rawTexts.add(it)
                                }
                            }
                        }
                        is VorbisComment -> {
                            // FLAC / OGG / Vorbis-comments based containers
                            val isLyricKey = entry.key.equals("LYRICS", true) ||
                                entry.key.equals("UNSYNCEDLYRICS", true) ||
                                entry.key.equals("LYRIC", true)
                            if (isLyricKey && entry.value.isNotBlank()) {
                                rawTexts.add(entry.value)
                            }
                        }
                        else -> { /* ignore other metadata such as cover frames */ }
                    }
                }
            }
        }
    }
    if (rawTexts.isEmpty()) {
        return null
    }
    return parseLrc(rawTexts.joinToString("\n"))
}

/**
 * Minimal LRC parser: converts `.lrc`-style text (typically what embedded lyric tags hold)
 * into the [Lyrics] model used by the player UI. Mirrors the Rust backend's `parse_lrc`.
 *
 * Supported tags: `[mm:ss.xx]` timestamps (with repeated timestamps per line), plus the
 * metadata tags `[ar:]`, `[al:]`, `[ti:]`, `[au:]`, `[by:]`, `[length:]`, `[offset:]`.
 */
fun parseLrc(text: String): Lyrics? {
    val normalized = text.removePrefix("\uFEFF")
    var artist = ""
    var album = ""
    var title = ""
    var lyricist = ""
    var author = ""
    var length = ""
    var offset = ""

    val lyricLines = mutableListOf<LyricLine>()
    val tagRegex = Regex("""^\[([a-zA-Z]+):(.*)]\s*$""")
    val timeRegex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    normalized.split("\n").forEach { raw ->
        val line = raw.trim()
        if (line.isEmpty()) {
            return@forEach
        }
        // Metadata tag line, e.g. `[ar:Some Artist]`
        val tagMatch = tagRegex.find(line)
        if (tagMatch != null && tagMatch.range.endInclusive == line.length - 1) {
            val key = tagMatch.groupValues[1].lowercase()
            val value = tagMatch.groupValues[2].trim()
            when (key) {
                "ar" -> artist = value
                "al" -> album = value
                "ti" -> title = value
                "au" -> lyricist = value
                "by" -> author = value
                "length" -> length = value
                "offset" -> offset = value
            }
            return@forEach
        }
        // Time-stamped line(s), possibly with multiple leading timestamps
        val timeMatches = timeRegex.findAll(line).toList()
        if (timeMatches.isEmpty()) {
            return@forEach
        }
        val lastMatch = timeMatches.last()
        val lyricText = line.substring(lastMatch.range.last + 1).trim()
        if (lyricText.isEmpty()) {
            return@forEach
        }
        for (m in timeMatches) {
            val minutes = m.groupValues[1].toLongOrNull() ?: 0L
            val seconds = m.groupValues[2].toLongOrNull() ?: 0L
            val fraction = m.groupValues[3]
            val millis = when (fraction.length) {
                1 -> (fraction.toLongOrNull() ?: 0L) * 100L
                2 -> (fraction.toLongOrNull() ?: 0L) * 10L
                else -> (fraction.toLongOrNull() ?: 0L)
            }
            val time = Duration.ofSeconds(minutes * 60 + seconds).plusMillis(millis)
            lyricLines.add(LyricLine(time, lyricText))
        }
    }

    if (lyricLines.isEmpty()) {
        return null
    }
    return Lyrics(
        metdata = LrcMetadata(
            artist = artist,
            album = album,
            title = title,
            lyricist = lyricist,
            author = author,
            length = length,
            offset = offset,
        ),
        lines = lyricLines,
    )
}



private sealed class MusicOrMusicAbstract {
    data class VMusic(
        val v1: Music
    ) : MusicOrMusicAbstract()
    data class VMusicAbstract (
        val v1: MusicAbstract
    ) : MusicOrMusicAbstract() {}
}

data class BuildMediaContext(
    val bridge: Bridge,
    val scope: CoroutineScope
)

@OptIn(UnstableApi::class)
private fun buildMediaItem(cx: BuildMediaContext, music: MusicOrMusicAbstract): MediaItem {
    val cover = when(music) {
        is MusicOrMusicAbstract.VMusic -> music.v1.cover
        is MusicOrMusicAbstract.VMusicAbstract -> music.v1.cover
    }
    val meta = when(music) {
        is MusicOrMusicAbstract.VMusic -> music.v1.meta
        is MusicOrMusicAbstract.VMusicAbstract -> music.v1.meta
    }

    val coverURI = if (cover != null) {
        null
    } else {
        DEFAULT_COVER_BASE64.toUri()
    }

    val mediaItem = MediaItem.Builder()
        .setMediaId(meta.id.value.toString())
        .setUri("ease://data?music=${meta.id.value}")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(meta.title)
                .setArtworkUri(coverURI)
                .build()
        )
        .build()

    return mediaItem
}

fun buildMediaItem(cx: BuildMediaContext, music: Music): MediaItem {
    return buildMediaItem(cx, MusicOrMusicAbstract.VMusic(music))
}
fun buildMediaItem(cx: BuildMediaContext, music: MusicAbstract): MediaItem {
    return buildMediaItem(cx, MusicOrMusicAbstract.VMusicAbstract(music))
}

@OptIn(UnstableApi::class)
private fun playUtil(cx: BuildMediaContext, music: MusicOrMusicAbstract, player: Player) {
    val mediaItem = buildMediaItem(cx, music)
    player.stop()
    player.setMediaItem(mediaItem)
    player.prepare()
    player.play()
}
fun playUtil(cx: BuildMediaContext, music: Music, player: Player) {
    playUtil(cx, MusicOrMusicAbstract.VMusic(music), player)
}
fun playUtil(cx: BuildMediaContext, music: MusicAbstract, player: Player) {
    playUtil(cx, MusicOrMusicAbstract.VMusicAbstract(music), player)
}

fun syncMetadataUtil(scope: CoroutineScope, bridge: Bridge, player: Player, onUpdated: () -> Unit = {}) {
    if (!player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)) {
        return
    }
    if (player.duration == TIME_UNSET) {
        return
    }

    val mediaItem = player.currentMediaItem
    if (mediaItem != null && mediaItem.mediaId.isDigitsOnly()) {
        val id = MusicId(mediaItem.mediaId.toLong())
        val durationMS = player.duration
        val coverData = extractCurrentTracksCover(player)

        scope.launch {
            val music = bridge.run { backend -> ctGetMusic(backend, id) }
            val duration = Duration.ofMillis(durationMS)

            if (music?.meta?.duration != duration) {
                bridge.runSync { backend -> ctsUpdateMusicDuration(backend, ArgUpdateMusicDuration(
                    id = id,
                    duration = duration
                ))}
            }
            if (music?.cover == null && coverData != null) {
                bridge.runSync { backend -> ctsUpdateMusicCover(backend, ArgUpdateMusicCover(
                    id = id,
                    cover = coverData
                )) }
            }
            onUpdated()
        }
    }
}