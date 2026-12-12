package com.arny.mobilecinema.presentation.tv.settings

import androidx.lifecycle.ViewModel
import com.arny.mobilecinema.data.repository.prefs.Prefs
import com.arny.mobilecinema.domain.models.PrefsConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class TvSettingsViewModel(private val prefs: Prefs) : ViewModel() {
    private val _autoplay = MutableStateFlow(prefs.get<Boolean>(PrefsConstants.PREF_KEY_AUTOPLAY_NEXT) ?: true)
    val autoplay = _autoplay.asStateFlow()
    fun toggleAutoplay() {
        val enabled = !_autoplay.value
        prefs.put(PrefsConstants.PREF_KEY_AUTOPLAY_NEXT, enabled)
        _autoplay.value = enabled
    }

    /** Лимит автозагрузки каталога в мобильной сети; общий ключ с настройками телефона. */
    private val _catalogMeteredLimit = MutableStateFlow(
        prefs.get<String>(KEY_CATALOG_METERED_LIMIT) ?: DEFAULT_CATALOG_METERED_LIMIT,
    )
    val catalogMeteredLimit = _catalogMeteredLimit.asStateFlow()
    fun setCatalogMeteredLimit(limit: String) {
        prefs.put(KEY_CATALOG_METERED_LIMIT, limit)
        _catalogMeteredLimit.value = limit
    }

    companion object {
        private const val KEY_CATALOG_METERED_LIMIT = "catalog_metered_limit"
        private const val DEFAULT_CATALOG_METERED_LIMIT = "0"
    }
}
