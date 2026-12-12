package com.arny.mobilecinema.domain.interactors.update

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Политика трафика §3.2: на тарифицируемой сети архив грузится автоматически,
 * только если его размер известен и укладывается в лимит пользователя.
 */
class CatalogDownloadBudgetTest {

    @Test fun `check only budget never downloads`() {
        assertFalse(CatalogDownloadBudget.allowsAutomaticDownload(sizeBytes = 1_000L, budgetBytes = CatalogDownloadBudget.CHECK_ONLY))
        assertFalse(CatalogDownloadBudget.allowsAutomaticDownload(sizeBytes = null, budgetBytes = CatalogDownloadBudget.CHECK_ONLY))
    }

    @Test fun `package over the limit is not downloaded silently`() {
        assertTrue(CatalogDownloadBudget.allowsAutomaticDownload(500_000L, 1_048_576L))
        assertFalse(CatalogDownloadBudget.allowsAutomaticDownload(2_000_000L, 1_048_576L))
        assertFalse(CatalogDownloadBudget.allowsAutomaticDownload(1_048_577L, 1_048_576L))
    }

    @Test fun `unknown or empty size is not comparable with a finite limit`() {
        assertFalse(CatalogDownloadBudget.allowsAutomaticDownload(null, 1_048_576L))
        assertFalse(CatalogDownloadBudget.allowsAutomaticDownload(0L, 1_048_576L))
    }

    @Test fun `unlimited budget removes the size requirement`() {
        assertTrue(CatalogDownloadBudget.allowsAutomaticDownload(null, CatalogDownloadBudget.UNLIMITED))
        assertTrue(CatalogDownloadBudget.allowsAutomaticDownload(50_000_000L, CatalogDownloadBudget.UNLIMITED))
    }
}
