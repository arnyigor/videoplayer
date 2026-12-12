package com.arny.mobilecinema.domain.interactors.update

/**
 * Политика автоматической загрузки архива каталога в тарифицируемой сети.
 *
 * На нетарифицируемой сети решение принимает вызывающая сторона: там ограничение
 * не нужно. Здесь только бюджет пользователя и фактический размер пакета.
 */
object CatalogDownloadBudget {
    /** Только проверка версии, архив не загружается автоматически. */
    const val CHECK_ONLY = 0L

    /** Без ограничения размера. */
    const val UNLIMITED = -1L

    /**
     * @param sizeBytes размер выбранного архива; null — сервер не сообщил его
     * @param budgetBytes лимит пользователя: [CHECK_ONLY] или [UNLIMITED]
     */
    fun allowsAutomaticDownload(sizeBytes: Long?, budgetBytes: Long): Boolean = when {
        budgetBytes == UNLIMITED -> true
        budgetBytes <= CHECK_ONLY -> false
        // Неизвестный размер нельзя сравнивать с лимитом: молча тратим трафик.
        sizeBytes == null || sizeBytes <= 0L -> false
        else -> sizeBytes <= budgetBytes
    }
}
