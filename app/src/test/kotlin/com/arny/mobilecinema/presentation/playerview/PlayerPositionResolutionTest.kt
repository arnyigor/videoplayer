package com.arny.mobilecinema.presentation.playerview

import com.arny.mobilecinema.domain.models.Movie
import com.arny.mobilecinema.domain.models.MovieInfo
import com.arny.mobilecinema.domain.models.MovieType
import com.arny.mobilecinema.domain.models.SaveData
import com.arny.mobilecinema.domain.models.SerialEpisode
import com.arny.mobilecinema.domain.models.SerialSeason
import com.arny.mobilecinema.domain.playback.playableRefs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Регрессия главного бага переключения серий: явный выбор S1E1 (индексы 0,0)
 * не должен подменяться сохранённым прогрессом другой серии.
 */
class PlayerPositionResolutionTest {

    private fun series(): Movie = Movie(
        dbId = 10,
        movieId = 100,
        title = "Сериал",
        type = MovieType.SERIAL,
        info = MovieInfo(),
        seasons = listOf(
            SerialSeason(
                id = 1,
                episodes = listOf(
                    SerialEpisode(id = 101, episode = "1", hls = "https://cdn.test/s1e1.m3u8"),
                    SerialEpisode(id = 102, episode = "2", hls = "https://cdn.test/s1e2.m3u8"),
                ),
            ),
            SerialSeason(
                id = 2,
                episodes = listOf(
                    SerialEpisode(id = 201, episode = "1", hls = "https://cdn.test/s2e1.m3u8"),
                    SerialEpisode(id = 202, episode = "2", hls = "https://cdn.test/s2e2.m3u8"),
                ),
            ),
        ),
    )

    private fun episodeId(movie: Movie, part: String): String =
        movie.playableRefs().first { it.id.value.contains(part) }.id.value

    @Test
    fun `explicit first episode is not replaced by shared resume from another episode`() {
        val movie = series()
        val firstEpisode = movie.playableRefs().first()
        val saveData = SaveData(movieDbId = movie.dbId, time = 90_000, seasonPosition = 1, episodePosition = 1)

        val result = resolvePosition(
            movie = movie,
            saveData = saveData,
            argsSeason = 0,
            argsEpisode = 0,
            requestedPlayableId = firstEpisode.id.value,
            sharedResume = PlayableResume(seasonIndex = 1, episodeIndex = 1, positionMs = 42_000),
        )

        assertEquals(Triple(0, 0, 0L), result)
    }

    @Test
    fun `explicit other episode resets position and picks requested episode`() {
        val movie = series()
        val requested = movie.playableRefs().first { it.seasonIndex == 1 && it.episodeIndex == 0 }

        val result = resolvePosition(
            movie = movie,
            saveData = SaveData(movieDbId = movie.dbId, time = 90_000, seasonPosition = 0, episodePosition = 1),
            argsSeason = 1,
            argsEpisode = 0,
            requestedPlayableId = requested.id.value,
            sharedResume = PlayableResume(seasonIndex = 0, episodeIndex = 1, positionMs = 42_000),
        )

        assertEquals(Triple(1, 0, 0L), result)
    }

    @Test
    fun `explicit same episode as shared resume continues from saved position`() {
        val movie = series()
        val requested = movie.playableRefs().first { it.seasonIndex == 1 && it.episodeIndex == 1 }

        val result = resolvePosition(
            movie = movie,
            saveData = SaveData(),
            argsSeason = 1,
            argsEpisode = 1,
            requestedPlayableId = requested.id.value,
            sharedResume = PlayableResume(seasonIndex = 1, episodeIndex = 1, positionMs = 42_000),
        )

        assertEquals(Triple(1, 1, 42_000L), result)
    }

    @Test
    fun `history transition without explicit episode resumes saved episode`() {
        val movie = series()

        val result = resolvePosition(
            movie = movie,
            saveData = SaveData(movieDbId = movie.dbId, time = 15_000, seasonPosition = 1, episodePosition = 0),
            argsSeason = 0,
            argsEpisode = 0,
            sharedResume = null,
        )

        assertEquals(Triple(1, 0, 15_000L), result)
    }

    @Test
    fun `legacy explicit indices still win over saved history`() {
        val movie = series()

        val result = resolvePosition(
            movie = movie,
            saveData = SaveData(movieDbId = movie.dbId, time = 15_000, seasonPosition = 1, episodePosition = 0),
            argsSeason = 0,
            argsEpisode = 1,
            sharedResume = null,
        )

        assertEquals(Triple(0, 1, 0L), result)
    }

    @Test
    fun `playable id matches season and episode coordinates`() {
        val movie = series()
        val first = movie.playableRefs().first()

        assertEquals(0, first.seasonIndex)
        assertEquals(0, first.episodeIndex)
    }
}
