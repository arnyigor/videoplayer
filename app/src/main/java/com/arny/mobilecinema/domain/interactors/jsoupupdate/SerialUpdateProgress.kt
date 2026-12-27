package com.arny.mobilecinema.domain.interactors.jsoupupdate

import com.arny.mobilecinema.domain.models.UpdateType

/**
 * Прогресс обновления карточки сериала: сколько серий уже обработано из известного
 * количества и что именно происходит сейчас. Передаётся в UpdateService тем же
 * потоком LoadingData, что и остальной прогресс разбора.
 */
internal data class SerialUpdateProgress(
    val completedEpisodes: Int,
    val totalEpisodes: Int,
    val stage: String,
) {
    val percent: Int?
        get() = totalEpisodes.takeIf { it > 0 }?.let { total ->
            ((completedEpisodes.coerceAtLeast(0).toLong() * 100L) / total)
                .toInt()
                .coerceIn(0, 100)
        }

    fun toProgressMap(): Map<String, String> = buildMap {
        put(UpdateType.PAGE_CURRENT_LINK, stage)
        put(UpdateType.CURRENT_INDEX, completedEpisodes.coerceAtLeast(0).toString())
        if (totalEpisodes > 0) put(UpdateType.TOTAL_COUNT, totalEpisodes.toString())
        percent?.let { put(UpdateType.PROGRESS1, it.toString()) }
    }
}

internal fun serialEpisodeStage(
    season: Int,
    totalSeasons: Int,
    episode: Int? = null,
    totalEpisodesInSeason: Int? = null,
): String = buildString {
    append("Сезон ").append(season).append(" из ").append(totalSeasons)
    if (episode != null) {
        append(" • серия ").append(episode)
        if (totalEpisodesInSeason != null && totalEpisodesInSeason > 0) {
            append(" из ").append(totalEpisodesInSeason)
        }
    }
}
