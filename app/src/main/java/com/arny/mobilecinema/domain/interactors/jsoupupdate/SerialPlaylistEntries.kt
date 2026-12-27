package com.arny.mobilecinema.domain.interactors.jsoupupdate

internal data class SelectedPlaylistEpisode(
    val episodeLabel: String,
    val episodeNumber: Int,
    val index: Int,
)

private val playlistEpisodeRegex =
    Regex("""(?:(\d+(?:-\d+)?)\s*серия|серия\s*(\d+(?:-\d+)?))""", RegexOption.IGNORE_CASE)
private val leadingEpisodeRegex = Regex("""^(\d+)""")

/**
 * Метка серии из title плейлиста сайта ("1", "11", "1-2").
 * Позиция в массиве — только fallback: в одном плейлисте могут быть дубликаты
 * разных озвучек, и нумерация по индексу сдвигала бы последующие серии.
 */
internal fun playlistEpisodeLabel(title: String, fallbackIndex: Int): String {
    val match = playlistEpisodeRegex.find(title) ?: return (fallbackIndex + 1).toString()
    return match.groupValues[1].ifBlank { match.groupValues[2] }
}

internal fun playlistEpisodeNumber(label: String, fallback: Int): Int =
    leadingEpisodeRegex.find(label)?.groupValues?.get(1)?.toIntOrNull() ?: fallback

/**
 * Оставляет по одной записи на метку серии (первую в порядке плейлиста).
 * Дубликаты с тем же номером — альтернативные озвучки; сайт не подписывает их
 * в JSON плейлиста, а нумеровать их как следующие серии нельзя.
 */
internal fun selectPlaylistEpisodes(titles: List<String>): List<SelectedPlaylistEpisode> {
    val seen = mutableSetOf<String>()
    return titles.mapIndexedNotNull { index, title ->
        val label = playlistEpisodeLabel(title, index)
        if (!seen.add(label)) return@mapIndexedNotNull null
        SelectedPlaylistEpisode(
            episodeLabel = label,
            episodeNumber = playlistEpisodeNumber(label, fallback = index + 1),
            index = index,
        )
    }
}
