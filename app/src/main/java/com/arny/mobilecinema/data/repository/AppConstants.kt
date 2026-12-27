package com.arny.mobilecinema.data.repository

object AppConstants {
    /**
     * Стабильная точка входа для автоопределения рабочего домена.
     * Приложение на каждом запуске загружает эту страницу, находит актуальное
     * зеркало (якорь «Фильмы») и сохраняет его в prefs. Не зависит от
     * build-time секретов и внешних файлов.
     */
    const val ENTRY_POINT_URL = "https://my.anwap.love"
    const val UPDATE_FILE = "update.txt"
    const val ACTION_UPDATE = "ACTION_UPDATE"
    const val ACTION_UPDATE_BY_URL = "ACTION_UPDATE_BY_URL"
    const val ACTION_DOWNLOAD_DATABASE = "ACTION_DOWNLOAD_DATABASE"
    const val ACTION_UPDATE_ALL = "ACTION_UPDATE_ALL"
    const val ACTION_UPDATE_STATUS = "ACTION_UPDATE_STATUS"
    const val ACTION_UPDATE_STATUS_STARTED = "ACTION_UPDATE_STATUS_STARTED"
    const val ACTION_UPDATE_STATUS_COMPLETE_SUCCESS = "ACTION_UPDATE_STATUS_COMPLETE_SUCCESS"
    const val ACTION_UPDATE_STATUS_COMPLETE_ERROR = "ACTION_UPDATE_STATUS_COMPLETE_ERROR"
    const val ACTION_UPDATE_STATUS_CANCELLED = "ACTION_UPDATE_STATUS_CANCELLED"
    const val ACTION_UPDATE_STATUS_PROGRESS = "ACTION_UPDATE_STATUS_PROGRESS"
    const val ACTION_CACHE_VIDEO_COMPLETE = "ACTION_CACHE_VIDEO_COMPLETE"
    const val ACTION_DOWNLOAD_FILE_COMPLETE = "ACTION_DOWNLOAD_FILE_COMPLETE"
    const val ACTION_CACHE_VIDEO_UPDATE = "ACTION_CACHE_VIDEO_UPDATE"
    /** Кеширование прервано ошибкой: UI должен сказать об этом, а не молчать. */
    const val ACTION_CACHE_VIDEO_ERROR = "ACTION_CACHE_VIDEO_ERROR"
    const val ACTION_DOWNLOAD_FILE = "ACTION_DOWNLOAD_FILE"
    const val ACTION_CACHE_MOVIE = "ACTION_CACHE_MOVIE"
    const val ACTION_CACHE_MOVIE_CANCEL = "ACTION_CACHE_MOVIE_CANCEL"
    const val ACTION_UPDATE_ALL_CANCEL = "ACTION_UPDATE_ALL_CANCEL"
    const val ACTION_CACHE_MOVIE_EXIT = "ACTION_CACHE_MOVIE_EXIT"
    const val ACTION_CACHE_MOVIE_PAUSE = "ACTION_CACHE_MOVIE_PAUSE"
    const val ACTION_CACHE_MOVIE_RESUME = "ACTION_CACHE_MOVIE_RESUME"
    const val ACTION_CACHE_MOVIE_SKIP = "ACTION_CACHE_MOVIE_SKIP"
    const val SERVICE_PARAM_CACHE_URL = "SERVICE_PARAM_CACHE_URL"
    const val SERVICE_PARAM_CACHE_MOVIE_PAGE_URL = "SERVICE_PARAM_CACHE_MOVIE_PAGE_URL"
    const val SERVICE_PARAM_PERCENT = "SERVICE_PARAM_PERCENT"
    const val SERVICE_PARAM_BYTES = "SERVICE_PARAM_BYTES"
    const val SERVICE_PARAM_RESET_CURRENT_DOWNLOADS = "SERVICE_PARAM_RESET_CURRENT_DOWNLOADS"
    const val SERVICE_PARAM_CACHE_TITLE = "SERVICE_PARAM_CACHE_TITLE"
    const val SERVICE_PARAM_CACHE_SEASON = "SERVICE_PARAM_CACHE_SEASON"
    const val SERVICE_PARAM_CACHE_EPISODE = "SERVICE_PARAM_CACHE_EPISODE"
    const val SERVICE_PARAM_URL = "SERVICE_PARAM_URL"
    const val SERVICE_PARAM_FILE = "SERVICE_PARAM_FILE"
    const val SERVICE_PARAM_FORCE_ALL = "SERVICE_PARAM_FORCE_ALL"
    const val SERVICE_PARAM_DOWNLOAD_URL = "SERVICE_PARAM_DOWNLOAD_URL"
    const val SERVICE_PARAM_DOWNLOAD_TYPE = "SERVICE_PARAM_DOWNLOAD_TYPE"
    const val SERVICE_PARAM_UPDATE_URL = "SERVICE_PARAM_UPDATE_URL"

    /** Идентификаторы карточки в broadcast завершения разбора (id — сайтовый, не dbId). */
    const val EXTRA_MOVIE_ID = "EXTRA_MOVIE_ID"
    const val EXTRA_MOVIE_PAGE_URL = "EXTRA_MOVIE_PAGE_URL"

    /** Текст текущего этапа обновления карточки (сезон/серия + процент). */
    const val EXTRA_UPDATE_TEXT = "update_text"

    /** Название карточки для уведомления: без него пользователь видел «Обновление \"Ошибка 404\"». */
    const val SERVICE_PARAM_UPDATE_TITLE = "SERVICE_PARAM_UPDATE_TITLE"

    /** Разбор запущен экраном деталей (фоновое обновление карточки), а не импортом ссылки. */
    const val SERVICE_PARAM_UPDATE_BACKGROUND = "SERVICE_PARAM_UPDATE_BACKGROUND"
    const val SERVICE_PARAM_DOWNLOAD_FILENAME = "SERVICE_PARAM_DOWNLOAD_FILENAME"
    const val SERVICE_PARAM_DOWNLOAD_TITLE = "SERVICE_PARAM_DOWNLOAD_TITLE"
    const val SERVICE_PARAM_DOWNLOAD_TYPE_MP4 = "SERVICE_PARAM_DOWNLOAD_TYPE_MP4"
    const val SERVICE_PARAM_DOWNLOAD_TYPE_M3U8 = "SERVICE_PARAM_DOWNLOAD_TYPE_M3U8"

    object PARAMS {
        const val DIRECTOR = "director"
        const val ACTOR = "actor"
        const val GENRE = "genre"
    }

    object Order {
        const val SMART = "order_smart"
        const val NONE = "order_none"
        const val RATINGS = "order_ratings"
        const val TITLE = "order_title"
        const val YEAR_DESC = "order_yearD"
        const val YEAR_ASC = "order_yearA"
        const val LAST_TIME = "order_last"
    }

    object SearchType {
        const val SEARCH_RESULT = "SEARCH_RESULT"
        const val TITLE = "title"
        const val DIRECTORS = "directors"
        const val ACTORS = "actors"
        const val GENRES = "genres"
        const val CINEMA = "cinema"
        const val SERIAL = "serial"
    }

    object Player {
        const val SEASON = "SEASON"
        const val EPISODE = "EPISODE"
    }

    object FRAGMENTS {
        const val RESULTS = "RESULTS"
    }
}
