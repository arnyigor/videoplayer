package com.arny.mobilecinema.domain.interactors.update

import com.arny.mobilecinema.data.models.DataResult
import com.arny.mobilecinema.data.models.DataResultWithProgress
import com.arny.mobilecinema.data.models.DownloadFileResult
import com.arny.mobilecinema.domain.models.DataUpdateResult
import com.arny.mobilecinema.domain.models.Movie
import com.arny.mobilecinema.domain.repository.UpdateRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val MARKER = "2026.12.12 10:00"

/**
 * Регрессии кулдауна автопроверки версии (§3.1): вместо бессрочного флага checkUpdate —
 * час после успешной проверки; ошибка, отмена и повторная проверка остаются возможными;
 * параллельные вызовы не дублируют сетевой запрос.
 */
class DataUpdateInteractorImplTest {

    @Test fun `automatic check hits the network once per cooldown hour`() = runBlocking {
        val repo = FakeRepository()
        val interactor = DataUpdateInteractorImpl(repo)

        val first = interactor.getUpdateDate(force = false).toList().single()
        assertEquals(DataResult.Success(DataUpdateResult(MARKER, hasPartUpdate = true)), first)
        assertEquals(1, repo.downloadedUrls.size)
        assertTrue(repo.lastSuccessfulCheck > 0)

        // Внутри часа кулдауна повторного сетевого запроса нет.
        val second = interactor.getUpdateDate(force = false).toList().single()
        assertEquals(1, repo.downloadedUrls.size)
        assertEquals(DataResult.Success(DataUpdateResult("")), second)

        // Ручная проверка всегда обходит кулдаун.
        val third = interactor.getUpdateDate(force = true).toList().single()
        assertEquals(2, repo.downloadedUrls.size)
        assertEquals(DataResult.Success(DataUpdateResult(MARKER, hasPartUpdate = true)), third)
    }

    @Test fun `failed check is not cached and the next automatic check retries`() = runBlocking {
        val repo = FakeRepository().apply { downloadError = IOException("network down") }
        val interactor = DataUpdateInteractorImpl(repo)

        val first = interactor.getUpdateDate(force = false).toList().single()
        assertTrue(first is DataResult.Error)
        assertEquals(0L, repo.lastSuccessfulCheck)

        repo.downloadError = null
        val second = interactor.getUpdateDate(force = false).toList().single()
        assertEquals(2, repo.downloadedUrls.size)
        assertTrue(second is DataResult.Success)
        assertTrue(repo.lastSuccessfulCheck > 0)
    }

    @Test fun `expired cooldown allows a new automatic check`() = runBlocking {
        val repo = FakeRepository()
        val interactor = DataUpdateInteractorImpl(repo)
        interactor.getUpdateDate(force = false).toList()
        assertEquals(1, repo.downloadedUrls.size)

        repo.lastSuccessfulCheck = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(2)
        interactor.getUpdateDate(force = false).toList()
        assertEquals(2, repo.downloadedUrls.size)
    }

    @Test fun `invalid marker does not start the cooldown`() = runBlocking {
        val repo = FakeRepository().apply { marker = "обновление скоро" }
        val interactor = DataUpdateInteractorImpl(repo)

        val first = interactor.getUpdateDate(force = false).toList().single()
        assertTrue(first is DataResult.Error)
        assertEquals(0L, repo.lastSuccessfulCheck)
        assertTrue(repo.probeCalls.isEmpty())

        // Неудачная проверка не кешируется: следующий автозапуск повторяет её.
        repo.marker = "2026.02.30 12:00"
        assertTrue(interactor.getUpdateDate(force = false).toList().single() is DataResult.Error)
        assertEquals(0L, repo.lastSuccessfulCheck)
        assertEquals(2, repo.downloadedUrls.size)
    }

    @Test fun `same version after clock rollback requires no archive probe`() = runBlocking {
        val repo = FakeRepository().apply {
            lastSuccessfulCheck = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1)
            lastUpdate = MARKER
        }
        val result = DataUpdateInteractorImpl(repo).getUpdateDate(false).toList().single()
        assertEquals(DataResult.Success(DataUpdateResult("")), result)
        assertEquals(1, repo.downloadedUrls.size)
        assertTrue(repo.probeCalls.isEmpty())
    }

    @Test fun `cancelled update state does not cache the check`() = runBlocking {
        val repo = FakeRepository()
        val interactor = DataUpdateInteractorImpl(repo)
        interactor.getUpdateDate(force = false).toList()
        assertEquals(1, repo.downloadedUrls.size)

        // Пользователь отменил предложение обновления: повтор не должен блокироваться кулдауном.
        interactor.resetUpdate()
        interactor.getUpdateDate(force = false).toList()
        assertEquals(2, repo.downloadedUrls.size)
    }

    @Test fun `empty catalog checks the version even inside the cooldown`() = runBlocking {
        val repo = FakeRepository(moviesExist = false)
        val interactor = DataUpdateInteractorImpl(repo)

        interactor.getUpdateDate(force = false).toList()
        assertEquals(1, repo.downloadedUrls.size)
        assertTrue(repo.lastSuccessfulCheck > 0)

        // Пустая база обязана проверяться при каждом запуске.
        interactor.getUpdateDate(force = false).toList()
        assertEquals(2, repo.downloadedUrls.size)
    }

    @Test fun `concurrent automatic checks perform a single network request`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val repo = FakeRepository().apply { downloadGate = release }
        val interactor = DataUpdateInteractorImpl(repo)
        val results = mutableListOf<DataResult<DataUpdateResult>>()

        val first = launch { results += interactor.getUpdateDate(force = false).toList() }
        repo.downloadStarted.await()
        val second = launch { results += interactor.getUpdateDate(force = false).toList() }
        release.complete(Unit)
        first.join()
        second.join()

        assertEquals(1, repo.downloadedUrls.size)
        assertEquals(2, results.size)
    }

    @Test fun `partial archive probe failure fails the check instead of choosing a download route`() = runBlocking {
        val repo = FakeRepository().apply { probeError = IOException("HTTP 503") }
        val interactor = DataUpdateInteractorImpl(repo)

        val result = interactor.getUpdateDate(force = false).toList().single()
        assertTrue(result is DataResult.Error)
        // Ошибка не кешируется и не превращается в тихий переход на полный архив.
        assertEquals(0L, repo.lastSuccessfulCheck)
        assertEquals("", repo.newUpdate)

        repo.probeError = null
        val retry = interactor.getUpdateDate(force = false).toList().single()
        assertEquals(DataResult.Success(DataUpdateResult(MARKER, hasPartUpdate = true)), retry)
        assertEquals(2, repo.downloadedUrls.size)
    }

    @Test fun `unmetered network allows automatic download regardless of budget`() = runBlocking {
        val repo = FakeRepository().apply { autoAllowed = true; budgetBytes = 0L }
        val result = DataUpdateInteractorImpl(repo).getUpdateDate(force = false).toList().single()
        assertTrue((result as DataResult.Success).result.canAutoDownload)
        assertTrue(repo.sizeRequests.isEmpty(), "No HEAD request is needed on an unmetered network")
    }

    @Test fun `metered network downloads only when the package fits the limit`() = runBlocking {
        val repo = FakeRepository().apply { budgetBytes = 1_048_576L }
        val interactor = DataUpdateInteractorImpl(repo)
        assertTrue((interactor.getUpdateDate(force = false).toList().single() as DataResult.Success).result.canAutoDownload)

        repo.sizeBytes = 2_000_000L
        repo.lastUpdate = ""
        assertFalse((interactor.getUpdateDate(force = true).toList().single() as DataResult.Success).result.canAutoDownload)
    }

    @Test fun `unlimited budget allows download without a known size`() = runBlocking {
        val repo = FakeRepository().apply { budgetBytes = -1L; sizeBytes = null }
        val result = DataUpdateInteractorImpl(repo).getUpdateDate(force = false).toList().single()
        assertTrue((result as DataResult.Success).result.canAutoDownload)
    }

    @Test fun `metered check only limit never downloads even an unknown size`() = runBlocking {
        val repo = FakeRepository().apply { budgetBytes = 0L; sizeBytes = null }
        val result = DataUpdateInteractorImpl(repo).getUpdateDate(force = false).toList().single()
        assertFalse((result as DataResult.Success).result.canAutoDownload)
    }

    private class FakeRepository(
        private val moviesExist: Boolean = true,
    ) : UpdateRepository {
        override var lastSuccessfulCheck: Long = 0L
        override var newUpdate: String = ""
        override var updateDownloadId: Long = -1L
        override var lastUpdate: String = ""
        override var baseUrl: String = ""
        override val newUrlFlow: Flow<String> = emptyFlow()

        var marker: String = MARKER
        var downloadError: IOException? = null
        var probeError: IOException? = null
        var probeAvailable: Boolean = true
        val downloadStarted = CompletableDeferred<Unit>()
        var downloadGate: CompletableDeferred<Unit>? = null
        val downloadedUrls = mutableListOf<String>()
        val probeCalls = mutableListOf<String>()

        override suspend fun onNewUrl(url: String) = Unit
        override suspend fun downloadFile(url: String, name: String): File {
            downloadedUrls += url
            downloadError?.let { throw it }
            downloadStarted.complete(Unit)
            downloadGate?.await()
            return File.createTempFile(name, ".tmp").apply { writeText(marker) }
        }
        override fun setLastUpdate() = Unit
        override suspend fun updateMovies(
            movies: List<Movie>,
            hasLastYearUpdate: Boolean,
            forceAll: Boolean,
            onUpdate: (ind: Int) -> Unit
        ) = Unit
        override suspend fun checkBaseUrl(): Boolean = true
        override suspend fun checkPath(url: String): Boolean {
            probeCalls += url
            probeError?.let { throw it }
            return probeAvailable
        }
        var budgetBytes: Long = 0L
        var sizeBytes: Long? = 512_000L
        val sizeRequests = mutableListOf<String>()
        override fun meteredBudgetBytes(): Long = budgetBytes
        override suspend fun archiveSize(url: String): Long? {
            sizeRequests += url
            return sizeBytes
        }
        override fun hasLastUpdates(): Boolean = true
        override fun hasMovies(): Boolean = moviesExist
        var autoAllowed: Boolean = false
        override fun isAutoUpdateAllowed(): Boolean = autoAllowed
        override fun downloadUpdates(url: String, forceUpdate: Boolean) = Unit
        override suspend fun copyFileToDownloadFolder(file: File, fileName: String): Boolean = false
        override suspend fun downloadFileWithProgress(
            url: String,
            fileName: String
        ): Flow<DataResultWithProgress<DownloadFileResult>> = emptyFlow()
        override suspend fun removeOldMP4Downloads() = Unit
        override fun updateAll() = Unit
        override fun cancelUpdate() = Unit
    }
}
