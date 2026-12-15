package com.arny.mobilecinema.presentation.services

import androidx.work.NetworkType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Фоновая загрузка каталога не должна трогать тарифицируемую сеть, а требование
 * зарядки корректно только для устройств с батареей: на Android TV датчика нет.
 */
class CatalogSyncConstraintsTest {
    @Test
    fun `phone waits for unmetered network and charging`() {
        val constraints = buildSyncConstraints(isTv = false)

        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresCharging())
        assertTrue(constraints.requiresBatteryNotLow())
    }

    @Test
    fun `tv waits for unmetered network only`() {
        val constraints = buildSyncConstraints(isTv = true)

        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertFalse(constraints.requiresCharging())
        assertFalse(constraints.requiresBatteryNotLow())
    }
}
