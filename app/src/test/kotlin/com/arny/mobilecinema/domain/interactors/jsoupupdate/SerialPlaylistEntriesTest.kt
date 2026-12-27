package com.arny.mobilecinema.domain.interactors.jsoupupdate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SerialPlaylistEntriesTest {

    @Test
    fun `playlist episode label comes from title rather than array position`() {
        assertEquals("1", playlistEpisodeLabel("1 серия", fallbackIndex = 99))
        assertEquals("11", playlistEpisodeLabel("Плотина (1 сезон) - 11 серия", fallbackIndex = 99))
        assertEquals("7", playlistEpisodeLabel("Серия 7", fallbackIndex = 99))
        assertEquals("1-2", playlistEpisodeLabel("Звездные врата - 1-2 серия", fallbackIndex = 99))
        assertEquals("4", playlistEpisodeLabel("Без номера", fallbackIndex = 3))
    }

    @Test
    fun `duplicate voiceover entry is not renumbered as next episode`() {
        val selected = selectPlaylistEpisodes(
            listOf("1 серия", "1 серия", "2 серия", "3 серия")
        )

        assertEquals(
            listOf("1" to 0, "2" to 2, "3" to 3),
            selected.map { it.episodeLabel to it.index },
        )
    }
}
