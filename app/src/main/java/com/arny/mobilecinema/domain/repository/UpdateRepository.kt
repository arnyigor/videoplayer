package com.arny.mobilecinema.domain.repository

import com.arny.mobilecinema.data.models.DataResultWithProgress
import com.arny.mobilecinema.data.models.DownloadFileResult
import com.arny.mobilecinema.domain.models.Movie
import kotlinx.coroutines.flow.Flow
import java.io.File

interface UpdateRepository {
    /** Эпоха-миллис последней успешной проверки удалённой версии; 0 — ещё не проверяли. */
    var lastSuccessfulCheck: Long
    var newUpdate: String
    var updateDownloadId: Long
    var lastUpdate: String
    var baseUrl: String
    val newUrlFlow: Flow<String>
    suspend fun onNewUrl(url: String )
    suspend fun downloadFile(url: String, name: String): File
    fun setLastUpdate()
    suspend fun updateMovies(
        movies: List<Movie>,
        hasLastYearUpdate: Boolean,
        forceAll: Boolean,
        onUpdate: (ind: Int) -> Unit
    )

    suspend fun checkBaseUrl(): Boolean
    /**
     * Проверка наличия частичного архива: true только при успешном HTTP-статусе,
     * false только при 404. Любой другой статус (например 5xx) выбрасывает исключение,
     * чтобы вызывающая сторона показала ошибку, а не тихо не перешла на полный архив.
     */
    suspend fun checkPath(url: String): Boolean
    fun hasLastUpdates(): Boolean
    fun hasMovies(): Boolean
    fun isAutoUpdateAllowed(): Boolean

    /** Лимит автоматической загрузки в тарифицируемой сети: 0 — только проверка, -1 — без ограничений. */
    fun meteredBudgetBytes(): Long

    /** Размер архива по HTTP-заголовкам; null — сервер его не сообщил. */
    suspend fun archiveSize(url: String): Long?
    fun downloadUpdates(url: String, forceUpdate: Boolean)
    suspend fun copyFileToDownloadFolder(file: File, fileName: String): Boolean
    suspend fun downloadFileWithProgress(
        url: String,
        fileName: String
    ): Flow<DataResultWithProgress<DownloadFileResult>>

    suspend fun removeOldMP4Downloads()

    fun updateAll()
    fun cancelUpdate()
}
