package com.arny.mobilecinema.presentation.services

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.arny.mobilecinema.data.models.DataResult
import com.arny.mobilecinema.domain.interactors.update.CatalogUpdateTracker
import com.arny.mobilecinema.domain.interactors.update.DataUpdateInteractor
import kotlinx.coroutines.CancellationException
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Периодическая фоновая проверка свежести каталога: при найденном обновлении
 * и разрешённой автозагрузке тихо запускает скачивание через UpdateService.
 */
class CatalogSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params), KoinComponent {
    private val catalogUpdates: CatalogUpdateTracker by inject()
    private val dataUpdateInteractor: DataUpdateInteractor by inject()

    override suspend fun doWork(): Result {
        if (catalogUpdates.status.value.isRunning) return Result.success()
        return try {
            var outcome = Result.success()
            dataUpdateInteractor.getUpdateDate(force = false).collect { result ->
                when (result) {
                    is DataResult.Error -> {
                        Timber.tag(TAG).w(result.throwable, "catalog freshness check failed")
                        outcome = Result.retry()
                    }

                    is DataResult.Success -> {
                        val update = result.result
                        if (update.updateDateTime.isNotBlank() && update.canAutoDownload) {
                            dataUpdateInteractor.requestFile(force = false, hasPartUpdate = update.hasPartUpdate)
                        }
                        outcome = Result.success()
                    }
                }
            }
            outcome
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            Timber.tag(TAG).w(error, "catalog freshness check failed")
            Result.retry()
        }
    }

    private companion object {
        const val TAG = "CatalogSync"
    }
}

/** Регистрирует уникальную периодическую проверку каталога; повторные вызовы безопасны. */
object CatalogSyncScheduler {
    private const val WORK_NAME = "catalog_sync_periodic"
    private const val PERIOD_HOURS = 6L

    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CatalogSyncWorker>(PERIOD_HOURS, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build(),
        )
    }
}
