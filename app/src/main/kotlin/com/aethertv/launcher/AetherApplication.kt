package com.aethertv.launcher

import android.app.Application
import com.aethertv.core.apps.AppRepository
import com.aethertv.core.perf.PerfMonitor
import com.aethertv.core.prefs.ConfigRepository
import com.aethertv.core.tvinput.TvInputRepository
import com.aethertv.core.weather.WeatherRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Application container holding lightweight singletons and memory-trim hooks. */
class AetherApplication : Application() {

    lateinit var configRepo: ConfigRepository
        private set
    lateinit var tvInputRepo: TvInputRepository
        private set
    lateinit var appRepo: AppRepository
        private set
    lateinit var weatherRepo: WeatherRepository
        private set
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        PerfMonitor.pid()
        configRepo = ConfigRepository.shared(this)
        tvInputRepo = TvInputRepository(this, configRepo)
        appRepo = AppRepository(this, configRepo)
        weatherRepo = WeatherRepository(this)
        appScope.launch { appRepo.getInstalledApps() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::appRepo.isInitialized) {
            appRepo.trimMemory(level)
        }
    }
}
