package com.arny.mobilecinema.presentation.playerview

import com.arny.mobilecinema.domain.models.Movie
import com.arny.mobilecinema.domain.models.MovieType
import com.arny.mobilecinema.domain.models.SaveData
import com.arny.mobilecinema.domain.playback.playableRefs

/**
 * Выбор серии/позиции при старте мобильного плеера.
 *
 * Явный выбор из деталей приходит каноническим `playableId`. Раньше при выборе
 * S1E1 индексы (0,0) были неотличимы от «продолжить с сохранённого», и при наличии
 * прогресса другой серии плеер запускал ту же самую серию.
 */
internal fun resolvePosition(
    movie: Movie?,
    saveData: SaveData,
    argsSeason: Int,
    argsEpisode: Int,
    requestedPlayableId: String? = null,
    sharedResume: PlayableResume? = null,
): Triple<Int, Int, Long> {
    if (movie == null) {
        return Triple(0, 0, 0L)
    }

    if (movie.type == MovieType.CINEMA) {
        return Triple(0, 0, saveData.time)
    }
    if (movie.type != MovieType.SERIAL) {
        return Triple(0, 0, 0L)
    }

    val hasSavedPosition = saveData.movieDbId != null && saveData.time > 0
    val savedSeason = saveData.seasonPosition.coerceAtLeast(0)
    val savedEpisode = saveData.episodePosition.coerceAtLeast(0)

    val requestedRef = requestedPlayableId
        ?.takeIf { it.isNotBlank() }
        ?.let { id -> movie.playableRefs().firstOrNull { it.id.value == id } }
    if (requestedRef != null) {
        val seasonIndex = requestedRef.seasonIndex.coerceAtLeast(0)
        val episodeIndex = requestedRef.episodeIndex.coerceAtLeast(0)
        if (sharedResume != null &&
            sharedResume.seasonIndex == seasonIndex &&
            sharedResume.episodeIndex == episodeIndex
        ) {
            return Triple(seasonIndex, episodeIndex, sharedResume.positionMs)
        }
        if (hasSavedPosition && savedSeason == seasonIndex && savedEpisode == episodeIndex) {
            return Triple(seasonIndex, episodeIndex, saveData.time)
        }
        return Triple(seasonIndex, episodeIndex, 0L)
    }

    // Переходы без playableId (история/продолжить): (0,0) — «продолжить с сохранённого»,
    // ненулевые индексы — явный выбор серии из старых вызовов.
    val explicitIndices = argsSeason != 0 || argsEpisode != 0
    val requestedSeason = argsSeason.coerceAtLeast(0)
    val requestedEpisode = argsEpisode.coerceAtLeast(0)

    if (sharedResume != null) {
        val sameAsShared = requestedSeason == sharedResume.seasonIndex &&
            requestedEpisode == sharedResume.episodeIndex
        if (sameAsShared || !explicitIndices) {
            return Triple(sharedResume.seasonIndex, sharedResume.episodeIndex, sharedResume.positionMs)
        }
    }

    if (!explicitIndices && hasSavedPosition) {
        return Triple(savedSeason, savedEpisode, saveData.time)
    }
    if (explicitIndices && hasSavedPosition &&
        requestedSeason == savedSeason && requestedEpisode == savedEpisode
    ) {
        return Triple(savedSeason, savedEpisode, saveData.time)
    }
    return Triple(requestedSeason, requestedEpisode, 0L)
}
