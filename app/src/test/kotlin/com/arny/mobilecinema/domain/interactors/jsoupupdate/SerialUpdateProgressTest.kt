package com.arny.mobilecinema.domain.interactors.jsoupupdate

import com.arny.mobilecinema.domain.models.UpdateType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SerialUpdateProgressTest {

    @Test
    fun `serial progress includes stage counts and percent`() {
        val progress = SerialUpdateProgress(
            completedEpisodes = 6,
            totalEpisodes = 12,
            stage = "Сезон 1 из 2 • серия 6 из 6",
        )

        assertEquals(50, progress.percent)
        val map = progress.toProgressMap()
        assertEquals("Сезон 1 из 2 • серия 6 из 6", map[UpdateType.PAGE_CURRENT_LINK])
        assertEquals("6", map[UpdateType.CURRENT_INDEX])
        assertEquals("12", map[UpdateType.TOTAL_COUNT])
        assertEquals("50", map[UpdateType.PROGRESS1])
    }

    @Test
    fun `serial progress without known total stays indeterminate`() {
        val progress = SerialUpdateProgress(
            completedEpisodes = 2,
            totalEpisodes = 0,
            stage = "Сезон 1 из 2",
        )

        assertNull(progress.percent)
        val map = progress.toProgressMap()
        assertEquals("2", map[UpdateType.CURRENT_INDEX])
        assertFalse(map.containsKey(UpdateType.TOTAL_COUNT))
        assertFalse(map.containsKey(UpdateType.PROGRESS1))
    }

    @Test
    fun `serial stage names season and episode when episode is known`() {
        assertEquals("Сезон 2 из 5", serialEpisodeStage(2, 5))
        assertEquals(
            "Сезон 2 из 5 • серия 7 из 24",
            serialEpisodeStage(2, 5, episode = 7, totalEpisodesInSeason = 24),
        )
        assertEquals(
            "Сезон 2 из 5 • серия 7",
            serialEpisodeStage(2, 5, episode = 7, totalEpisodesInSeason = 0),
        )
    }
}
