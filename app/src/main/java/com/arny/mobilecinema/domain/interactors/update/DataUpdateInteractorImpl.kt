package com.arny.mobilecinema.domain.interactors.update

import com.arny.mobilecinema.BuildConfig
import com.arny.mobilecinema.BuildConfig.DATA_0_LINK
import com.arny.mobilecinema.BuildConfig.UPDATE_LINK
import com.arny.mobilecinema.data.models.DataResult
import com.arny.mobilecinema.data.models.doAsync
import com.arny.mobilecinema.data.repository.AppConstants
import com.arny.mobilecinema.domain.models.DataUpdateResult
import com.arny.mobilecinema.domain.repository.UpdateRepository
import com.arny.mobilecinema.domain.models.PrefsConstants
import com.arny.mobilecinema.data.repository.prefs.Prefs
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class DataUpdateInteractorImpl constructor(
    private val repository: UpdateRepository
) : DataUpdateInteractor, KoinComponent {
    private val prefs by inject<Prefs>()
    private companion object {
        private val UPDATE_DATE_REGEX = Regex("""\d{4}\.\d{2}\.\d{2} \d{2}:\d{2}""")

        /** Автопроверка пропускается в течение часа после успешной проверки версии. */
        private const val CHECK_COOLDOWN_MILLIS = 60L * 60L * 1000L
    }

    private val checkMutex = Mutex()

    override suspend fun checkBaseUrl(): Flow<DataResult<Boolean>> = doAsync {
        repository.checkBaseUrl()
    }

    override suspend fun requestFile(force: Boolean, hasPartUpdate: Boolean) {
        val link = if (hasPartUpdate && !force) DATA_0_LINK else BuildConfig.DATA_LINK
        repository.downloadUpdates(link, force)
    }

    override fun updateAll() {
        repository.updateAll()
    }

    override fun cancelUpdate() {
        repository.cancelUpdate()
    }

    override fun resetUpdate() {
        repository.newUpdate = ""
        // Отмена обновления не должна закешировать проверку: следующий автозапуск повторяет её.
        repository.lastSuccessfulCheck = 0L
    }

    /**
     * Без настроенного baseUrl сайт недоступен: авто-обновление давало шумное
     * уведомление и тост «Обновление не завершено» при каждом запуске.
     */
    /**
     * Без настроенного baseUrl сайт недоступен: авто-обновление давало при запуске
     * уведомление «Загрузка базы фильмов…» и тост об ошибке.
     */
    override suspend fun isAutoUpdateAllowed(): Boolean =
        prefs.get<String>(PrefsConstants.BASE_URL).orEmpty().isNotBlank() &&
            repository.isAutoUpdateAllowed()

    override suspend fun setIntentUrl(url: String) {
        repository.onNewUrl(url)
    }

    override suspend fun intentUrl(): Flow<String> = repository.newUrlFlow

    override suspend fun getUpdateDate(force: Boolean): Flow<DataResult<DataUpdateResult>> =
        doAsync {
            checkMutex.withLock {
                val hasMovies = repository.hasMovies()
                if (!force && hasMovies && isCheckCooldownActive()) return@withLock DataUpdateResult("")
                if (!hasMovies) repository.lastUpdate = ""
                if (force || !hasMovies) resetUpdate()

                val file = repository.downloadFile(UPDATE_LINK, AppConstants.UPDATE_FILE)
                val marker = try {
                    file.readText().trim()
                } finally {
                    file.delete()
                }
                check(marker.matches(UPDATE_DATE_REGEX)) { "Неверный формат версии каталога" }
                SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.ROOT).apply {
                    isLenient = false
                    timeZone = TimeZone.getTimeZone("Europe/Moscow")
                }.parse(marker)

                val available = marker != repository.lastUpdate
                val partial = available && hasMovies && repository.hasLastUpdates() && repository.checkPath(DATA_0_LINK)
                if (available) repository.newUpdate = marker
                repository.lastSuccessfulCheck = System.currentTimeMillis()
                val archiveUrl = if (partial) DATA_0_LINK else BuildConfig.DATA_LINK
                val autoDownload = available && (
                    repository.isAutoUpdateAllowed() ||
                        CatalogDownloadBudget.allowsAutomaticDownload(
                            sizeBytes = repository.archiveSize(archiveUrl),
                            budgetBytes = repository.meteredBudgetBytes(),
                        )
                    )
                DataUpdateResult(if (available) marker else "", partial, autoDownload)
            }
        }

    /** True when the last successful version check is less than an hour old. */
    private fun isCheckCooldownActive(): Boolean {
        val lastCheck = repository.lastSuccessfulCheck
        return lastCheck > 0 && System.currentTimeMillis() - lastCheck in 0 until CHECK_COOLDOWN_MILLIS
    }
}
