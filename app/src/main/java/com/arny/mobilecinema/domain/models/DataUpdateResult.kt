package com.arny.mobilecinema.domain.models

data class DataUpdateResult(
    val updateDateTime: String,
    val hasPartUpdate: Boolean = false,
    /** Можно ли начать загрузку автоматически с учётом сети и лимита пользователя. */
    val canAutoDownload: Boolean = false,
)
