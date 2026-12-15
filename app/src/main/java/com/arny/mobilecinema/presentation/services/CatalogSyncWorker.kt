package com.arny.mobilecinema.presentation.services

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.arny.mobilecinema.BuildConfig
import com.arny.mobilecinema.data.models.DataResult
import com.arny.mobilecinema.data.models.DataResultWithProgress
import com.arny.mobilecinema.data.repository.prefs.Prefs
import com.arny.mobilecinema.data.utils.readCatalogFiles
import com.arny.mobilecinema.data.utils.unzipData
import com.arny.mobilecinema.domain.interactors.update.CatalogUpdatePhase
import com.arny.mobilecinema.domain.interactors.update.CatalogUpdateTracker
import com.arny.mobilecinema.domain.interactors.update.DataUpdateInteractor
import com.arny.mobilecinema.domain.models.PrefsConstants
import com.arny.mobilecinema.domain.repository.UpdateRepository
import com.arny.mobilecinema.presentation.utils.DeviceUtils
import com.arny.mobilecinema.presentation.utils.getAvailableMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Периодическая фоновая проверка свежести каталога.
 *
 * Скачивание и импорт выполняются прямо в Worker, без запуска UpdateService:
 * на Android 12+ фоновый процесс не имеет права поднимать foreground-service
 * (ForegroundServiceStartNotAllowedException), поэтому прежний запуск сервиса из
 * WorkManager в фоне падал и уходил в бесконечный retry. Для ежедневного частичного
 * архива (data_0.zip, обычно < 1 МБ) времени обычного JobScheduler-воркера хватает;
 * полный архив — редкий случай (пустая/устаревшая база) и тоже укладывается в лимит.
 */
class CatalogSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params), KoinComponent {
    private val catalogUpdates: CatalogUpdateTracker by inject()
    private val dataUpdateInteractor: DataUpdateInteractor by inject()
    private val repository: UpdateRepository by inject()
    private val prefs: Prefs by inject()

    override suspend fun doWork(): Result {
        if (catalogUpdates.status.value.isRunning) return Result.success()
        // Источник каталога не настроен — фоновая проверка бессмысленна и шумела бы ретраями.
        if (prefs.get<String>(PrefsConstants.BASE_URL).isNullOrBlank()) return Result.success()
        return try {
            var outcome = Result.success()
            var archive: PendingArchive? = null
            dataUpdateInteractor.getUpdateDate(force = false).collect { result ->
                when (result) {
                    is DataResult.Error -> {
                        Timber.tag(TAG).w(result.throwable, "catalog freshness check failed")
                        outcome = Result.retry()
                    }

                    is DataResult.Success -> {
                        val update = result.result
                        if (update.updateDateTime.isNotBlank() && update.canAutoDownload) {
                            archive = PendingArchive(
                                url = if (update.hasPartUpdate) {
                                    BuildConfig.DATA_0_LINK
                                } else {
                                    BuildConfig.DATA_LINK
                                },
                            )
                        }
                        outcome = Result.success()
                    }
                }
            }
            val pending = archive
            if (pending != null) {
                val imported = downloadAndImport(pending)
                if (!imported) outcome = Result.retry()
            }
            outcome
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            Timber.tag(TAG).w(error, "catalog freshness check failed")
            Result.retry()
        }
    }

    private suspend fun downloadAndImport(pending: PendingArchive): Boolean {
        val fileName = "sync_${System.currentTimeMillis()}.zip"
        val archiveFile = File(applicationContext.filesDir, fileName)
        return try {
            catalogUpdates.update(CatalogUpdatePhase.DOWNLOADING, 0)
            var downloaded: File? = null
            repository.downloadFileWithProgress(pending.url, fileName).collect { result ->
                when (result) {
                    is DataResultWithProgress.Progress -> {
                        catalogUpdates.update(
                            CatalogUpdatePhase.DOWNLOADING,
                            result.result.progress,
                        )
                    }

                    is DataResultWithProgress.Success -> downloaded = result.result.file
                    is DataResultWithProgress.Error -> throw IOException(
                        "Archive download failed",
                        result.throwable,
                    )
                }
            }
            val file = downloaded ?: throw IOException("Download finished without a file")
            try {
                importArchive(file)
            } finally {
                file.delete()
            }
        } catch (cancellation: CancellationException) {
            catalogUpdates.update(CatalogUpdatePhase.CANCELLED)
            throw cancellation
        } catch (error: Exception) {
            Timber.tag(TAG).e(error, "background catalog update failed")
            catalogUpdates.update(CatalogUpdatePhase.FAILED)
            archiveFile.delete()
            false
        }
    }

    private suspend fun importArchive(file: File): Boolean {
        if (applicationContext.getAvailableMemory().lowMemory) {
            throw IOException("Not enough memory to import the catalog")
        }
        catalogUpdates.update(CatalogUpdatePhase.UNPACKING)
        val dataFiles = withContext(Dispatchers.IO) {
            applicationContext.unzipData(file, extension = ".json")
        }
        try {
            if (dataFiles.isEmpty()) throw IOException("Catalog archive contains no JSON files")
            val hasUpdate = repository.hasLastUpdates()
            val movies = withContext(Dispatchers.IO) {
                readCatalogFiles(dataFiles, hasUpdate)
            }
            catalogUpdates.update(CatalogUpdatePhase.IMPORTING, 0)
            repository.updateMovies(movies, hasUpdate, forceAll = false) { percent ->
                catalogUpdates.update(CatalogUpdatePhase.IMPORTING, percent)
            }
            repository.setLastUpdate()
            catalogUpdates.update(
                CatalogUpdatePhase.SUCCEEDED,
                processedMovies = movies.size,
            )
            return true
        } catch (cancellation: CancellationException) {
            catalogUpdates.update(CatalogUpdatePhase.CANCELLED)
            throw cancellation
        } catch (error: Exception) {
            Timber.tag(TAG).e(error, "background catalog import failed")
            catalogUpdates.update(CatalogUpdatePhase.FAILED)
            return false
        } finally {
            dataFiles.firstOrNull()?.parentFile?.deleteRecursively()
        }
    }

    private data class PendingArchive(val url: String)

    private companion object {
        const val TAG = "CatalogSync"
    }
}

/**
 * Ежедневная проверка свежести каталога.
 *
 * Период - сутки: новая база публикуется раз в сутки, поэтому проверять чаще смысла нет.
 * Свежую версию забирает либо эта проверка, либо проверка при открытии приложения
 * (её частота ограничена паузой в один час).
 *
 * UPDATE, а не KEEP: параметры менялись, старое расписание нужно заменить.
 */
object CatalogSyncScheduler {
    private const val WORK_NAME = "catalog_sync_periodic"
    private const val PERIOD_HOURS = 24L
    private const val FLEX_HOURS = 6L

    /** Настройка хранится в общих prefs; по умолчанию фоновая проверка включена. */
    fun isEnabled(prefs: Prefs): Boolean =
        prefs.get<Boolean>(PrefsConstants.PREF_KEY_BACKGROUND_SYNC) ?: true

    /** Включает или выключает суточную проверку; выключение снимает задачу с планировщика. */
    fun setEnabled(context: Context, enabled: Boolean) {
        if (!enabled) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            return
        }
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<CatalogSyncWorker>(
                PERIOD_HOURS,
                TimeUnit.HOURS,
                FLEX_HOURS,
                TimeUnit.HOURS,
            )
                .setConstraints(buildSyncConstraints(DeviceUtils.isTV(context)))
                .build(),
        )
    }
}

/**
 * Каталог грузится по Wi-Fi: в тарифицируемой сети автоматическая загрузка уже
 * ограничена пользовательским лимитом, лишний фоновый трафик там не нужен.
 *
 * Телефон ждёт зарядки - обновление приходит ночью. На Android TV батареи нет,
 * датчик заряда может отсутствовать, поэтому там ограничиваемся только сетью.
 */
internal fun buildSyncConstraints(isTv: Boolean): Constraints = Constraints.Builder()
    .setRequiredNetworkType(NetworkType.UNMETERED)
    .apply {
        if (!isTv) {
            setRequiresCharging(true)
            setRequiresBatteryNotLow(true)
        }
    }
    .build()
