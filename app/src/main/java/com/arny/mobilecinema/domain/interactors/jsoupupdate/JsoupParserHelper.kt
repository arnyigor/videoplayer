package com.arny.mobilecinema.domain.interactors.jsoupupdate

import com.arny.mobilecinema.data.models.DataResultWithProgress
import com.arny.mobilecinema.data.models.readSeasons
import com.arny.mobilecinema.data.utils.cleanAnwapEncryptedData
import com.arny.mobilecinema.data.utils.cleanEmptySymbols
import com.arny.mobilecinema.data.utils.fromJsonToList
import com.arny.mobilecinema.data.utils.getDecodedData
import com.arny.mobilecinema.data.utils.getDomainName
import com.arny.mobilecinema.data.utils.getDurationTimeSec
import com.arny.mobilecinema.data.utils.getTime
import com.arny.mobilecinema.data.utils.getWithDomain
import com.arny.mobilecinema.domain.models.AnwapUrl
import com.arny.mobilecinema.domain.models.CinemaUrlData
import com.arny.mobilecinema.domain.models.LoadingData
import com.arny.mobilecinema.domain.models.Movie
import com.arny.mobilecinema.domain.models.MovieComment
import com.arny.mobilecinema.domain.models.MovieInfo
import com.arny.mobilecinema.domain.models.MovieType
import com.arny.mobilecinema.domain.models.SerialSeason
import com.arny.mobilecinema.domain.models.SiteSearchItem
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializer
import kotlinx.serialization.json.Json
import org.joda.time.DateTime
import org.joda.time.DateTimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import timber.log.Timber
import java.math.BigDecimal
import java.util.regex.Pattern

fun String.removeDomain(): String =
    this.replace(getDomainName(this) + "/", "")

fun loading(
    params: Pair<String, String>,
    complete: Boolean = false,
    success: Boolean = false
) = DataResultWithProgress.Progress(
    LoadingData(mapOf(params), complete, success)
)

fun loading(
    params: Map<String, String>,
    complete: Boolean = false,
    success: Boolean = false
) = DataResultWithProgress.Progress(
    LoadingData(params, complete, success)
)

fun String.inlineText(): String =
    replace("\t", "")
        .replace("\n", "")
        .replace("\\s{2,}", " ")
        .trim()

fun getPagesCount(page: Document) =
    page.select(Selectors.ALL_PAGES).text().toIntOrNull() ?: 1

fun getPageUrl(baseUrl: String, page: Int, parseType: String): String {
    val s = when (parseType) {
        Selectors.TYPE_FILMS -> "films"
        else -> "serials"
    }
    return "${baseUrl}/$s/p-$page"
}

fun getFilmLinks(page: Document, location: String): List<String> {
    val select = page.select(Selectors.FILM_LINK)
    val map = select.map {
        it.attr(Selectors.FILM_LINK_ATTR).orEmpty().getWithDomain(location)
    }
    return map
}

fun Movie.hasAllVideoData(): Boolean {
    return when (type) {
        MovieType.NO_TYPE -> false
        MovieType.CINEMA -> {
            cinemaUrlData?.let { !it.isNoCinemaUrls() } ?: false
        }

        MovieType.SERIAL -> {
            seasons.isNotEmpty() && seasons.all { it.episodes.isNotEmpty() }
        }
    }
}

fun CinemaUrlData.isNoCinemaUrls(): Boolean {
    return cinemaUrl?.urls.isNullOrEmpty() && hdUrl?.urls.isNullOrEmpty()
}

/**
 * Данные карточки пригодны для записи в БД.
 *
 * Пустая страница (антибот/заглушка отдаётся с кодом 200) парсится без ошибок:
 * заголовок пустой, ссылок на сезоны нет и [getSeasonsLinks] молча даёт пустой список.
 * Если такую карточку записать, рабочая строка затирается: в деталях пусто,
 * а поиск по названию её больше не находит.
 */
fun Movie.hasUsableData(): Boolean = title.isNotBlank() && when (type) {
    MovieType.SERIAL -> seasons.isNotEmpty()
    else -> true
}

/**
 * Минимальная проверка для быстрой карточки (без серий и ссылок на видео):
 * серии на этом этапе ещё не запрашиваются, но заголовок должен разобраться,
 * иначе в БД попадёт пустая строка (в деталях пусто, в поиске не находится).
 */
fun Movie.hasUsableTitle(): Boolean = title.isNotBlank()

private const val HD_BACKFILL_INTERVAL_MS = 30L * 24 * 60 * 60 * 1000

/**
 * Карточка разобрана давно и без HD-ссылок: стоит перепарсить её полностью,
 * чтобы подтянуть HD (и не хранить вечно битые ссылки старого Collaps).
 *
 * Ограничение по [detailsFetchedAt] обязательно: HD-разбор дорогой (страница фильма
 * + embed-плеер), а у значительной части каталога HD у источника просто нет — без
 * троттлинга каждая волна обновления заново парсила бы одни и те же карточки.
 */
fun Movie.needsHdBackfill(now: Long = System.currentTimeMillis()): Boolean {
    if (now - info.detailsFetchedAt < HD_BACKFILL_INTERVAL_MS) return false
    return when (type) {
        MovieType.CINEMA -> {
            val urls = cinemaUrlData
            urls?.hdUrl?.urls.isNullOrEmpty() && !urls?.cinemaUrl?.urls.isNullOrEmpty()
        }

        MovieType.SERIAL ->
            seasons.isNotEmpty() &&
                    seasons.all { it.episodes.isNotEmpty() } &&
                    seasons.any { season -> season.episodes.any { it.dash.isBlank() } }

        MovieType.NO_TYPE -> false
    }
}

fun getUpdateTime(dateInfo: String, updateToNow: Boolean): Long {
    var dateTime: DateTime?
    val zone = DateTimeZone.forID("Europe/Moscow")
    dateTime = DateTime(zone).withMillisOfDay(0)
    dateTime = when {
        updateToNow -> DateTime.now()
        dateInfo.contains("вчера", ignoreCase = true) -> {
            dateTime = dateTime.minusDays(1)
            val time = findByGroup(dateInfo, "вчера\\s(.+)$".toRegex(), 1).orEmpty()
            val timeList = time.split(":")
            val h = timeList.getOrNull(0)?.toInt()!!
            val m = timeList.getOrNull(1)?.toInt()!!
            dateTime.withHourOfDay(h).withMinuteOfHour(m)
        }

        ("^\\d{2}:\\d{2}$".toRegex().find(dateInfo)?.value != null) -> {
            val timeList = dateInfo.split(":")
            val h = timeList.getOrNull(0)?.toInt()!!
            val m = timeList.getOrNull(1)?.toInt()!!
            dateTime.withHourOfDay(h).withMinuteOfHour(m)
        }

        else -> getTime("YYYY.MM.dd HH:mm", dateInfo).withZone(zone)
    }
//    Timber.d("getUpdateTime dateInfo:$dateInfo dateTime:${dateTime.millis.printTime()}")
    return dateTime!!.millis
}

fun getRatingData(ratingText: String): Pair<Double?, Double?> {
    val ratingList = ratingText.split("|")
    var imdbRating: Double? = null
    var kpRating: Double? = null
    ratingList.getOrNull(0)?.trim()?.let {
        val imdbRatList = it.split("/")
        if (imdbRatList.isNotEmpty() && imdbRatList.size > 1) {
            val s = imdbRatList[0].trim()
            val from = BigDecimal(s).toDouble()
            imdbRating = from
        }
    }
    ratingList.getOrNull(1)?.trim()?.let {
        val kpRatList = it.split("/")
        if (kpRatList.isNotEmpty() && kpRatList.size > 1) {
            val s = kpRatList[0].trim()
            kpRating = BigDecimal(s).toDouble()
        }
    }
    return imdbRating to kpRating
}

fun getInfo(page: Element): MovieInfo {
    var updated: Long = 0
    var year = 0
    var origTitle = ""
    var quality = ""
    var translate = ""
    var durationSec = 0
    var age: Int = -1
    var countries: List<String> = emptyList()
    var genre: List<String> = emptyList()
    var ratingImdb: Double = -1.0
    var ratingKP: Double = -1.0
    var directors: List<String> = emptyList()
    var actors: List<String> = emptyList()
    val infoList = page.select(Selectors.INFO).map { it.wholeText().cleanEmptySymbols() }
    for (info in infoList) {
        when {
            info.startsWith("Год") -> {
                year = findByGroup(info, "Год:(\\d+)".toRegex(), 1)?.toInt()!!
            }

            info.startsWith("Обновлен")
                    || info.startsWith("Добавлен", ignoreCase = true) -> {
                val dateInfo =
                    findByGroup(info, "(Обновлен:|Добавлен:|Добавлена:)(.*)$".toRegex(), 2)!!.trim()
                updated = getUpdateTime(dateInfo, false)
            }

            info.startsWith("Оригинал") -> {
                origTitle = findByGroup(info, "Оригинал:(.*)".toRegex(), 1).orEmpty().trim()
            }

            info.startsWith("Перевод") -> {
                translate = findByGroup(info, "Перевод:(.*)".toRegex(), 1).orEmpty().trim()
            }

            info.startsWith("Время") -> {
                val durationText = findByGroup(info, "Время:(.*)".toRegex(), 1).orEmpty().trim()
                durationSec = getDurationTimeSec(durationText)
            }

            info.startsWith("Возраст") -> {
                age = findByGroup(info, "Возраст:(\\d+)+".toRegex(), 1)?.toInt()!!
            }

            info.startsWith("Страна") -> {
                val countriesText = findByGroup(info, "Страна:(.*)$".toRegex(), 1).orEmpty()
                countries = countriesText.split(",").map { it.trim() }
            }

            info.startsWith("Жанр") -> {
                val countriesText = findByGroup(info, "Жанр:(.*)$".toRegex(), 1).orEmpty()
                genre = countriesText.split(",").map { it.trim() }
            }

            info.startsWith("Качество") -> {
                quality = findByGroup(info, "Качество:(.*)$".toRegex(), 1).orEmpty()
            }

            info.startsWith("Режиссер") -> {
                val directorsText = findByGroup(info, "Режиссер:(.*)$".toRegex(), 1).orEmpty()
                directors = directorsText.split(",").map { it.trim() }
            }

            info.startsWith("Актеры") -> {
                val directorsText = findByGroup(info, "Актеры:(.*)$".toRegex(), 1).orEmpty()
                actors = directorsText.split(",").map { it.trim() }
            }

            info.startsWith("Рейтинг") -> {
                val ratingText = findByGroup(info, "Рейтинг:(.*)$".toRegex(), 1).orEmpty()
                val (rImdb, rKp) = getRatingData(ratingText)
                ratingImdb = rImdb ?: -1.0
                ratingKP = rKp ?: -1.0
            }
        }
    }
    val (likes, dislikes) = getAnwapRating(page)
    val description = getFullDescription(page)
    return MovieInfo(
        updated = updated,
        origTitle = origTitle,
        year = year,
        quality = quality,
        translate = translate,
        durationSec = durationSec,
        age = age,
        countries = countries,
        genres = genre,
        likes = likes,
        dislikes = dislikes,
        ratingImdb = ratingImdb,
        ratingKP = ratingKP,
        directors = directors,
        actors = actors,
        description = description
    )
}

private fun getAnwapRating(page: Element): Pair<Int, Int> {
    val map = page.select(Selectors.RATING).map { it.wholeText() }
    if (map.isNotEmpty()) {
        val like = map[0].trim().toInt()
        val dislike = map[1].trim().toInt()
        return like to dislike
    }
    return 0 to 0
}

fun findByGroup(input: String, regex: Regex, group: Int): String? =
    regex.find(input)?.groupValues?.getOrNull(group)

fun findAllByGroup(input: String, regex: Regex, group: Int): List<String> =
    regex.findAll(input).toList().map { it.groups[group]?.value.orEmpty() }

fun getFullDescription(page: Element): String {
    val selectFirst = page.selectFirst(Selectors.DESCRIPTION)
    return selectFirst?.text()?.replace("(?i)<br[^>]*>".toRegex(), "").orEmpty()
}

fun getCommentsCount(page: Element): Int =
    page.selectFirst(Selectors.COMMENTS_COUNT)
        ?.text()
        ?.trim()
        ?.toIntOrNull() ?: 0

fun getCommentsLink(page: Element, location: String): String? =
    page.select(Selectors.COMMENTS_LINK)
        .firstOrNull { it.attr(Selectors.HREF_ATTR).contains("/comm/") }
        ?.attr(Selectors.HREF_ATTR)
        ?.takeIf { it.isNotBlank() }
        ?.getWithDomain(location)

fun getCommentsPagesCount(page: Element): Int =
    page.select(Selectors.COMMENTS_PAGES)
        .mapNotNull { it.text().trim().toIntOrNull() }
        .maxOrNull()
        ?: 1

fun getComments(page: Element): List<MovieComment> =
    page.select(Selectors.COMMENTS_TITLE).mapNotNull { titleElement ->
        val textElement = titleElement.nextElementSibling()
            ?.takeIf { it.`is`(Selectors.COMMENTS_TEXT) }
            ?: return@mapNotNull null
        val authorElement = titleElement.selectFirst(Selectors.COMMENTS_AUTHOR)
        val id = titleElement.id().removePrefix("comm")
        val titleText = titleElement.wholeText().cleanEmptySymbols()
        val dateText = findByGroup(titleText, "\\(([^)]+)\\)".toRegex(), 1).orEmpty()
        val text = textElement.wholeText().cleanEmptySymbols()
        if (text.isBlank()) {
            null
        } else {
            MovieComment(
                id = id,
                author = authorElement?.ownText().orEmpty().trim(),
                authorUrl = authorElement?.attr(Selectors.HREF_ATTR).orEmpty(),
                dateText = dateText,
                text = text,
            )
        }
    }

/**
 * Сайт сообщает об отсутствии совпадений плашкой «ничего не найдено» и ниже показывает
 * fallback-подборку карточек. Такая подборка совпадает для любого несуществующего
 * запроса, поэтому выдачей поиска её считать нельзя.
 */
fun isSearchPageEmpty(page: Document): Boolean =
    page.select(Selectors.SEARCH_EMPTY_MARKER)
        .any { it.text().contains(Selectors.SEARCH_NO_RESULTS_TEXT, ignoreCase = true) }

/** Карточки страницы результатов; пустой список, если сайт сообщил об отсутствии совпадений. */
fun getSearchPageItems(page: Document, location: String): List<SiteSearchItem> =
    if (isSearchPageEmpty(page)) emptyList() else getSearchItems(page, location)

/**
 * Разбор результатов поиска на сайте. Страницы /films/search/ и /serials/search/
 * отдают одну и ту же разметку карточки, поэтому парсер общий.
 */
fun getSearchItems(page: Document, location: String): List<SiteSearchItem> =
    page.select(Selectors.SEARCH_ITEM).mapNotNull { item ->
        val href = item.selectFirst(Selectors.SEARCH_ITEM_LINK)
            ?.attr(Selectors.HREF_ATTR).orEmpty().trim()
        val title = item.selectFirst(Selectors.SEARCH_ITEM_TITLE)?.text().orEmpty().trim()
        val imgElement = item.selectFirst(Selectors.SEARCH_ITEM_IMG)
        if (href.isBlank() || title.isBlank()) {
            null
        } else {
            SiteSearchItem(
                pageUrl = href.getWithDomain(location).removeDomain(),
                title = title,
                origTitle = imgElement?.attr("alt").orEmpty()
                    .substringAfter("/", missingDelimiterValue = "")
                    .trim(),
                img = imgElement?.attr(Selectors.SRC_ATTR).orEmpty().getWithDomain(location),
                year = item.selectFirst(Selectors.SEARCH_ITEM_YEAR)?.text().orEmpty()
                    .trim().toIntOrNull() ?: 0,
                rating = item.selectFirst(Selectors.SEARCH_ITEM_RATING)?.text().orEmpty()
                    .trim().replace(',', '.').toFloatOrNull() ?: 0f,
                likes = item.selectFirst(Selectors.SEARCH_ITEM_LIKES)?.text().orEmpty()
                    .filter { it.isDigit() }.toIntOrNull() ?: 0,
                dislikes = item.selectFirst(Selectors.SEARCH_ITEM_DISLIKES)?.text().orEmpty()
                    .filter { it.isDigit() }.toIntOrNull() ?: 0,
                description = item.selectFirst(Selectors.SEARCH_ITEM_DESCRIPTION)?.text().orEmpty()
                    .trim(),
                type = getMovieType(href),
            )
        }
    }

fun getMovieId(location: String): Int =
    findByGroup(location, "(films|serials)/(\\d+)".toRegex(), 2)?.toIntOrNull() ?: 0

fun getMovieType(location: String): MovieType =
    when ("(films|serials)".toRegex().find(location)?.value) {
        "films" -> MovieType.CINEMA
        "serials" -> MovieType.SERIAL
        else -> MovieType.NO_TYPE
    }

fun getTitle(page: Element): String = page.selectFirst(Selectors.TITLE)?.text().orEmpty()

fun getImg(
    page: Element,
    location: String
): String {
    val img = page.selectFirst(Selectors.IMG)
        ?.attr(Selectors.SRC_ATTR).orEmpty()
    val url = img.getWithDomain(location)
    return url.removeDomain()
}

fun getSeriyaUrlData(
    page: Element
): List<String> {
    val scriptData =
        page.selectFirst(Selectors.PAGE_SCRIPT)?.data().orEmpty().trimIndent().trim()
    return getUrlsData(
        scriptData = scriptData,
        regex = Selectors.KINO_REGEXP.toRegex(),
        simpleRegex = Selectors.SIMPLE_REGEXP.toRegex(),
        require = true,
        fileEnds = "(.txt)"
    ).urls
}

private val EMBED_URL_REGEX = Regex(
    """((?:https?:)?//[^\s"'<>)]*/embed/(?:movie|serial)/\d+(?:[^\s"'<>)]*)?)""",
    RegexOption.IGNORE_CASE
)

fun getVenomEmbedUrl(
    page: Element,
    season: Int? = null,
    episode: Int? = null
): String? {
    val document = page.ownerDocument()
    val html = document?.html() ?: page.html()
    val baseUrl = document?.location()?.takeIf { it.isNotBlank() } ?: page.baseUri()
    val isSerial = baseUrl.contains("/serials", ignoreCase = true)
    val resolvedSeason = season ?: if (isSerial) baseUrl.extractVenomEpisodeParam("season") ?: 1 else null
    val resolvedEpisode = episode ?: if (isSerial) baseUrl.extractVenomEpisodeParam("episode") ?: 1 else null

    page.selectFirst("iframe[src~=ortified\\.ws]")
        ?.attr(Selectors.IFRAME_ATTR)
        ?.takeIf { it.isNotBlank() }
        ?.let { return it.fixProtocol(baseUrl).withSeasonEpisode(resolvedSeason, resolvedEpisode) }

    Regex(
        """((?:https?:)?//[^\s"'<>)]*ortified\.ws/embed/(?:movie|serial)/\d+(?:[^\s"'<>)]*)?)""",
        RegexOption.IGNORE_CASE
    ).find(html)?.groupValues?.get(1)?.let {
        return it.fixProtocol(baseUrl).withSeasonEpisode(resolvedSeason, resolvedEpisode)
    }

    // Сайт перестал вставлять iframe в разметку: HD-плеер собирается в JS
    // (iframe.src = "https://api.datavex.ws/embed/movie/87181"), поэтому ищем
    // embed-адрес любого хоста, а не только ortified.ws.
    page.select("iframe[src]")
        .firstOrNull { EMBED_URL_REGEX.containsMatchIn(it.attr(Selectors.IFRAME_ATTR)) }
        ?.attr(Selectors.IFRAME_ATTR)
        ?.let { return it.trim().fixProtocol(baseUrl).withSeasonEpisode(resolvedSeason, resolvedEpisode) }

    EMBED_URL_REGEX.find(html)?.groupValues?.get(1)?.let {
        return it.fixProtocol(baseUrl).withSeasonEpisode(resolvedSeason, resolvedEpisode)
    }

    Regex("""["']?franchiseID["']?\s*[=:]\s*["']?(\d+)""", RegexOption.IGNORE_CASE)
        .find(html)
        ?.groupValues
        ?.get(1)
        ?.let { return buildOrtifiedEmbedUrl("api.ortified.ws", it, resolvedSeason, resolvedEpisode) }

    val host = Regex("""["']?consumerHost["']?\s*[=:]\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        .find(html)
        ?.groupValues
        ?.get(1)
        .orEmpty()
        .ifBlank { "api.ortified.ws" }
    Regex("""["']?\bid["']?\s*[=:]\s*["']?(\d+)""", RegexOption.IGNORE_CASE)
        .find(html)
        ?.groupValues
        ?.get(1)
        ?.let { return buildOrtifiedEmbedUrl(host, it, resolvedSeason, resolvedEpisode) }

    return null
}

fun getVenomCinemaUrlData(
    doc: Document,
    seasonId: Int? = null,
    episodeId: Int? = null
): CinemaUrlData {
    val html = doc.html()
    val playerBlock = extractBalancedJsObject(html, "makePlayer(")
        ?: return CinemaUrlData()
    val accessToken = extractVenomAccessToken(html)

    // Пытаемся извлечь ссылки конкретного сезона/эпизода из структуры seasons.
    // Embed-страница ortified отдаёт ВСЕ сезоны одним makePlayer, и порядок сезонов
    // в JSON нестабилен (может идти сезон 2 раньше сезона 1), поэтому нельзя
    // полагаться на "первое вхождение" dash/hls.
    val seasonEpisodeData = runCatching {
        val root = JSONObject(playerBlock)
        val seasons = root.optJSONArray("seasons")
        if (seasons != null && seasons.length() > 0) {
            extractSeasonEpisodeUrls(seasons, seasonId, episodeId, accessToken)
        } else {
            null
        }
    }.getOrElse { error ->
        Timber.e(error, "Failed to parse venom seasons config")
        null
    }
    if (seasonEpisodeData != null) {
        Timber.d("Venom parsed by season/episode: season=$seasonId episode=$episodeId")
        return seasonEpisodeData
    }

    // Fallback: прежнее поведение — первое вхождение dash/hls/dasha
    val cinemaUrls = listOfNotNull(
        extractJsStringField(playerBlock, "dash")?.appendQueryToken(accessToken),
        extractJsStringField(playerBlock, "hls")?.appendQueryToken(accessToken)
    ).filter { it.isNotBlank() }.distinct()
    val hdUrls = listOfNotNull(
        extractJsStringField(playerBlock, "dasha")?.appendQueryToken(accessToken)
    ).filter { it.isNotBlank() }.distinct()

    return CinemaUrlData(
        cinemaUrl = cinemaUrls.takeIf { it.isNotEmpty() }?.let { AnwapUrl(urls = it) },
        hdUrl = hdUrls.takeIf { it.isNotEmpty() }?.let { AnwapUrl(urls = it) }
    )
}

/**
 * Извлекает dash/dasha/hls конкретного сезона/эпизода из массива seasons.
 * Если сезон/эпизод не найден — берётся первый, чтобы не потерять данные.
 */
private fun extractSeasonEpisodeUrls(
    seasons: JSONArray,
    seasonId: Int?,
    episodeId: Int?,
    accessToken: String?
): CinemaUrlData? {
    val seasonObj = if (seasonId != null) {
        var found: JSONObject? = null
        for (i in 0 until seasons.length()) {
            val obj = seasons.optJSONObject(i) ?: continue
            if (obj.optInt("season", -1) == seasonId) {
                found = obj
                break
            }
        }
        found ?: seasons.optJSONObject(0)
    } else {
        seasons.optJSONObject(0)
    } ?: return null

    val episodes = seasonObj.optJSONArray("episodes") ?: return null
    val episodeObj = if (episodeId != null) {
        var found: JSONObject? = null
        for (i in 0 until episodes.length()) {
            val obj = episodes.optJSONObject(i) ?: continue
            if (obj.optString("episode").toIntOrNull() == episodeId) {
                found = obj
                break
            }
        }
        found ?: episodes.optJSONObject(0)
    } else {
        episodes.optJSONObject(0)
    } ?: return null

    val dash = episodeObj.optString("dash").takeIf { it.isNotBlank() }
    val dasha = episodeObj.optString("dasha").takeIf { it.isNotBlank() }
    val hls = episodeObj.optString("hls").takeIf { it.isNotBlank() }

    val cinemaUrls = listOfNotNull(dash, hls)
        .map { it.appendQueryToken(accessToken) }
        .filter { it.isNotBlank() }
        .distinct()
    val hdUrls = listOfNotNull(dasha)
        .map { it.appendQueryToken(accessToken) }
        .filter { it.isNotBlank() }
        .distinct()

    if (cinemaUrls.isEmpty() && hdUrls.isEmpty()) return null

    return CinemaUrlData(
        cinemaUrl = cinemaUrls.takeIf { it.isNotEmpty() }?.let { AnwapUrl(urls = it) },
        hdUrl = hdUrls.takeIf { it.isNotEmpty() }?.let { AnwapUrl(urls = it) }
    )
}

private fun extractVenomAccessToken(html: String): String? {
    val addFunctionIndex = html.indexOf("function add(").takeIf { it >= 0 } ?: 0
    val tokenMatch = Regex("""\+\s*=?\s*['"](?:&|&amp;)['"]\s*\+\s*([A-Za-z_][A-Za-z0-9_]*)""")
        .find(html, addFunctionIndex)
    if (tokenMatch != null) {
        val tokenVar = tokenMatch.groupValues.getOrNull(1)
        val token = tokenVar?.let {
            Regex("""(?:var|let|const|,)\s*${Pattern.quote(it)}\s*=\s*['"]([^'"]+)['"]""")
                .findAll(html.substring(0, tokenMatch.range.first))
                .lastOrNull()
                ?.groupValues
                ?.getOrNull(1)
        }
        if (!token.isNullOrBlank()) return token
    }

    Regex("""var\s+[A-Za-z0-9_]+\s*=\s*"([a-f0-9]{8})""", RegexOption.IGNORE_CASE)
        .find(html)
        ?.groupValues
        ?.getOrNull(1)
        ?.let { return it }

    return Regex("""["']?([a-f0-9]{8})["']?\s*;\s*\n?\s*function\s+add\(""", RegexOption.IGNORE_CASE)
        .find(html)
        ?.groupValues
        ?.getOrNull(1)
}

private fun String.appendQueryToken(token: String?): String {
    if (token.isNullOrBlank() || contains(token)) return this
    return if (contains("?")) "$this&$token" else "$this?$token"
}

private fun buildOrtifiedEmbedUrl(
    host: String,
    id: String,
    season: Int? = null,
    episode: Int? = null
): String {
    val normalizedHost = host
        .removePrefix("https://")
        .removePrefix("http://")
        .substringBefore("/")
        .ifBlank { "api.ortified.ws" }
    return "https://$normalizedHost/embed/movie/$id".withSeasonEpisode(season, episode)
}

private fun String.extractVenomEpisodeParam(param: String): Int? =
    Regex("""[?&]${Pattern.quote(param)}[=:](\d+)""", RegexOption.IGNORE_CASE)
        .find(this)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()

private fun String.withSeasonEpisode(season: Int?, episode: Int?): String {
    var result = replace("&amp;", "&")
    fun appendOrReplace(name: String, value: Int?) {
        if (value == null) return
        val regex = Regex("""([?&])${Pattern.quote(name)}=[^&]*""", RegexOption.IGNORE_CASE)
        result = if (regex.containsMatchIn(result)) {
            regex.replace(result) { "${it.groupValues[1]}$name=$value" }
        } else {
            val separator = if (result.contains("?")) "&" else "?"
            "$result$separator$name=$value"
        }
    }
    appendOrReplace("season", season)
    appendOrReplace("episode", episode)
    return result
}

private fun extractBalancedJsObject(text: String, prefix: String): String? {
    var startIdx = text.indexOf(prefix)
    while (startIdx >= 0) {
        var i = startIdx + prefix.length
        while (i < text.length && text[i].isWhitespace()) i++
        if (i < text.length && text[i] == '{') {
            var depth = 0
            var stringQuote: Char? = null
            var escaped = false
            val sb = StringBuilder()

            while (i < text.length) {
                val ch = text[i]
                sb.append(ch)

                when {
                    stringQuote != null -> {
                        when {
                            escaped -> escaped = false
                            ch == '\\' -> escaped = true
                            ch == stringQuote -> stringQuote = null
                        }
                    }

                    ch == '"' || ch == '\'' -> stringQuote = ch
                    ch == '{' -> depth++
                    ch == '}' -> {
                        depth--
                        if (depth == 0) return sb.toString()
                    }
                }
                i++
            }

            return null
        }
        startIdx = text.indexOf(prefix, startIdx + prefix.length)
    }

    return null
}

private fun extractJsStringField(jsObject: String, fieldName: String): String? {
    val key = Pattern.quote(fieldName)
    val patterns = listOf(
        """"$key"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""",
        """'$key'\s*:\s*'([^'\\]*(?:\\.[^'\\]*)*)'""",
        """\b$key\b\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)""",
        """\b$key\b\s*:\s*'([^'\\]*(?:\\.[^'\\]*)*)'"""
    )

    for (pattern in patterns) {
        Pattern.compile(pattern, Pattern.CASE_INSENSITIVE).matcher(jsObject).let { matcher ->
            if (matcher.find()) return matcher.group(1).unescapeJsString()
        }
    }

    return null
}

private fun String.unescapeJsString(): String =
    replace("\\\"", "\"")
        .replace("\\/", "/")
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\t", "\t")
        .replace("\\\\", "\\")
        .replace(Regex("""\\u([0-9a-fA-F]{4})""")) { match ->
            match.groupValues[1].toInt(16).toChar().toString()
        }

private fun String.fixProtocol(baseUrl: String): String =
    when {
        startsWith("//") -> "https:$this"
        startsWith("http://") || startsWith("https://") -> this
        startsWith("/") && baseUrl.isNotBlank() -> getWithDomain(baseUrl)
        else -> this
    }

fun getUrlsData(
    scriptData: String,
    regex: Regex,
    simpleRegex: Regex,
    require: Boolean,
    fileEnds: String = "(.mp4|.m3u8|.mpd)"
): AnwapUrl {
    var data = findByGroup(scriptData.inlineText(), regex, 1).orEmpty()
    if (data.isBlank()) {
        data = findByGroup(scriptData.inlineText(), simpleRegex, 1).orEmpty()
    }
    if (data.isBlank() && scriptData.isNotBlank()) {
        val jsonObject = JSONObject(scriptData.substringAfter("PlayerjsPoster").substring(1).substringBefore("})")+"}")
        data = jsonObject["file"].toString()
    }
    if (data.isNotBlank()) {
        val encryptedData = data.cleanAnwapEncryptedData()
        val decodedData = encryptedData.getDecodedData()
        val urls = if (decodedData.contains("m3u8") || decodedData.contains("mp4") || decodedData.contains("mpd")) {
            getUrlsFromFile(decodedData, fileEnds)
        } else {
            val urlData = getUrlData(decodedData, require, data)
            val file = urlData.file.orEmpty()
            getUrlsFromFile(file, fileEnds)
        }
        val nonASCII = urls.find {
            "[^\\u0000-\\u007F]+".toRegex() in it
        }
        val incorrectUrls = urls.filter {
            !it.endsWith("m3u8") && !it.endsWith("mp4") && !it.endsWith("mpd")
        }
        if (incorrectUrls.isNotEmpty()) {
            println("fail decrypted data -> $data")
            error("urls has fail format '$urls'")
        }
        if (nonASCII != null) {
            println("fail decrypted data -> $data")
            error("urls has nonASCII symbols '$urls'")
        }
        if (urls.isEmpty()) {
            val s = StringBuilder().apply {
                append("data:$data")
                append("\ndecodedData:$decodedData\n")
            }.toString()
            println("empty urls by data -> $s")
        }
        return AnwapUrl(urls = urls)
    }
    return AnwapUrl()
}

private fun getUrlData(decodedData: String, require: Boolean, data: String): AnwapUrl {
    val urlData = try {
        Json.decodeFromString(decodedData)
    } catch (e: Exception) {
        if (require) {
            throw ParsingRetryException(
                StringBuilder().apply {
                    append("data:$data")
                    append("\ndecodedData:$decodedData\n")
                    append("error:${e.stackTraceToString()}")
                }.toString()
            )
        } else {
            println(
                StringBuilder().apply {
                    append("error:${e.stackTraceToString()}")
                }.toString()
            )
            AnwapUrl()
        }
    }
    return urlData
}

fun getUrlsFromFile(file: String, fileEnds: String = "(.mp4|.m3u8|.mpd)"): List<String> =
    file.split("\\sor\\s".toRegex())
        .map { it.substringBefore("\",\"") }
        .filter { "^http(s?).*?$fileEnds$".toRegex().matches(it) }

fun getSeasonsLinks(page: Element): List<String> {
    return page.select(Selectors.SEASONS).map { it.attr(Selectors.SEASONS_ATTR) }
}

fun getAllEpisodes(page: Element): Int {
    val elements = page.select(Selectors.SEASONS)
    val list = elements.map {
        findByGroup(
            input = it.text().inlineText(),
            regex = Selectors.EPISODES_REGEXP.toRegex(),
            group = 1
        )
    }
    return list.sumOf { it!!.toInt() }
}

fun getSumEpisodesBySeason(page: Element, season: Int): Int {
    val elements = page.select(Selectors.SEASONS)
    val list = elements.map {
        findByGroup(
            input = it.text().inlineText(),
            regex = Selectors.EPISODES_REGEXP.toRegex(),
            group = 1
        )
    }
    return list[season]!!.toInt()
}

fun getEpisodesLinks(page: Element): List<String> {
    return page.select(Selectors.EPISODES).map { it.attr(Selectors.HREF_ATTR) }
}

fun getEpisodesNames(page: Element): List<String> {
    return page.select(Selectors.EPISODES).map { it.text() }
}

fun getAllDownloadLinks(page: Element): List<String> {
    return page.select(Selectors.DOWNLOAD_LINK).map { it.attr(Selectors.HREF_ATTR) }
}

fun Element.getAllCinemaLinks(): List<String> =
    select(Selectors.ALL_CINEMA_LINKS).map { it.attr(Selectors.HREF_ATTR) }

/** Лучшая (самое высокое качество) ссылка на скачивание MP4 фильма: .blms .tl2 a.strong */
fun Element.getBestFilmCinemaLink(): String? =
    selectFirst(Selectors.BEST_FILM_CINEMA_LINK)
        ?.attr(Selectors.HREF_ATTR)
        ?.takeIf { it.isNotBlank() }

/**
 * Проверяет, является ли URL прямой ссылкой на видеофайл.
 * Использует contains вместо endsWith, чтобы корректно обрабатывать query-параметры
 * (например https://cdn/.../video.mp4?token=abc&e=123).
 */
fun isPlayableVideoUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val normalized = url.lowercase()
    return normalized.contains(".mp4") ||
            normalized.contains(".m3u8") ||
            normalized.contains(".mpd")
}

/**
 * Убирает из HD-списка ссылки, которые уже есть в SD-списке.
 *
 * На текущей разметке сайта `<script>` с `changevideo` содержит и ветку `kino`
 * (SD PlayerjsPoster), и ветку `kinohd` (iframe). Раньше парсер читал один и тот же
 * PlayerjsPoster дважды и показывал SD-ссылку с подписью «HD». Дубликат в HD
 * вводит в заблуждение и мешает корректно определить отсутствие HD.
 */
fun dedupeHdSources(cinema: AnwapUrl, hd: AnwapUrl): AnwapUrl {
    val sd = cinema.urls.filter { it.isNotBlank() }.toSet()
    return hd.copy(urls = hd.urls.filter { it.isNotBlank() && it !in sd })
}

fun getSerialIframeLink(page: Element): String {
    var serialIframeLink =
        page.selectFirst(Selectors.SERIAL_IFRAME)?.attr(Selectors.IFRAME_ATTR).orEmpty()
    if (serialIframeLink.isBlank()) {
        val scriptData = page.selectFirst(Selectors.SERIAL_IFRAME_SCRIPT)?.data().orEmpty()
        serialIframeLink =
            findByGroup(scriptData, Selectors.IFRAME_SRC_REGEXP.toRegex(), 1).orEmpty()
    }
    return serialIframeLink
}

fun getSeasons(page: Element): List<SerialSeason> {
    val seasonsData = page.selectFirst(Selectors.SERIAL_IFRAME_SCRIPT_SEASONS)?.data().orEmpty()
    if (seasonsData.isEmpty()) {
        return emptyList()
    }
    val data = findByGroup(
        input = seasonsData.inlineText(),
        regex = Selectors.SERIAL_EPISODES_REGEXP.toRegex(),
        group = 1
    ).orEmpty()
    val serialText = try {
        data.replace("\\$\\{(\\w+)}".toRegex(), "$1")
    } catch (e: Exception) {
        Timber.e(e)
        data
    }
    val seasons = try {
        serialText.fromJsonToList<SerialSeason>(
            GsonBuilder()
                .setLenient()
                .registerTypeAdapter(
                    ArrayList::class.java,
                    JsonDeserializer { json, _, _ -> readSeasons(json) }
                )
                .create())
    } catch (e: Exception) {
        println("data:$data")
        println("serialText:$serialText")
        e.printStackTrace()
        val s = StringBuilder().apply {
            append("data:$data")
            append("\nserialText:$serialText\n")
            append("error:${e.stackTraceToString()}")
        }.toString()
        throw Exception(s)
    }
    seasons.forEach { season ->
        season.apply {
            this.episodes = episodes.map { episode ->
                episode.copy(
                    dash = episode.dash.replace("\\s+".toRegex(), ""),
                    hls = episode.hls.replace("\\s+".toRegex(), ""),
                    poster = episode.poster.replace("\\s+".toRegex(), ""),
                )
            }
        }
    }
    return seasons.sortedBy { it.id }
}
