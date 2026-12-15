package com.arny.mobilecinema.domain.models

/**
 * Свежесть ссылок карточки.
 *
 * Подписанные MP4-ссылки сайта живут ~36 часов, а HLS-токены могут перестать
 * работать в любой момент. Поэтому 7-суточный кэш карточки приводил к 403:
 * ссылки в БД уже протухли, а экран деталей считал карточку свежей и не
 * перепарсивал её. Карточка считается устаревшей, если:
 *  - по ней ещё не было успешного разбора (`detailsFetchedAt <= 0`);
 *  - прошло больше [MAX_AGE_MS];
 *  - все имеющиеся источники имеют просроченную метку подписи.
 */
object MovieFreshness {
    const val MAX_AGE_MS: Long = 12L * 60 * 60 * 1000L

    fun isOutdated(movie: Movie, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val fetchedAt = movie.info.detailsFetchedAt
        if (fetchedAt <= 0L) return true
        if (nowMillis - fetchedAt > MAX_AGE_MS) return true
        return hasOnlyExpiredSources(movie, nowMillis)
    }

    /**
     * True, когда у карточки есть хотя бы один живой источник, но все они
     * имеют просроченную метку подписи. Карточки без источников не считаем
     * «протухшими» здесь: отсутствие ссылок обрабатывается отдельно, иначе
     * экран деталей пытался бы бесконечно перепарсить пустую карточку.
     */
    fun hasOnlyExpiredSources(movie: Movie, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val urls = movie.playableUrls()
        if (urls.isEmpty()) return false
        return urls.all { it.isExpiredSignedUrl(nowMillis) }
    }

    /** Все непустые живые источники карточки (фильм или все серии). */
    fun Movie.playableUrls(): List<String> {
        val urls = mutableListOf<String>()
        when (type) {
            MovieType.CINEMA -> {
                val data = cinemaUrlData ?: return emptyList()
                urls += data.hdUrl?.urls.orEmpty()
                urls += data.cinemaUrl?.urls.orEmpty()
            }

            MovieType.SERIAL -> seasons.forEach { season ->
                season.episodes.forEach { episode ->
                    urls += episode.hls
                    urls += episode.dash
                }
            }

            else -> Unit
        }
        return urls
            .map { it.playableSourceUrl() }
            .filter { it.isNotBlank() }
            .distinct()
    }
}
