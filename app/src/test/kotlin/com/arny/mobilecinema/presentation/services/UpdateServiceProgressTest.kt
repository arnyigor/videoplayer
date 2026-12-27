package com.arny.mobilecinema.presentation.services

import com.arny.mobilecinema.domain.models.UpdateType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdateServiceProgressTest {

    @Test
    fun `progress accumulates stage counts and percent`() {
        val state = MovieUpdateProgress()
        val event = mapOf(
            UpdateType.PAGE_CURRENT_LINK to "Сезон 2 из 5 • серия 3 из 12",
            UpdateType.CURRENT_INDEX to "3",
            UpdateType.TOTAL_COUNT to "12",
        )

        assertTrue(state.updateFrom(event))
        assertEquals("Сезон 2 из 5 • серия 3 из 12", state.stage)
        assertEquals(3, state.current)
        assertEquals(12, state.total)
        assertEquals(25, state.percent)
        assertEquals("Сезон 2 из 5 • серия 3 из 12 • 25%", state.summary())
        assertFalse(state.updateFrom(event))
    }

    @Test
    fun `explicit event percent wins and does not exceed 100`() {
        val state = MovieUpdateProgress()

        assertTrue(state.updateFrom(mapOf(UpdateType.PROGRESS1 to "100")))
        assertEquals(100, state.percent)
        assertEquals("100%", state.summary())

        state.updateFrom(
            mapOf(
                UpdateType.CURRENT_INDEX to "13",
                UpdateType.TOTAL_COUNT to "12",
            )
        )
        assertEquals(100, state.percent)
    }
}
