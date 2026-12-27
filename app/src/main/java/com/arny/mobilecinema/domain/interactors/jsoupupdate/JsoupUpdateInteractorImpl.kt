package com.arny.mobilecinema.domain.interactors.jsoupupdate

import com.arny.mobilecinema.data.repository.AppConstants
import com.arny.mobilecinema.data.models.DataResult
import com.arny.mobilecinema.data.models.DataResultWithProgress
import com.arny.mobilecinema.data.network.jsoup.JsoupService
import com.arny.mobilecinema.data.network.jsoup.JsoupServiceHelper
import com.arny.mobilecinema.data.network.jsoup.LogLevel
import com.arny.mobilecinema.data.utils.cleanAnwapEncryptedData
import com.arny.mobilecinema.data.utils.getDecodedData
import com.arny.mobilecinema.data.utils.getDomainName
import com.arny.mobilecinema.data.utils.getJsoupDuration
import com.arny.mobilecinema.data.utils.getProgress
import com.arny.mobilecinema.data.utils.getProgressPersent
import com.arny.mobilecinema.data.utils.getRemain
import com.arny.mobilecinema.data.utils.getWithDomain
import com.arny.mobilecinema.data.utils.loadingText
import com.arny.mobilecinema.data.utils.noticeText
import com.arny.mobilecinema.data.utils.printTime
import com.arny.mobilecinema.domain.models.AnwapUrl
import com.arny.mobilecinema.domain.models.CinemaUrlData
import com.arny.mobilecinema.domain.models.EpisodeLink
import com.arny.mobilecinema.domain.models.LoadingData
import com.arny.mobilecinema.domain.models.Movie
import com.arny.mobilecinema.domain.models.MovieType
import com.arny.mobilecinema.domain.models.SerialEpisode
import com.arny.mobilecinema.domain.models.SerialSeason
import com.arny.mobilecinema.domain.models.SiteSearchItem
import com.arny.mobilecinema.domain.models.UpdateType
import com.arny.mobilecinema.domain.models.withPlayableSourceUrls
import com.arny.mobilecinema.domain.repository.JsoupUpdateRepository
import com.arny.mobilecinema.domain.repository.UpdateRepository
import com.arny.mobilecinema.domain.search.SearchRelevance
import data.models.AnwapSeasonPlaylist
import data.utils.isNumeric
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import timber.log.Timber
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal const val NOT_FOUND_MESSAGE = "Страница не найдена на сайте (404)"

/**
 * Считает обработанные серии сериала и зеркалит прогресс в общий поток LoadingData.
 * Обновления идут по одной серии, чтобы долгие сетевые запросы не оставляли UI
 * с неопределённым спиннером.
 */
private class SerialProgressTracker(
    private val flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>,
    private val totalEpisodes: Int,
    val totalSeasons: Int,
) {
    private var completedEpisodes = 0

    suspend fun stage(stage: String) {
        emit(stage)
    }

    suspend fun episodesAdded(count: Int, stage: String) {
        completedEpisodes += count.coerceAtLeast(0)
        emit(stage)
    }

    private suspend fun emit(stage: String) {
        flowCollector.emit(
            loading(
                SerialUpdateProgress(
                    completedEpisodes = completedEpisodes,
                    totalEpisodes = totalEpisodes,
                    stage = stage,
                ).toProgressMap()
            )
        )
    }
}

class JsoupUpdateInteractorImpl constructor(
    private val jsoupService: JsoupService,
    private val repository: JsoupUpdateRepository,
    private val updateRepository: UpdateRepository,
    private val helper: JsoupServiceHelper,
) : JsoupUpdateInteractor {
    private companion object {
        const val MAX_TRYING = 3
        const val IGNORE_COUNT_MAX = 30
        const val VENOM_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        /** Разбор одиночной карточки идёт без UI-прогресса — прогресс не нужен. */
        private val NO_PROGRESS = FlowCollector<DataResultWithProgress<LoadingData>> { }
    }

    private var loadPageTime = 0L

    @Volatile
    private var isParsing = true

    @Volatile
    private var curTry = 1

    @Volatile
    private var cinemaPage = 0

    @Volatile
    private var serialPage = 0
    private val linkAv = mutableListOf<Long>()
    private val pageAv = mutableListOf<Long>()
    private val noticeAv = mutableListOf<Long>()

    @Volatile
    private var ignoreCount = 0

    @Volatile
    private var currentParsingType = ""

    @Volatile
    private var isFullParsing = false

    override suspend fun parsing(flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>) {
        withContext(Dispatchers.IO) {
            parsingAll(
                pageStart = 0,
                parseType = Selectors.TYPE_ALL,
                updateType = true,
                flowCollector = flowCollector
            )
        }
    }

    private suspend fun parsingAll(
        pageStart: Int,
        parseType: String,
        updateType: Boolean,
        flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>
    ) {
        resetParsing()
        if (updateType) {
            updateParsingType(parseType)
        }
        val urlAdd = initParseUrl(currentParsingType)
        try {
            mainParsingByType(urlAdd, pageStart, currentParsingType, flowCollector)
        } catch (e: Exception) {
            when (e) {
                is ParsingStopException -> {
                    if (isFullParsing) {
                        updateParsingType(currentParsingType)
                        isFullParsing = false
                        parsingAll(
                            pageStart = 0,
                            parseType = currentParsingType,
                            updateType = false,
                            flowCollector = flowCollector
                        )
                    } else {
                        throw e
                    }
                }

                else -> throw e
            }
        }
    }

    private fun resetParsing() {
        isParsing = true
        loadPageTime = 0
    }

    private fun initParseUrl(parseType: String): String = when (parseType) {
        Selectors.TYPE_FILMS -> Selectors.FILMS_URL
        Selectors.TYPE_SERIALS -> Selectors.SERIALS_URL
        else -> Selectors.FILMS_URL
    }

    private fun updateParsingType(parseType: String) {
        currentParsingType = when (parseType) {
            Selectors.TYPE_ALL -> {
                isFullParsing = true
                Selectors.TYPE_FILMS
            }

            Selectors.TYPE_FILMS -> Selectors.TYPE_SERIALS
            Selectors.TYPE_SERIALS -> Selectors.TYPE_FILMS
            else -> Selectors.TYPE_FILMS
        }
    }

    private suspend fun mainParsingByType(
        urlAdd: String,
        startPage: Int,
        parsingType: String,
        flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>
    ) {
        val baseUrl = updateRepository.baseUrl
        val url = baseUrl + urlAdd
        val pages = getPagesCount(loadPage(url))
        val globalStart = System.currentTimeMillis()
        for (page in startPage..pages) {
            savePage(parsingType, page)
            flowCollector.emit(loading(UpdateType.PAGE_NEW to "$page"))
            val pageTimeStart = System.currentTimeMillis()
            val filmLinks = getParsingLinks(
                baseUrl,
                page,
                parsingType
            )
            val size = filmLinks.size
            parseLinks(
                fCollector = flowCollector,
                filmLinks = filmLinks,
                page = page,
                pages = pages,
                size = size,
                globalStart = globalStart,
                pageTimeStart = pageTimeStart,
            )
        }
    }

    private suspend fun getParsingLinks(
        url: String,
        page: Int,
        parseType: String
    ): List<String> {
        val pageUrl = getPageUrl(url, page, parseType)
        val document = loadPage(pageUrl)
        return getFilmLinks(document, document.location())
    }

    private suspend fun parseLinks(
        fCollector: FlowCollector<DataResultWithProgress<LoadingData>>,
        filmLinks: List<String>,
        page: Int,
        pages: Int,
        size: Int,
        globalStart: Long,
        pageTimeStart: Long,
    ) {
        // Перебираем каждый фильм и обновляем прогресс на каждом
        for ((linkId, filmLink) in filmLinks.withIndex()) {
            yield()
            if (!isParsing) {
                throw ParsingStopException("Парсинг завершен")
            }

            // Рассчитываем общий прогресс
            // page начинается с 0, поэтому (page + 1) - это текущая страница (1..pages)
            // Добавляем прогресс внутри страницы: linkId/size показывает сколько фильмов обработано на текущей странице
            val progressInsidePage = if (size > 0) (linkId.toFloat() / size.toFloat()) else 0f
            val overallProgress = if (pages > 0) {
                // Формула: (номер страницы + прогресс внутри страницы) / всего страниц * 100
                ((page.toFloat() + 1f + progressInsidePage) / pages.toFloat() * 100f)
                    .toInt()
                    .coerceIn(1, 100)
            } else {
                -1
            }

            // Отправляем готовый процент (0-100) и TOTAL_COUNT = 100
            fCollector.emit(loading(UpdateType.CURRENT_INDEX to overallProgress.toString()))
            fCollector.emit(loading(UpdateType.TOTAL_COUNT to "100"))

            val linkTimeStart = System.currentTimeMillis()
            parseLink(fCollector, filmLink)
            fCollector.emit(loading(UpdateType.PAGE_CURRENT_LINK to "Страница ${page + 1} из $pages, запись ${linkId + 1} из $size"))
            fCollector.emit(loading(UpdateType.PROGRESS1 to "${getProgress(linkId + 1, size)}"))
            fCollector.emit(
                getUpdateInfo(
                    linkId,
                    size,
                    linkTimeStart,
                    globalStart,
                    UpdateType.TIME,
                    linkAv,
                    10
                )
            )
        }
        fCollector.emit(getNoticeInfo(page, pages, pageTimeStart, UpdateType.NOTICE, noticeAv, 10))
        fCollector.emit(loading(UpdateType.PROGRESS2 to "${getProgress(page, pages)}"))
        fCollector.emit(
            getUpdateInfo(
                page,
                pages,
                pageTimeStart,
                globalStart,
                UpdateType.TIME2,
                pageAv,
                10
            )
        )
    }

    private fun savePage(parseType: String, cPage: Int) {
        when (parseType) {
            Selectors.TYPE_FILMS -> {
                if (cinemaPage != cPage) {
                    cinemaPage = cPage
                }
            }

            else -> {
                if (serialPage != cPage) {
                    serialPage = cPage
                }
            }
        }
    }

    override fun stopParsing(): Boolean {
        isParsing = false
        return true
    }

    private suspend fun parseLink(
        flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>,
        filmLink: String,
        updateToNow: Boolean = false,
    ) {
        flowCollector.emit(loading(UpdateType.URL to filmLink))
        val url = filmLink.removeDomain()
        val dbMovie = repository.selectMovieByUrl(url)
        try {
            val doc = loadPage(filmLink)
            val code = doc.connection().response().statusCode()
            // 404 разбирать нечем: страница ошибки иначе превращалась в «фильм» с названием
            // «Ошибка 404», а поток не завершался — сервис висел, спиннер в деталях крутился вечно.
            if (code == 404) {
                val known = dbMovie
                flowCollector.emit(loading(UpdateType.LINK to NOT_FOUND_MESSAGE))
                flowCollector.emit(
                    loading(
                        UpdateType.MOVIE to (known?.toString() ?: filmLink),
                        success = false,
                        complete = true,
                    )
                )
                curTry = 1
                if (known != null) {
                    if (ignoreCount >= IGNORE_COUNT_MAX) isParsing = false
                    ignoreCount++
                }
                // Локальные данные не трогаем: карточка могла исчезнуть с сайта,
                // но сохранённые ссылки продолжают работать.
                return
            }
            val anwapMovie = getAnwapMovie(
                doc = doc,
                full = false,
                filmLink = filmLink,
                updateToNow = updateToNow,
                flowCollector = flowCollector
            )
            flowCollector.emit(loading(UpdateType.TITLE to "\"${anwapMovie.title}\""))
            when {

                dbMovie == null -> {
                    val message = "Новая загрузка \"${anwapMovie.title}\""
                    flowCollector.emit(loading(UpdateType.LINK to message))
                    val movie = getAnwapMovie(
                        doc = doc,
                        full = true,
                        filmLink = filmLink,
                        updateToNow = updateToNow,
                        flowCollector = flowCollector
                    )
                    val checkDuplicates = checkDuplicates(
                        filmLink = filmLink,
                        newMovie = movie,
                        strongCheck = true
                    )
                    if (checkDuplicates) {
                        repository.insertMovie(movie)
                    }
                    curTry = 1
                    ignoreCount = 0
                    flowCollector.emit(loading(UpdateType.MOVIE to movie.toString()))
                }

                !dbMovie.hasAllVideoData() || dbMovie.needsHdBackfill() -> {
                    val message =
                        "Обновление c \"${dbMovie.title}\" ${dbMovie.pageUrl} на \"${anwapMovie.title}\" ${anwapMovie.pageUrl}"
                    flowCollector.emit(loading(UpdateType.LINK to message))
                    val movie = getAnwapMovie(
                        doc = doc,
                        full = true,
                        filmLink = filmLink,
                        updateToNow = updateToNow,
                        flowCollector = flowCollector
                    )
                    flowCollector.emit(loading(UpdateType.MOVIE to movie.toString()))
                    checkDuplicates(
                        filmLink = filmLink,
                        newMovie = movie,
                        strongCheck = false
                    )
                    updateComplete(movie, dbMovie, flowCollector)
                }

                anwapMovie.title != dbMovie.title -> {
                    val time =
                        "Обновление c \"${dbMovie.title}\" ${dbMovie.pageUrl} на \"${anwapMovie.title}\" ${anwapMovie.pageUrl}"
                    flowCollector.emit(loading(UpdateType.LINK to time))
                    val movie = getAnwapMovie(
                        doc = doc,
                        full = true,
                        filmLink = filmLink,
                        updateToNow = updateToNow,
                        flowCollector = flowCollector
                    )
                    flowCollector.emit(loading(UpdateType.MOVIE to movie.toString()))
                    checkDuplicates(
                        filmLink = filmLink,
                        newMovie = movie,
                        strongCheck = false
                    )
                    updateComplete(movie, dbMovie, flowCollector)
                }

                isUpdateByUpdateTime(anwapMovie, dbMovie, updateToNow) -> {
                    val oldTime = dbMovie.info.updated.printTime()
                    val newTime = anwapMovie.info.updated.printTime()
                    val time = "Обновление \"${anwapMovie.title}\" c $oldTime на $newTime"
                    Timber.d(time)
                    flowCollector.emit(loading(UpdateType.LINK to time))
                    val movie = getAnwapMovie(
                        doc = doc,
                        full = true,
                        filmLink = filmLink,
                        updateToNow = updateToNow,
                        flowCollector = flowCollector
                    )
                    checkDuplicates(
                        filmLink = filmLink,
                        newMovie = movie,
                        strongCheck = false
                    )
                    updateComplete(movie, dbMovie, flowCollector)
                }

                else -> {
//                    val oldTime = dbMovie.info.updated.printTime()
//                    flowCollector.emit(isInitValid(UpdateType.LINK to "Уже имеется ${dbMovie.title} с датой $oldTime"))
//                    flowCollector.emit(isInitValid(UpdateType.MOVIE to dbMovie.toString()))
                    curTry = 1
                    if (ignoreCount >= IGNORE_COUNT_MAX) {
                        isParsing = false
                    }
                    ignoreCount++
                }
            }
        } catch (e: Exception) {
            when (e) {
                is ParsingRetryException -> {
                    if (curTry <= MAX_TRYING) {
                        curTry++
                        Timber.d("Ошибка: не найдены ссылки ${filmLink}, пробуем еще раз, попыток $curTry из $MAX_TRYING")
                        flowCollector.emit(loading(UpdateType.MOVIE to "Ошибка ${e.message}, пробуем еще раз, попыток $curTry из $MAX_TRYING"))
                        parseLink(flowCollector, filmLink, updateToNow)
                    } else {
                        e.printStackTrace()
                        Timber.d("Ошибка: попыток $curTry из $MAX_TRYING\n ${e.message}")
                        flowCollector.emit(DataResultWithProgress.Error(e))
                    }
                }

                is ParsingIgnoreException -> {
                    e.printStackTrace()
                    Timber.d("Ошибка: не найдены ссылки для загрузки ${filmLink}, пропускаем")
                    flowCollector.emit(DataResultWithProgress.Error(e))
                }

                else -> {
                    e.printStackTrace()
                    flowCollector.emit(DataResultWithProgress.Error(e))
                }
            }
        }
    }

    private fun isUpdateByUpdateTime(
        anwapMovie: Movie,
        dbMovie: Movie?,
        updateToNow: Boolean
    ): Boolean {
        val newTime = anwapMovie.info.updated
        val dbTime = dbMovie?.info?.updated ?: 0L
        return updateToNow ||
                TimeUnit.MILLISECONDS.toHours(newTime - dbTime) > 1
    }

    private suspend fun updateComplete(
        movie: Movie,
        dbMovie: Movie,
        flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>
    ) {
        val updateMovie = repository.updateMovie(
            movie = movie,
            dbId = dbMovie.dbId,
        )
        val s = if (updateMovie) {
            "Успешно"
        } else {
            "Не успешно"
        }
        curTry = 1
        ignoreCount = 0
        flowCollector.emit(
            loading(
                params = UpdateType.TITLE to "\"${movie.title}\" $s",
                complete = true,
                success = true
            )
        )
        flowCollector.emit(
            loading(
                UpdateType.MOVIE to movie.toString(),
                success = updateMovie,
                complete = true
            )
        )
    }

    private fun checkDuplicates(filmLink: String, newMovie: Movie, strongCheck: Boolean): Boolean {
        val dbMovie = repository.selectMovieByImg(newMovie.img)
        return when {
            strongCheck && dbMovie != null -> {
                Timber.d("Уже имеется $filmLink c названием ${dbMovie.title}")
                false
            }

            filmLink.contains("films") && newMovie.type != MovieType.CINEMA -> {
                error("Несовпадение типов")
            }

            filmLink.contains("serials") && newMovie.type != MovieType.SERIAL -> {
                error("Несовпадение типов")
            }

            else -> true
        }
    }

    private suspend fun loadPage(
        url: String
    ): Document {
        val start = System.currentTimeMillis()
        val domainName = getDomainName(url)
        val domain = domainName.substringAfter("//")
        val path = url.substringAfter(domainName)
        return try {
            val delayMin = 1500L
            val delayMax = 2500L
            val needDelay = loadPageTime in 1L..delayMax
            val document = jsoupService.loadPage(
                url = url,
                requestHeaders = JsoupServiceHelper.getInstance().headers,
                currentProxy = null,
                needDelay = needDelay,
                delayMin = delayMin,
                delayMax = delayMax,
                timeout = 30000,
                logLevel = LogLevel.NONE,
                resetCookie = false,
                domain = domain,
                path = path
            )
            loadPageTime = System.currentTimeMillis() - start
            document
        } catch (ex: Exception) {
            loadPageTime = System.currentTimeMillis() - start
            throw ex
        }
    }

    private suspend fun loadUrl(
        url: String,
    ): String {
        val start = System.currentTimeMillis()
        return try {
            val delayMin = 1500L
            val delayMax = 2500L
            val needDelay = loadPageTime in 1L..delayMax
            val document = jsoupService.loadUrl(
                url = url,
                requestHeaders = helper.headers,
                needDelay = needDelay,
                delayMin = delayMin,
                delayMax = delayMax,
                timeout = 5000,
                changeUA = false,
                logLevel = LogLevel.NONE,
                resetCookie = true
            )
            loadPageTime = System.currentTimeMillis() - start
            document
        } catch (ex: Exception) {
            ex.printStackTrace()
            ""
        }
    }

    private fun getUpdateInfo(
        i: Int,
        pages: Int,
        timeStart: Long,
        timeStartGlobal: Long,
        key: String,
        list: MutableList<Long>,
        maxAverage: Int,
    ): DataResultWithProgress<LoadingData> {
        val progress = getProgressPersent(i, pages)
        val remainStr = getRemain(i, pages, timeStart, list, maxAverage)
        val duration = getJsoupDuration(timeStart)
        val durationGlobal = getJsoupDuration(timeStartGlobal)
        val text = loadingText(
            index = i,
            size = pages,
            progress = progress,
            duration = duration,
            durationGlobal = durationGlobal,
            remainStr = remainStr,
        )
        return loading(key to text)
    }

    private fun getNoticeInfo(
        i: Int,
        pages: Int,
        timeStart: Long,
        key: String,
        list: MutableList<Long>,
        maxAverage: Int,
    ): DataResultWithProgress<LoadingData> {
        val progress = getProgressPersent(i, pages)
        val remainStr = getRemain(i, pages, timeStart, list, maxAverage)
        val text = noticeText(
            index = i,
            size = pages,
            progress = progress,
            remainStr = remainStr,
        )
        return loading(key to text)
    }

    override suspend fun getPageData(
        url: String,
        updateToNow: Boolean,
        flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>
    ) {
        withContext(Dispatchers.IO) {
            parseLink(
                flowCollector = flowCollector,
                filmLink = url,
                updateToNow = updateToNow,
            )
        }
    }

    override suspend fun searchOnSite(query: String, page: Int, searchType: String): DataResult<List<SiteSearchItem>> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isBlank()) {
                return@withContext DataResult.Success(emptyList())
            }
            try {
                val baseUrl = updateRepository.baseUrl.trimEnd('/')
                val encoded = URLEncoder.encode(trimmed, "UTF-8")
                val vid = when (searchType) {
                    AppConstants.SearchType.ACTORS -> "3"
                    AppConstants.SearchType.DIRECTORS -> "4"
                    else -> Selectors.SEARCH_VID_TITLES
                }
                val films = mutableListOf<SiteSearchItem>()
                val serials = mutableListOf<SiteSearchItem>()
                // Фильмы идут первыми: у сайта поиск сериалов строго по названию и для
                // латинского запроса он часто пуст, а точное совпадение среди фильмов
                // не должно оказываться ниже одинаково нулевых сериалов.
                val filmsUrl = "$baseUrl${Selectors.SEARCH_FILMS_URL}" +
                        "?${Selectors.SEARCH_FILMS_QUERY_PARAM}=$encoded" +
                        "&${Selectors.SEARCH_VID_PARAM}=${vid}" +
                        "&${Selectors.SEARCH_PAGE_PARAM}=$page"
                films.addAll(loadSearchItems(filmsUrl))
                if (searchType == AppConstants.SearchType.TITLE) {
                    // У сериалов тоже есть пагинация, но размер страницы другой (20 против 10),
                    // поэтому стоп-условие считается отдельно по секциям — см. domain/search/SearchPaging.
                    val serialsUrl = "$baseUrl${Selectors.SEARCH_SERIALS_URL}" +
                            "?${Selectors.SEARCH_SERIALS_QUERY_PARAM}=$encoded" +
                            "&${Selectors.SEARCH_VID_PARAM}=${vid}" +
                            "&${Selectors.SEARCH_PAGE_PARAM}=$page"
                    serials.addAll(loadSearchItems(serialsUrl))
                }
                val items = (films + serials).distinctBy { it.pageUrl }
                DataResult.Success(
                    SearchRelevance.rank(trimmed, items) { item ->
                        listOf(item.title, item.origTitle)
                    }
                )
            } catch (e: Exception) {
                Timber.e(e, "searchOnSite failed")
                DataResult.Error(e)
            }
        }

    /**
     * Карточки со страницы результатов. Когда сайт пишет «ничего не найдено», он ниже
     * показывает fallback-подборку в той же разметке — её отбрасываем, иначе поиск
     * выдаёт чужие тайтлы как свои результаты.
     */
    private suspend fun loadSearchItems(url: String): List<SiteSearchItem> {
        val document = loadPage(url)
        return getSearchPageItems(document, document.location())
    }

    override suspend fun fetchAndSaveMovieCard(url: String): DataResult<Long> =
        withContext(Dispatchers.IO) {
            try {
                val filmLink = if (url.startsWith("http", ignoreCase = true)) {
                    url
                } else {
                    updateRepository.baseUrl.trimEnd('/') + "/" + url.trimStart('/')
                }
                val document = loadPage(filmLink)
                // Только шапка карточки: серии (десятки запросов) и ссылки на видео
                // дозагрузит UpdateService уже на экране деталей.
                val movie = getAnwapMovie(
                    doc = document,
                    full = false,
                    filmLink = filmLink,
                    flowCollector = NO_PROGRESS,
                )
                if (!movie.hasUsableTitle()) {
                    DataResult.Error(ParsingIgnoreException("Пустая карточка $filmLink"))
                } else {
                    val dbId = saveMovieCard(movie)
                    if (dbId <= 0L) {
                        DataResult.Error(IllegalStateException("Не удалось сохранить ${movie.pageUrl}"))
                    } else {
                        DataResult.Success(dbId)
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "fetchAndSaveMovieCard failed")
                DataResult.Error(e)
            }
        }

    /**
     * Запись быстрой карточки.
     *
     * Уже имеющуюся строку урезанными данными не перезаписываем: в них нет серий и ссылок,
     * такая перезапись стёрла бы всё, что уже разобрано (для этого есть UpdateService).
     * Исключение — битая строка без заголовка: её как раз полезно заменить.
     */
    private suspend fun saveMovieCard(movie: Movie): Long {
        val existing = repository.selectMovieByUrl(movie.pageUrl)
        if (existing != null && existing.dbId > 0L) {
            if (existing.title.isBlank()) {
                repository.updateMovie(movie = movie, dbId = existing.dbId)
            }
            return existing.dbId
        }
        val inserted = repository.insertMovie(movie)
        return if (inserted) {
            repository.selectMovieByUrl(movie.pageUrl)?.dbId ?: 0L
        } else {
            0L
        }
    }

    private suspend fun getAnwapMovie(
        doc: Document,
        full: Boolean,
        filmLink: String,
        updateToNow: Boolean = false,
        flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>,
    ): Movie {
        val page = doc.select(Selectors.PAGE).firstOrNull()
        requireNotNull(page)
        val location = doc.location()
        val id = getMovieId(location)
        val type = getMovieType(location)
        val title = getTitle(page)
        val img = getImg(page, location)
        val parsedInfo = getInfo(page)
        val info = if (full) {
            parsedInfo.copy(detailsFetchedAt = System.currentTimeMillis())
        } else {
            parsedInfo
        }
        var cinemaUrlData = CinemaUrlData()
        var seasons = emptyList<SerialSeason>()
        if (full) {
            if (type == MovieType.CINEMA) {
                flowCollector.emit(loading(UpdateType.PAGE_CURRENT_LINK to "Получаем данные фильма $title"))
                cinemaUrlData = getCinemaUrlData(page)
                cinemaUrlData = getMp4UrlData(page, location, cinemaUrlData)
                if (cinemaUrlData.isNoCinemaUrls()) {
                    throw ParsingRetryException("Не найдены ссылки на $filmLink")
                }
            } else {
                seasons = getSeasons(
                    page = page,
                    location = location,
                    filmLink = filmLink,
                    flowCollector = flowCollector
                )
            }
        }
        val movie = Movie(
            movieId = id,
            title = title,
            type = type,
            origTitle = info.origTitle,
            pageUrl = filmLink.removeDomain(),
            img = img,
            info = info,
            seasons = seasons.withPlayableSourceUrls(),
            cinemaUrlData = cinemaUrlData.withPlayableSourceUrls()
        )
        // Пустой разбор не должен затирать уже имеющуюся карточку в БД
        // (антибот/заглушка отдаётся с кодом 200 — парсится «успешно», но без данных).
        if (full && !movie.hasUsableData()) {
            throw ParsingIgnoreException(
                "Пустые данные карточки $filmLink: title=\"$title\", сезонов ${seasons.size}"
            )
        }
        return movie
    }

private suspend fun getCinemaUrlData(
        page: Element
    ): CinemaUrlData {
        var cinemaUrl = AnwapUrl()
        var hdUrl = AnwapUrl()

        val playerScriptData = page.selectFirst(Selectors.PAGE_SCRIPT)?.data()
            .orEmpty().trimIndent().trim()
        if (playerScriptData.isNotBlank()) {
            cinemaUrl = getUrlsData(
                scriptData = playerScriptData,
                regex = Selectors.KINO_REGEXP.toRegex(),
                simpleRegex = Selectors.SIMPLE_REGEXP.toRegex(),
                require = true,
            )
        }

        val kinohdScriptData = page.selectFirst(Selectors.KINO_HD_SCRIPT)?.data()
            .orEmpty().trimIndent().trim()
        if (kinohdScriptData.isNotBlank()) {
            hdUrl = getUrlsData(
                scriptData = kinohdScriptData,
                regex = Selectors.KINO_REGEXP.toRegex(),
                simpleRegex = Selectors.SIMPLE_REGEXP.toRegex(),
                require = true,
            )
        }

        if (cinemaUrl.urls.isEmpty() && kinohdScriptData.isNotBlank()) {
            cinemaUrl = hdUrl
            hdUrl = AnwapUrl()
        }

        val titleScriptData = page.selectFirst(Selectors.KINO_HD_SCRIPT2)?.data()
            .orEmpty().trimIndent().trim()
        if (titleScriptData.isNotBlank() && hdUrl.urls.isEmpty()) {
            val titleUrl = getUrlsData(
                scriptData = titleScriptData,
                regex = Selectors.KINO_REGEXP.toRegex(),
                simpleRegex = Selectors.SIMPLE_REGEXP.toRegex(),
                require = true,
            )
            if (titleUrl.urls.isNotEmpty()) {
                hdUrl = titleUrl
            }
        }

        val venomEmbedUrl = getVenomEmbedUrl(page)
        if (!venomEmbedUrl.isNullOrBlank()) {
            val venomData = loadVenomCinemaUrlData(
                venomEmbedUrl = venomEmbedUrl,
                referer = page.ownerDocument()?.location().orEmpty()
            )
            val venomCinemaUrls = venomData.cinemaUrl?.urls.orEmpty()
            val venomUrls = (
                    venomCinemaUrls.filter { it.contains(".m3u8", ignoreCase = true) } +
                            venomData.hdUrl?.urls.orEmpty() +
                            venomCinemaUrls.filterNot { it.contains(".m3u8", ignoreCase = true) }
                    )
                .filter { it.isNotBlank() }
                .distinct()
            if (venomUrls.isNotEmpty()) {
                hdUrl = AnwapUrl(urls = venomUrls)
            }
        }

        return CinemaUrlData(
            cinemaUrl = cinemaUrl,
            hdUrl = dedupeHdSources(cinemaUrl, hdUrl),
        )
    }

    private suspend fun loadVenomCinemaUrlData(
        venomEmbedUrl: String,
        referer: String,
        seasonId: Int? = null,
        episodeId: Int? = null
    ): CinemaUrlData {
        return runCatching {
            val refererDomain = getDomainName(referer).ifBlank { referer }
            val venomDoc = jsoupService.loadPage(
                url = venomEmbedUrl,
                requestHeaders = mapOf(
                    "Accept-Language" to "ru-RU,ru;q=0.9",
                    "Referer" to refererDomain,
                    "User-Agent" to VENOM_USER_AGENT,
                ),
                currentProxy = null,
                timeout = 30000,
                resetCookie = false
            )
            getVenomCinemaUrlData(venomDoc, seasonId, episodeId)
        }.getOrElse { error ->
            Timber.e(error, "VenomPlayer parsing failed: $venomEmbedUrl")
            CinemaUrlData()
        }
    }

private suspend fun getMp4UrlData(
        page: Element,
        location: String,
        cinemaUrlData: CinemaUrlData
    ): CinemaUrlData {
        var data = cinemaUrlData
        // Приоритет: лучшая ссылка на MP4 (a.strong), затем все остальные «Скачать»
        val candidates = buildList {
            page.getBestFilmCinemaLink()?.let(::add)
            addAll(page.getAllCinemaLinks())
        }.distinct()

        val playableUrls = mutableListOf<String>()
        val fallbackUrls = mutableListOf<String>()
        for (link in candidates) {
            val absoluteLink = link.getWithDomain(location)
            val resolvedLink = getMp4Link(absoluteLink)
            if (resolvedLink.isNullOrBlank() || !resolvedLink.startsWith("http")) {
                continue
            }
            if (isPlayableVideoUrl(resolvedLink)) {
                playableUrls.add(resolvedLink)
            } else {
                // Прямой mp4/m3u8/mpd получить не удалось — сохраняем исходный URL,
                // чтобы блок всегда дополнял cinemaUrl хотя бы одной ссылкой на скачивание
                fallbackUrls.add(resolvedLink)
            }
        }

        val urls = data.cinemaUrl?.urls.orEmpty().toMutableList()
        (playableUrls + fallbackUrls).forEach { url ->
            if (!urls.any { it == url }) {
                urls.add(url)
            }
        }
        if (urls.isNotEmpty()) {
            data = data.copy(cinemaUrl = AnwapUrl(urls = urls))
        }
        return data
    }

    private suspend fun getMp4Link(link: String?): String? {
        var result = link
        if (!result.isNullOrBlank() &&
            result.startsWith("http") &&
            !isPlayableVideoUrl(result)) {
            val url = loadUrl(result)
            if (url.startsWith("http")) {
                result = url.trim()
            }
        }
        return result
    }

    private suspend fun getSeasons(
        page: Element,
        location: String,
        filmLink: String,
        flowCollector: FlowCollector<DataResultWithProgress<LoadingData>>,
    ): List<SerialSeason> {
        // Результат: список сезонов
        val resultSeasons = mutableListOf<SerialSeason>()

        // Шаг 1: Получаем ссылки на сезоны
        val seasonsLinks = getSeasonsLinks(page)

        if (seasonsLinks.isEmpty()) {
            // Если ссылок на сезоны нет, завершаем выполнение
            return emptyList()
        }

        // Шаг 2: Получаем общее количество эпизодов
        val episodesCount = getAllEpisodes(page)
        val progress = SerialProgressTracker(
            flowCollector = flowCollector,
            totalEpisodes = episodesCount,
            totalSeasons = seasonsLinks.size,
        )
        progress.stage("Получаем список серий")

        // Шаг 3: Обрабатываем ссылки на сезоны через плейлист
        getByPlayList(seasonsLinks, resultSeasons, location, page, progress)

        // Сортируем сезоны по ID
        val seasons = resultSeasons.sortedBy { it.id }

        // Шаг 4: Проверяем, все ли эпизоды найдены
        var hasAllEpisodes = hasAllEpisodes(resultSeasons, episodesCount)

        if (!hasAllEpisodes) {
            // Шаг 5: Если не все эпизоды найдены, обрабатываем отсутствующие сезоны
            val absentSeasonsLinks = getAbsentSeasonsLinks(seasons, seasonsLinks)
            progress.stage("Проверяем дополнительные сезоны")

            for ((seasonId, link) in absentSeasonsLinks) {
                progress.stage("${serialEpisodeStage(seasonId, progress.totalSeasons)}: проверяем сезон")
                // Пробуем получить сезон из первого эпизода
                val season = getSeasonFromFirstEpisode(
                    loadPage(link.getWithDomain(location)),
                    location,
                    seasonId,
                    progress,
                )
                if (season != null) {
                    resultSeasons.add(season)
                } else {
                    // Если не удалось, получаем все эпизоды
                    getFullEpisodes(
                        i = seasonId - 1,
                        link = link,
                        location = location,
                        resultSeasons = resultSeasons,
                        progress = progress,
                    )
                }
            }
        }

        // Шаг 6: Проверяем снова, все ли эпизоды найдены
        hasAllEpisodes = hasAllEpisodes(resultSeasons, episodesCount)

        if (!hasAllEpisodes) {
            // Шаг 7: Если всё ещё не все эпизоды найдены, обрабатываем отсутствующие эпизоды
            progress.stage("Проверяем дополнительные серии")
            for ((i, link) in seasonsLinks.withIndex()) {
                if (resultSeasons.isNotEmpty()) {
                    getAbsentEpisodes(
                        i = i,
                        resultSeasons = resultSeasons,
                        link = link,
                        location = location,
                        progress = progress,
                    )
                } else {
                    getFullEpisodes(
                        i = i,
                        link = link,
                        location = location,
                        resultSeasons = resultSeasons,
                        progress = progress,
                    )
                }
            }
        }

        // Шаг 8: Итоговая проверка
        hasAllEpisodes = hasAllEpisodes(resultSeasons, episodesCount)

        if (!hasAllEpisodes) {
            // Если всё ещё не все эпизоды найдены, выбрасываем ошибку
            val sum = resultSeasons.sumOf { it.episodes.size }
            val abs = abs(episodesCount - sum)
            val diffOneOrZero = sum > episodesCount || abs <= 1

            if (!diffOneOrZero) {
                error("Не найдены все эпизоды $filmLink, $sum!=$episodesCount")
            }
        }

        // Возвращаем отсортированный список сезонов
        return resultSeasons.sortedBy { it.id }
    }

    private suspend fun getByPlayList(
        seasonsLinks: List<String>,
        resultSeasons: MutableList<SerialSeason>,
        location: String,
        sourcePage: Element,
        progress: SerialProgressTracker,
    ) {
        for ((ind, link) in seasonsLinks.withIndex()) {
            getEpisodesBySeasonPlaylist(ind, resultSeasons, link, location, sourcePage, progress)
        }
    }

    private suspend fun getEpisodesBySeasonPlaylist(
        i: Int,
        resultSeasons: MutableList<SerialSeason>,
        link: String,
        location: String,
        sourcePage: Element,
        progress: SerialProgressTracker,
    ) {
        val seasonId = i + 1
        progress.stage("${serialEpisodeStage(seasonId, progress.totalSeasons)}: получаем список серий")
        val page = loadPage(link.getWithDomain(location))
        val links = getEpisodesLinks(page)
        val episodeId = links.firstOrNull()?.substringAfterLast("/")
        if (episodeId != null) {
//            https://ma.anwap.today/serials/playlist_57202_h.txt
            val url = "${getDomainName(location)}/serials/playlist_${episodeId}_h.txt"
            val venomSourcePage = getSerialVenomSourcePage(sourcePage, page, links.firstOrNull(), location, seasonId)
            val season = getSeasonFromPlaylist(url, seasonId, venomSourcePage, location, progress)
            resultSeasons.add(season)
        }
    }

    private suspend fun getSeasonFromPlaylist(
        url: String,
        seasonId: Int,
        venomSourcePage: Element?,
        location: String,
        progress: SerialProgressTracker,
    ): SerialSeason {
        val data = getSeasonData(listOf(url))
        val episodes = mutableListOf<SerialEpisode>()
        val selectedEpisodes = selectPlaylistEpisodes(data.playlist.map { it.title.orEmpty() })
        for (selected in selectedEpisodes) {
            val index = selected.index
            val urlData = data.playlist[index]
            val episodeNumber = selected.episodeNumber
            val stage = serialEpisodeStage(
                season = seasonId,
                totalSeasons = progress.totalSeasons,
                episode = episodeNumber,
                totalEpisodesInSeason = selectedEpisodes.size,
            )
            progress.stage(stage)
            val urlsFromFile = getUrlsFromFile(urlData.file.orEmpty())
            val episode = SerialEpisode(
                id = (urlData.id?.toIntOrNull() ?: 0) + 1,
                episode = selected.episodeLabel,
                title = urlData.title.orEmpty(),
                hls = urlsFromFile.firstOrNull().orEmpty()
            )
            episodes.add(
                enrichSerialEpisodeWithVenom(
                    episode = episode,
                    venomSourcePage = venomSourcePage,
                    seasonId = seasonId,
                    episodeId = episodeNumber,
                    referer = location
                )
            )
            progress.episodesAdded(1, stage)
        }
        return SerialSeason(
            id = seasonId,
            episodes = episodes
        )
    }

    private suspend fun getSerialVenomSourcePage(
        sourcePage: Element,
        seasonPage: Element,
        firstEpisodeLink: String?,
        location: String,
        seasonId: Int
    ): Element? {
        val firstEpisodePage = firstEpisodeLink
            ?.takeIf { it.isNotBlank() }
            ?.let { link ->
                runCatching { loadPage(link.getWithDomain(location)) }
                    .getOrElse { error ->
                        Timber.e(error, "Failed to load first serial episode for Venom source: $link")
                        null
                    }
            }
        if (firstEpisodePage != null && getVenomEmbedUrl(firstEpisodePage, seasonId, 1) != null) {
            return firstEpisodePage
        }
        if (getVenomEmbedUrl(sourcePage, seasonId, 1) != null) return sourcePage
        if (getVenomEmbedUrl(seasonPage, seasonId, 1) != null) return seasonPage
        return null
    }

    private suspend fun enrichSerialEpisodeWithVenom(
        episode: SerialEpisode,
        venomSourcePage: Element?,
        seasonId: Int,
        episodeId: Int,
        referer: String
    ): SerialEpisode {
        val venomEmbedUrl = venomSourcePage?.let { getVenomEmbedUrl(it, seasonId, episodeId) }
            ?: return episode
        val venomData = loadVenomCinemaUrlData(venomEmbedUrl, referer, seasonId, episodeId)
        val venomCinemaUrls = venomData.cinemaUrl?.urls.orEmpty()
        val venomDash = venomData.hdUrl?.urls.orEmpty().firstOrNull { it.isNotBlank() }
            ?: venomCinemaUrls.firstOrNull { it.contains(".mpd", ignoreCase = true) }
        val venomHls = venomCinemaUrls.firstOrNull { it.contains(".m3u8", ignoreCase = true) }
        Timber.d("Venom enrich: season=$seasonId episode=$episodeId embed=$venomEmbedUrl dash=${venomDash?.take(120)} hls=${venomHls?.take(120)}")
        return episode.copy(
            dash = venomDash ?: episode.dash,
            hls = venomHls ?: episode.hls
        )
    }

    private suspend fun getFullEpisodes(
        i: Int,
        link: String,
        location: String,
        resultSeasons: MutableList<SerialSeason>,
        progress: SerialProgressTracker,
    ) {
        val seasonId = i + 1
        val allEpisodes = mutableListOf<SerialEpisode>()
        val episodesLinks = getSeasonEpisodesLinks(link, location)
        val size2 = episodesLinks.size
        for ((index, episodeLink) in episodesLinks.withIndex()) {
            val iter = index + 1
            val stage = serialEpisodeStage(seasonId, progress.totalSeasons, iter, size2)
            progress.stage(stage)
            val episode = loadPage(episodeLink.link.getWithDomain(location))
            val serialEpisode = getEpisode(episode, location, index, seasonId)
            if (serialEpisode != null) {
                allEpisodes.add(serialEpisode)
            }
            progress.episodesAdded(1, stage)
        }
        resultSeasons.add(SerialSeason(seasonId, allEpisodes.sortedBy { it.episode.toInt() }))
    }

    private suspend fun getAbsentEpisodes(
        i: Int,
        resultSeasons: MutableList<SerialSeason>,
        link: String,
        location: String,
        progress: SerialProgressTracker,
    ) {
        val seasonId = i + 1
        val seasonIndex = resultSeasons.indexOfFirst { it.id == seasonId }
        val serialSeason = resultSeasons[seasonIndex]
        val episodesLinks = getSeasonEpisodesLinks(link, location)
        val linkList = episodesLinks.map { it.link }
        val episodes = serialSeason.episodes.toMutableList()
        val absentEpisodes = getAbsentEpisodesLinks(episodes, linkList)
        val size = episodes.size + absentEpisodes.size
        if (absentEpisodes.isNotEmpty()) {
            for ((episodeId, absentLink) in absentEpisodes) {
                val stage = serialEpisodeStage(seasonId, progress.totalSeasons, episodeId, size)
                progress.stage(stage)
                val episodeHtml = loadPage(absentLink.getWithDomain(location))
                val index = episodeId - 1
                val serialEpisode = getEpisode(episodeHtml, location, index, seasonId)
                if (serialEpisode != null) {
                    if (episodes.getOrNull(index) != null) {
                        episodes[index] = serialEpisode
                    } else {
                        episodes.add(serialEpisode)
                    }
                }
                progress.episodesAdded(1, stage)
            }
            serialSeason.episodes = episodes.sortedBy { it.episode.toInt() }
            resultSeasons[seasonIndex] = serialSeason
        }
    }

    private suspend fun getEpisode(
        episode: Document,
        location: String,
        index: Int,
        seasonId: Int? = null
    ): SerialEpisode? {
        val downloadLinks = getAllDownloadLinks(episode)
        return if (downloadLinks.isNotEmpty()) {
            val episodeUrl = downloadLinks.last().replace("^/".toRegex(), "")
            val link = getMp4Link(downloadLinks.lastOrNull()?.getWithDomain(location)).orEmpty()
            val img = getImg(episode, location)
            val episodeId = index + 1
            val resId = episodeUrl.substringAfterLast("/").toIntOrNull() ?: episodeId
            val serialEpisode = SerialEpisode(
                id = resId,
                episode = "$episodeId",
                title = getTitle(episode),
                dash = link,
                poster = img
            )
            if (seasonId == null) {
                serialEpisode
            } else {
                enrichSerialEpisodeWithVenom(
                    episode = serialEpisode,
                    venomSourcePage = episode,
                    seasonId = seasonId,
                    episodeId = episodeId,
                    referer = location
                )
            }
        } else {
            null
        }
    }

    private fun hasAllEpisodes(seasonList: List<SerialSeason>, episodes: Int): Boolean {
        val allLinks = seasonList.isNotEmpty() && seasonList.all { season ->
            season.episodes.isNotEmpty() && season.episodes.all { episode ->
                episode.dash.isNotBlank() || episode.hls.isNotBlank()
            }
        }
        var allEpisodes = 0
        for (season in seasonList) {
            var lastEpisode = 0 //season.episodes.size
            for (episode in season.episodes) {
                val episodeId = "(\\d+)-?(\\d+)?"
                val last = findByGroup(episode.episode, episodeId.toRegex(), 2)
                if (!last.isNullOrBlank() && last.isNumeric()) {
                    lastEpisode += last.toInt()
                } else {
                    lastEpisode++
                }
            }
            if (lastEpisode != 0) {
                allEpisodes += lastEpisode
            }
        }
        val notRepeated = getRepeatedSeasonCount(seasonList) == 0
        val abs = abs(allEpisodes - episodes)
        return notRepeated && episodes != 0 && allLinks && (abs <= 2 || allEpisodes > episodes)
    }

    private suspend fun getSeasonFromFirstEpisode(
        page: Document,
        location: String,
        seasonId: Int,
        progress: SerialProgressTracker,
    ): SerialSeason? {
        val links = getEpisodesLinks(page)
        val absentEpisodeLink = links.firstOrNull()
        if (!absentEpisodeLink.isNullOrBlank()) {
            val absentEpisodePage = loadPage(absentEpisodeLink.getWithDomain(location))
            val urls = getSeriyaUrlData(absentEpisodePage)
            if (urls.isNotEmpty()) {
                val data = getSeasonData(urls)
                val episodes = mutableListOf<SerialEpisode>()
                for ((index, urlData) in data.playlist.withIndex()) {
                    val episodeNumber = index + 1
                    val stage = serialEpisodeStage(
                        seasonId,
                        progress.totalSeasons,
                        episodeNumber,
                        data.playlist.size,
                    )
                    progress.stage(stage)
                    val serialEpisode = SerialEpisode(
                        id = (urlData.id?.toIntOrNull() ?: 0) + 1,
                        episode = "$episodeNumber",
                        title = urlData.title.orEmpty(),
                        hls = getUrlsFromFile(urlData.file.orEmpty(), "(.m3u8)").firstOrNull()
                            .orEmpty(),
                        mp4 = getUrlsFromFile(urlData.file.orEmpty(), "(.mp4)").firstOrNull()
                            .orEmpty()
                    )
                    episodes.add(
                        enrichSerialEpisodeWithVenom(
                            episode = serialEpisode,
                            venomSourcePage = absentEpisodePage,
                            seasonId = seasonId,
                            episodeId = episodeNumber,
                            referer = location
                        )
                    )
                    progress.episodesAdded(1, stage)
                }
                return SerialSeason(
                    id = seasonId,
                    episodes = episodes
                )
            }
        }
        return null
    }

    private suspend fun getSeasonData(urls: List<String>): AnwapSeasonPlaylist {
        val document = urls.firstOrNull()?.takeIf { it.endsWith(".txt") }?.let { loadPage(it) }
        val data = document?.select(Selectors.PAGE)?.text().orEmpty()
        return Json.decodeFromString(data)
    }

    private fun getAbsentEpisodesLinks(
        list: List<SerialEpisode>,
        links: List<String>
    ): Map<Int, String> {
        val needEpisodesIds = mutableListOf<Int>()
        val episodes = list.sortedBy { it.episode.toInt() }
        for (index in links.indices) {
            val id = index + 1
            val serialEpisode = episodes.find { it.episode.toInt() == id }
            if (serialEpisode == null) {
                needEpisodesIds.add(id)
            } else {
                if (serialEpisode.dash.isBlank() && serialEpisode.hls.isBlank()) {
                    needEpisodesIds.add(id)
                }
            }
        }
        val needEpisodes = mutableMapOf<Int, String>()
        for (needEpisode in needEpisodesIds) {
            needEpisodes[needEpisode] = links[needEpisode - 1]
        }
        return needEpisodes
    }


    private fun getAbsentSeasonsLinks(
        seasons: List<SerialSeason>,
        links: List<String>
    ): Map<Int, String> {
        val needSeasonsIds = mutableListOf<Int>()
        for (index in links.indices) {
            val id = index + 1
            val serialEpisode = seasons.find { it.id == id }
            if (serialEpisode == null) {
                needSeasonsIds.add(id)
            }
        }
        val needSeasons = mutableMapOf<Int, String>()
        for (needSeason in needSeasonsIds) {
            needSeasons[needSeason] = links[needSeason - 1]
        }
        return needSeasons
    }

    private suspend fun getSeasonEpisodesLinks(
        url: String,
        location: String
    ): List<EpisodeLink> {
        val urlSeason = url.getWithDomain(location)
        val basePage = loadPage(urlSeason)
        val pages = getPagesCount(basePage)
        val linkAll = mutableListOf<EpisodeLink>()
        if (pages == 1) {
            linkAll.addAll(episodeLinks(basePage))
        } else {
            for (i in 1..pages) {
                val page = loadPage("$urlSeason-$i")
                linkAll.addAll(episodeLinks(page))
            }
        }
        return linkAll
    }

    private fun getRepeatedSeasonCount(seasons: List<SerialSeason>) = seasons
        .groupingBy { it.id!! }
        .eachCount()
        .filter { it.value > 1 }
        .map { it.value }.sumOf { it - 1 }

    private fun episodeLinks(basePage: Document): List<EpisodeLink> {
        val episodesLinks = getEpisodesLinks(basePage)
        val episodesNames = getEpisodesNames(basePage)
        if (episodesLinks.size != episodesNames.size) {
            error("Ошибка в количестве ссылок и имен")
        }
        return episodesLinks.mapIndexed { index, link -> EpisodeLink(link, episodesNames[index]) }
    }

    override fun getDecodePlayerData(value: String): String {
        return value.cleanAnwapEncryptedData().getDecodedData()
    }
}
