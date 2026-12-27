package com.arny.mobilecinema.data.repository.update

import android.content.Context
import android.content.Intent
import com.arny.mobilecinema.BuildConfig
import com.arny.mobilecinema.data.api.ApiService
import com.arny.mobilecinema.data.db.daos.MovieDao
import com.arny.mobilecinema.data.db.models.IMovieUpdate
import com.arny.mobilecinema.data.db.models.MovieEntity
import com.arny.mobilecinema.data.db.models.MovieUpdate
import com.arny.mobilecinema.data.models.DataResultWithProgress
import com.arny.mobilecinema.data.models.DownloadFileResult
import com.arny.mobilecinema.data.models.setData
import com.arny.mobilecinema.data.network.jsoup.JsoupService
import com.arny.mobilecinema.data.repository.AppConstants
import com.arny.mobilecinema.data.repository.prefs.Prefs
import com.arny.mobilecinema.domain.interactors.update.CatalogDownloadBudget
import com.arny.mobilecinema.domain.models.PrefsConstants
import com.arny.mobilecinema.data.utils.create
import com.arny.mobilecinema.data.utils.allowsUnmeteredOperations
import com.arny.mobilecinema.data.utils.getConnectionType
import com.arny.mobilecinema.data.utils.getDomainName
import com.arny.mobilecinema.data.utils.saveFileToDownloadFolder
import com.arny.mobilecinema.domain.models.Movie
import com.arny.mobilecinema.domain.repository.UpdateRepository
import com.arny.mobilecinema.presentation.services.UpdateService
import com.arny.mobilecinema.presentation.utils.BufferedSharedFlow
import com.arny.mobilecinema.presentation.utils.getTime
import com.arny.mobilecinema.presentation.utils.sendServiceMessage
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import org.joda.time.DateTime
import org.joda.time.Duration
import timber.log.Timber
import java.io.IOException
import java.io.File

class UpdateRepositoryImpl constructor(
    private val apiService: ApiService,
    private val jsoup: JsoupService,
    private val prefs: Prefs,
    private val context: Context,
    private val moviesDao: MovieDao
) : UpdateRepository {
    private companion object {
        const val UPDATE_PERIOD = 182L
        const val BASE_URL_PAGE_TIMEOUT_MILLIS = 3000
        const val MIN_SAFE_FULL_UPDATE_MOVIES = 1000
    }

    private val _newUrlFlow = BufferedSharedFlow<String>()
    override val newUrlFlow = _newUrlFlow.asSharedFlow()

    override var lastSuccessfulCheck: Long
        get() = prefs.get<Long>(PrefsConstants.LAST_SUCCESSFUL_UPDATE_CHECK) ?: 0L
        set(value) {
            prefs.put(PrefsConstants.LAST_SUCCESSFUL_UPDATE_CHECK, value)
        }
    override var newUpdate: String = ""
    override var updateDownloadId: Long = -1L
    override var lastUpdate: String
        get() = prefs.get<String>(PrefsConstants.LAST_DATA_UPDATE).orEmpty()
        set(value) {
            prefs.put(PrefsConstants.LAST_DATA_UPDATE, value)
        }
    override var baseUrl: String
        get() = prefs.get<String>(PrefsConstants.BASE_URL).orEmpty()
        set(value) {
            prefs.put(PrefsConstants.BASE_URL, value)
        }

    override suspend fun onNewUrl(url: String) {
        _newUrlFlow.emit(url)
    }

    override fun hasMovies(): Boolean = moviesDao.getCount() != 0

    /** Разрешает фоновое обновление только в не тарифицируемых сетях. */
    override fun isAutoUpdateAllowed(): Boolean =
        getConnectionType(context).allowsUnmeteredOperations()


    override fun setLastUpdate() {
        lastUpdate = newUpdate
        newUpdate = ""
    }

    override suspend fun downloadFile(url: String, name: String): File {
        val file = File(context.filesDir, name)
        file.delete()
        file.create()
        apiService.downloadFile(file, url)
        return file
    }

    override suspend fun downloadFileWithProgress(
        url: String,
        fileName: String
    ): Flow<DataResultWithProgress<DownloadFileResult>> {
        val file = File(context.filesDir, fileName).apply { create() }
        return apiService.downloadFileWithProgress(file, url)
    }

    override suspend fun removeOldMP4Downloads(): Unit = withContext(Dispatchers.IO) {
        context.filesDir.listFiles()?.let {
            for (file in it) {
                if (file.path.endsWith("mp4")) {
                    file.delete()
                }
            }
        }
    }

    override suspend fun copyFileToDownloadFolder(file: File, fileName: String): Boolean =
        withContext(Dispatchers.IO) {
            context.saveFileToDownloadFolder(file, fileName)
        }

    override suspend fun checkPath(url: String): Boolean =
        archiveAvailability(apiService.checkPath(url))

    override fun meteredBudgetBytes(): Long =
        prefs.get<String>(PrefsConstants.CATALOG_METERED_LIMIT)?.toLongOrNull()
            ?: CatalogDownloadBudget.CHECK_ONLY

    override suspend fun archiveSize(url: String): Long? = try {
        apiService.contentLength(url)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // Размер не критичен для проверки версии: без него автозагрузка в тарифицируемой сети не начнётся.
        Timber.tag("CatalogBudget").w(error, "archive size is unavailable")
        null
    }

    override fun hasLastUpdates(): Boolean {
        return if (lastUpdate.isNotBlank()) {
            val time = lastUpdate.getTime("YYYY.MM.dd HH:mm", "Europe/Moscow")
            val yearBeforeTime = DateTime.now().minus(Duration.standardDays(UPDATE_PERIOD))
            time.millis >= yearBeforeTime.millis
        } else {
            false
        }
    }

    private fun diffByGroup(
        list1: List<IMovieUpdate>,
        list2: List<IMovieUpdate>
    ): List<IMovieUpdate> {
        return (list1 + list2).groupBy { it.pageUrl }.filter { it.value.size == 1 }
            .flatMap { it.value }
    }

    override fun downloadUpdates(url: String, forceUpdate: Boolean) {
        context.sendServiceMessage(
            Intent(context.applicationContext, UpdateService::class.java),
            AppConstants.ACTION_DOWNLOAD_DATABASE
        ) {
            putString(AppConstants.SERVICE_PARAM_URL, url)
            putBoolean(AppConstants.SERVICE_PARAM_FORCE_ALL, forceUpdate)
        }
    }

    override fun updateAll() {
        context.applicationContext.sendServiceMessage(
            Intent(context.applicationContext, UpdateService::class.java),
            AppConstants.ACTION_UPDATE_ALL
        )
    }

    override fun cancelUpdate() {
        context.applicationContext.sendServiceMessage(
            Intent(context.applicationContext, UpdateService::class.java),
            AppConstants.ACTION_UPDATE_ALL_CANCEL
        )
    }

    override suspend fun updateMovies(
        movies: List<Movie>,
        hasLastYearUpdate: Boolean,
        forceAll: Boolean,
        onUpdate: (ind: Int) -> Unit
    ) {
        moviesDao.updateCatalog {
            currentCoroutineContext().ensureActive()
            var entity = MovieEntity()
            val size = movies.size
            val currentDbCount = moviesDao.getCount()
            if (currentDbCount == 0) {
                validateFullUpdatePayloadSize(size, currentDbCount, forceAll)
                for ((ind, movie) in movies.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    entity = entity.setData(movie)
                    moviesDao.insert(entity)
                    if (ind % 1000 == 0) {
                        onUpdate(getPercent(ind, size))
                    }
                }
            } else {
                // remove movies each not in updates
                if (!hasLastYearUpdate && forceAll) {
                    validateFullUpdatePayloadSize(size, currentDbCount, forceAll)
                    removeNotInUpdates(movies)
                }
                val dbList = moviesDao.getUpdateMovies()
                val dbMoviesByPageUrl = dbList.groupBy { it.pageUrl }
                val moviesByTitle = movies.associateBy { it.title.lowercase() }
                var lastId = moviesDao.getLastId()

                movies.forEachIndexed { index, movie ->
                    currentCoroutineContext().ensureActive()
                    val dbMovies = dbMoviesByPageUrl[movie.pageUrl].orEmpty()
                    val notCorrectDbMovies = dbMovies.filter { isEqualsUrlAndNotTitle(it, movie) }
                    for (ncm in notCorrectDbMovies) {
                        entity.clear()
                        // Ищем в серверных данных фильм с тем же названием
                        val correctMovie = moviesByTitle[ncm.title.lowercase()] ?: continue

                        // Создаём новую сущность из серверного DTO и сохраняем старый dbId
                        entity = entity.setData(correctMovie).copy(
                            dbId = ncm.dbId,
                            detailsFetchedAt = ncm.detailsFetchedAt
                        )

                        // Проверяем, не существует ли уже строка с таким title+pageUrl
                        val conflict = moviesDao.findByTitleAndPageUrl(entity.title, entity.pageUrl)

                        if (conflict != null && conflict.dbId != entity.dbId) {
                            moviesDao.safeUpsert(entity)
                        } else {
                            moviesDao.insert(entity)
                        }
                    }
                    val dbMovie = dbMovies.find { isEqualsUrlAndTitle(it, movie) }
                    entity.clear()
                    try {
                        val dbId = dbMovie?.dbId
                        if (dbId != null) {
                            entity = entity.setData(movie).copy(
                                dbId = dbId,
                                detailsFetchedAt = dbMovie.detailsFetchedAt
                            )
                            moviesDao.update(entity)
                        } else {
                            lastId += 1
                            entity = entity.setData(movie).copy(dbId = lastId)
                            moviesDao.insert(entity)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error("Update error for $entity has error:${e.stackTraceToString()}")
                    }
                    if (index % 1000 == 0) {
                        onUpdate(getPercent(index, size))
                    }
                }
            }
            onUpdate(100)
            currentCoroutineContext().ensureActive()
        }
    }

    private fun validateFullUpdatePayloadSize(
        updateSize: Int,
        currentDbCount: Int,
        forceAll: Boolean
    ) {
        if (!forceAll) return

        val minExpectedSize = maxOf(MIN_SAFE_FULL_UPDATE_MOVIES, currentDbCount / 2)
        if (updateSize < minExpectedSize) {
            error(
                "Refusing unsafe full update: update payload has $updateSize movies, " +
                        "current database has $currentDbCount movies, minimum expected is $minExpectedSize"
            )
        }
    }

    private fun removeNotInUpdates(
        moviesUpdates: List<Movie>
    ) {
        val moviesDiff = diffByGroup(moviesUpdates, moviesDao.getUpdateMovies())
        val dbMoviesNotInUpdates = moviesDiff.filterIsInstance<MovieUpdate>()
        moviesDao.deleteUnreferenced(dbMoviesNotInUpdates.map { it.dbId })
    }

    private fun isEqualsUrlAndTitle(
        it: MovieUpdate,
        movie: Movie
    ) = it.pageUrl == movie.pageUrl && it.title.equals(movie.title, true)

    private fun isEqualsUrlAndNotTitle(
        it: MovieUpdate,
        movie: Movie
    ) = it.pageUrl == movie.pageUrl && !it.title.equals(movie.title, true)

    /**
     * Резолв текущего зеркала сайта.
     *
     * Домены сайта меняются, поэтому кандидаты перебираются по цепочке и каждый проверяется
     * живым запросом: если все недоступны, сохранённый адрес не подменяется мёртвым, а вызывающая
     * сторона получает false — экран покажет честную ошибку «сайт недоступен» вместо пустых постеров.
     */
    override suspend fun checkBaseUrl(): Boolean = withContext(Dispatchers.IO) {
        val candidates = baseUrlCandidates()
        for (candidate in candidates) {
            try {
                val resolved = tryParseFromPage(candidate)
                if (!isMirrorAlive(resolved)) {
                    Timber.tag("BaseUrlChecker").w(
                        "Candidate %s resolved to %s, but mirror is not alive",
                        candidate, resolved
                    )
                    continue
                }
                baseUrl = resolved
                Timber.tag("BaseUrlChecker").i("Success: mirror resolved from %s -> %s", candidate, resolved)
                return@withContext true
            } catch (e: Exception) {
                Timber.tag("BaseUrlChecker").w(e, "Candidate failed: %s", candidate)
            }
        }

        // Последний шанс — уже сохранённый адрес: мог быть резолвнут ранее и ещё жив.
        val saved = baseUrl.trim().trimEnd('/')
        if (saved.startsWith("http", ignoreCase = true) && isMirrorAlive(saved)) {
            Timber.tag("BaseUrlChecker").i("Using saved base URL: %s", saved)
            return@withContext true
        }

        Timber.tag("BaseUrlChecker").e("All mirrors are unavailable. Keeping saved: %s", baseUrl)
        return@withContext false
    }

    /** Resolve the remote fallback file only if the preceding entry points failed. */
    private fun baseUrlCandidates(): Sequence<String> = sequence {
        yield(AppConstants.ENTRY_POINT_URL.trim().trimEnd('/'))
        yield(BuildConfig.BASE_LINK.trim().trimEnd('/'))
        tryBaseUrlFromFile()?.let { yield(it) }
        baseUrl.trim().trimEnd('/').takeIf { it.startsWith("http", ignoreCase = true) }?.let { yield(it) }
    }.filter { it.isNotBlank() }.distinct()

    /** Ссылка из data-файла: обновляется без релиза приложения. */
    private fun tryBaseUrlFromFile(): String? = runCatching {
        val fileUrl = BuildConfig.BASE_LINK_FILE.trim()
        if (fileUrl.isBlank()) return null
        val doc = jsoup.loadPage(url = fileUrl, timeout = BASE_URL_PAGE_TIMEOUT_MILLIS)
        val text = doc.wholeText().ifBlank { doc.text() }
        Regex("""https?://[^\s"'<>]+""").find(text)?.value?.trimEnd('/')
    }.onFailure {
        Timber.tag("BaseUrlChecker").w(it, "Base URL file is unavailable")
    }.getOrNull()

    /**
     * Живость зеркала: корневая страница каталога отвечает 2xx и содержит карточки.
     *
     * Сайт убрал `/films/`: этот путь теперь редиректит на `anwap.video/film/` и дальше
     * на `tv.anwap.media`, который недоступен в РФ. Рабочее зеркало `mm.anwap.media`
     * отдаёт каталог фильмов прямо с `/`, поэтому проверять нужно корень.
     */
    private fun isMirrorAlive(mirror: String): Boolean = runCatching {
        val doc = jsoup.loadPage(
            url = mirrorCatalogUrl(mirror),
            timeout = BASE_URL_PAGE_TIMEOUT_MILLIS
        )
        val status = doc.connection().response().statusCode()
        isMirrorCatalogResponse(
            status = status,
            hasCatalogCards = doc.select("div.my_razdel.film, .film > a").isNotEmpty()
        )
    }.getOrDefault(false)

    private fun tryParseFromPage(url: String): String {
        val doc = jsoup.loadPage(url = url, timeout = BASE_URL_PAGE_TIMEOUT_MILLIS)
        val href = doc.select("ul.tl li a:contains(Фильмы)")
            .firstOrNull()
            ?.let { element -> element.absUrl("href").ifBlank { element.attr("href") } }
            ?.trimEnd('/')
            ?: throw IllegalStateException("Anchor with text 'Фильмы' not found on $url")

        val absoluteHref = when {
            href.startsWith("//") -> "https:$href"
            href.startsWith("http://", ignoreCase = true) ||
                    href.startsWith("https://", ignoreCase = true) -> href
            href.startsWith("/") -> url.trimEnd('/') + href
            else -> url.trimEnd('/') + "/" + href
        }
        return getDomainName(absoluteHref).trimEnd('/').ifBlank { url.trimEnd('/') }
    }

    private fun getPercent(ind: Int, size: Int) =
        ((ind.toDouble() / size.toDouble()) * 100).toInt()
}

/**
 * Результат проверки частичного архива: наличие подтверждает только успешный статус,
 * отсутствие — только 404. Любой другой статус (5xx и т.п.) — ошибка: отображение его
 * в «отсутствует» тихо переводило бы обновление на загрузку полного архива.
 */
internal fun archiveAvailability(status: HttpStatusCode): Boolean = when {
    status.isSuccess() -> true
    status == HttpStatusCode.NotFound -> false
    else -> throw IOException("Ошибка проверки частичного архива: HTTP ${status.value}")
}

/** Каталог фильмов отдаётся с корня зеркала; `/films/` — удалённый legacy-путь. */
internal fun mirrorCatalogUrl(baseUrl: String): String =
    baseUrl.trim().trimEnd('/') + "/"

/** 2xx без карточек — заглушка/антибот/портал, а не живое зеркало каталога. */
internal fun isMirrorCatalogResponse(status: Int, hasCatalogCards: Boolean): Boolean =
    status in 200..299 && hasCatalogCards
