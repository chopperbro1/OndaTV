package com.ondatv.data.local

import com.ondatv.data.model.Category
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.Episode
import com.ondatv.data.model.LiveStream
import com.ondatv.data.model.Movie
import com.ondatv.data.model.Playlist
import com.ondatv.data.model.Series
import com.ondatv.data.model.WatchProgress

/*
 * Entity <-> domain mapping is explicit rather than shared types so the
 * database schema can change (indices, denormalisation) without rippling into
 * the UI, and so the UI never accidentally holds a Room row open.
 */

fun PlaylistEntity.toModel(): Playlist = Playlist(
    id = id,
    name = name,
    kind = kind,
    serverUrl = serverUrl,
    username = username,
    password = password,
    m3uUrl = m3uUrl,
    epgUrl = epgUrl,
    lastSyncedAt = lastSyncedAt,
    backupUrls = backupUrls.split('\n').map { it.trim() }.filter { it.isNotEmpty() },
)

fun Playlist.toEntity(): PlaylistEntity = PlaylistEntity(
    id = id,
    name = name,
    kind = kind,
    serverUrl = serverUrl,
    username = username,
    password = password,
    m3uUrl = m3uUrl,
    epgUrl = epgUrl,
    lastSyncedAt = lastSyncedAt,
    backupUrls = backupUrls.joinToString("\n"),
)

fun CategoryEntity.toModel(): Category = Category(
    id = categoryId,
    playlistId = playlistId,
    name = name,
    kind = kind,
)

fun LiveStreamEntity.toModel(): LiveStream = LiveStream(
    id = id,
    playlistId = playlistId,
    streamId = streamId,
    name = name,
    logoUrl = logoUrl,
    categoryId = categoryId,
    epgChannelId = epgChannelId,
    directUrl = directUrl,
    isAdult = isAdult,
    num = num,
)

fun MovieEntity.toModel(): Movie = Movie(
    id = id,
    playlistId = playlistId,
    streamId = streamId,
    name = name,
    posterUrl = posterUrl,
    categoryId = categoryId,
    containerExtension = containerExtension,
    rating = rating,
    plot = plot,
    genre = genre,
    releaseDate = releaseDate,
    durationSecs = durationSecs,
    director = director,
    actors = actors,
    tmdbId = tmdbId,
    directUrl = directUrl,
    addedAt = addedAt,
)

fun SeriesEntity.toModel(): Series = Series(
    id = id,
    playlistId = playlistId,
    seriesId = seriesId,
    name = name,
    posterUrl = posterUrl,
    categoryId = categoryId,
    plot = plot,
    genre = genre,
    actors = actors,
    director = director,
    releaseDate = releaseDate,
    rating = rating,
    tmdbId = tmdbId,
    addedAt = addedAt,
)

fun EpisodeEntity.toModel(): Episode = Episode(
    id = id,
    playlistId = playlistId,
    seriesId = seriesId,
    episodeId = episodeId,
    season = season,
    episodeNum = episodeNum,
    title = title,
    containerExtension = containerExtension,
    plot = plot,
    stillUrl = stillUrl,
    durationSecs = durationSecs,
    airDate = airDate,
    directUrl = directUrl,
)

fun EpgListingEntity.toModel(): EpgListing = EpgListing(
    id = id,
    playlistId = playlistId,
    channelId = channelId,
    startMillis = startMillis,
    endMillis = endMillis,
    title = title,
    description = description,
)

fun WatchProgressEntity.toModel(): WatchProgress = WatchProgress(
    mediaKey = mediaKey,
    playlistId = playlistId,
    positionMs = positionMs,
    durationMs = durationMs,
    updatedAt = updatedAt,
    title = title,
    posterUrl = posterUrl,
    kind = kind,
)
