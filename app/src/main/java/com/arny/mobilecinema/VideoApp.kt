package com.arny.mobilecinema

import android.app.Application
import com.arny.mobilecinema.data.repository.prefs.Prefs
import com.arny.mobilecinema.di.dataModule
import com.arny.mobilecinema.di.domainModule
import com.arny.mobilecinema.di.presentationModule
import com.arny.mobilecinema.presentation.services.CatalogSyncScheduler
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.logger.Level
import timber.log.Timber

class VideoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        
        startKoin {
            androidLogger(Level.ERROR)
            androidContext(this@VideoApp)
            modules(
                dataModule,
                domainModule,
                presentationModule
            )
        }

        val backgroundSync = CatalogSyncScheduler.isEnabled(GlobalContext.get().get<Prefs>())
        CatalogSyncScheduler.setEnabled(this, backgroundSync)
        
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

    }
}
