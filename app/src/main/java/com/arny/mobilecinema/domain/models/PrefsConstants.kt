package com.arny.mobilecinema.domain.models

object PrefsConstants {
    const val LAST_DATA_UPDATE = "last_data_update"
    /** Эпоха-миллис последней успешной проверки версии: кулдаун автопроверки (см. DataUpdateInteractorImpl). */
    const val LAST_SUCCESSFUL_UPDATE_CHECK = "last_successful_update_check"
    const val DEVICE_UUID = "DEVICE_UUID"
    const val BASE_URL          = "anwap_base_url"

    // Порядки списков
    const val ORDER            = "movies_order"           // обычный список фильмов
    const val HISTORY_ORDER    = "movies_history_order"   // история просмотра
    const val FAVORITE_ORDER   = "movies_favorite_order"  // избранное

    const val PREF_KEY_PIP_MODE = "pref_key_pip_mode"
    const val PREF_KEY_HOME_HIGHLIGHTS_ENABLED = "pref_key_home_highlights_enabled"
    const val PREF_KEY_COMPOSE_HOME = "pref_compose_home"
    const val PREF_KEY_AUTOPLAY_NEXT = "pref_autoplay_next"

    /** Лимит автоматической загрузки каталога в тарифицируемой сети: 0 — только проверка, -1 — без ограничений. */
    const val CATALOG_METERED_LIMIT = "catalog_metered_limit"

    /** Показывали ли уже системный запрос уведомлений (Android 13+); повторно не спрашиваем. */
    const val PREF_KEY_NOTIFICATION_PROMPT_SHOWN = "pref_notification_prompt_shown"

    /** Фоновое суточное обновление каталога (Wi-Fi + зарядка на телефоне); по умолчанию включено. */
    const val PREF_KEY_BACKGROUND_SYNC = "pref_background_sync"
}
