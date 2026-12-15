package com.arny.mobilecinema.domain.models

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SourceUrlFiltersTest {

    @Test
    fun `dead collaps hosts are dropped, live hosts kept`() {
        val urls = listOf(
            "https://hye1eaipby4w.takedwn.ws/01_22/01/QK6ZFW64/GMZTMAXQ.mp4/master.m3u8",
            "https://ab.matham.ws/09_24/01/02/M7NDEDY2/1108107.mpd",
            "https://o12.anwap.be/ohls/XA7e/1791414210/Film-48596.m3u8",
        )

        assertEquals(
            listOf("https://o12.anwap.be/ohls/XA7e/1791414210/Film-48596.m3u8"),
            urls.playableSourceUrls()
        )
    }

    @Test
    fun `empty string from an empty db column is not a source`() {
        // "".split(",") даёт listOf("") — раньше это считалось ссылкой
        assertTrue("".split(",").playableSourceUrls().isEmpty())
        assertEquals("", "".playableSourceUrl())
    }

    @Test
    fun `subdomains of dead hosts are dropped too`() {
        assertTrue("https://cdn.deliveryv.ws/a/b.mpd".isDeadSourceUrl())
        assertTrue("https://ab.takedwn.ws/a/master.m3u8".isDeadSourceUrl())
        assertFalse("https://deliveryvideo.ws/a.mpd".isDeadSourceUrl())
        assertFalse("".isDeadSourceUrl())
        assertFalse("not a url".isDeadSourceUrl())
    }

    @Test
    fun `cinemaUrlData keeps only live urls`() {
        val data = CinemaUrlData(
            hdUrl = AnwapUrl(
                poster = "p",
                urls = listOf("https://hye1eaipby4w.otsdkstub.ws/a/b.mpd")
            ),
            cinemaUrl = AnwapUrl(
                poster = "p",
                urls = listOf("", "https://o3.anwap.be/ohls/x/y.m3u8")
            )
        )

        val filtered = data.withPlayableSourceUrls()

        assertTrue(filtered.hdUrl?.urls.orEmpty().isEmpty())
        assertEquals("p", filtered.hdUrl?.poster)
        assertEquals(listOf("https://o3.anwap.be/ohls/x/y.m3u8"), filtered.cinemaUrl?.urls)
    }

    @Test
    fun `serial episode keeps live hls and drops dead dash`() {
        val seasons = listOf(
            SerialSeason(
                id = 1,
                episodes = listOf(
                    SerialEpisode(
                        episode = "1",
                        hls = "https://o1.anwap.be/e1.m3u8",
                        dash = "https://hye1eaipby4w.matham.ws/e1.mpd"
                    )
                )
            )
        )

        val episode = seasons.withPlayableSourceUrls().first().episodes.first()

        assertEquals("https://o1.anwap.be/e1.m3u8", episode.hls)
        assertEquals("", episode.dash)
    }

    @Test
    fun `signed anwap url expiry is parsed from path and compared with now`() {
        val url = "https://o3.anwap.be/ohls/abc/1797481564/Film-1_(anwap.org).m3u8"
        val expiry = 1797481564_000L

        assertEquals(expiry, url.signedUrlExpiresAtMillis())
        assertFalse(url.isExpiredSignedUrl(nowMillis = expiry - 1))
        assertTrue(url.isExpiredSignedUrl(nowMillis = expiry))
        assertTrue(url.isExpiredSignedUrl(nowMillis = expiry + 1))
    }

    @Test
    fun `unsigned and foreign urls are not considered expired`() {
        assertFalse("https://cdn.test/video.m3u8".isExpiredSignedUrl(nowMillis = Long.MAX_VALUE))
        assertFalse("https://z1.anwap.be/c/mp4_big/token/1782853455/film.mp4".isExpiredSignedUrl(nowMillis = 1782853455_000L - 1))
        assertTrue("https://z1.anwap.be/c/mp4_big/token/1782853455/film.mp4".isExpiredSignedUrl(nowMillis = 1782853455_000L))
        assertFalse("https://example.com/1797481564/a.mp4".isExpiredSignedUrl(nowMillis = 0L))
    }

    @Test
    fun `movie with only expired signed sources is outdated even when fetched recently`() {
        val now = 1797481564_000L + 10_000L
        val movie = Movie(
            dbId = 1,
            movieId = 1,
            title = "Фильм",
            type = MovieType.CINEMA,
            info = MovieInfo(detailsFetchedAt = now - 1_000L),
            cinemaUrlData = CinemaUrlData(
                cinemaUrl = AnwapUrl(
                    urls = listOf(
                        "https://o3.anwap.be/on/abc/1797481564/Film-1.mp4",
                        "https://z1.anwap.be/c/mp4_big/abc/1797481565/Film-1.mp4",
                    )
                )
            ),
        )

        assertTrue(MovieFreshness.hasOnlyExpiredSources(movie, now))
        assertTrue(MovieFreshness.isOutdated(movie, now))
    }

    @Test
    fun `movie with fresh source is not outdated within max age`() {
        val now = 1797481564_000L
        val movie = Movie(
            dbId = 1,
            movieId = 1,
            title = "Фильм",
            type = MovieType.CINEMA,
            info = MovieInfo(detailsFetchedAt = now - 60_000L),
            cinemaUrlData = CinemaUrlData(
                hdUrl = AnwapUrl(urls = listOf("https://o3.anwap.be/ohls/abc/${now / 1000 + 3600}/Film.m3u8"))
            ),
        )

        assertFalse(MovieFreshness.hasOnlyExpiredSources(movie, now))
        assertFalse(MovieFreshness.isOutdated(movie, now))
    }

    @Test
    fun `stale fetchedAt and empty links use the expected freshness rules`() {
        val now = 1_000_000_000_000L
        val noLinks = Movie(dbId = 1, movieId = 1, title = "Пусто", type = MovieType.CINEMA)
        assertTrue(MovieFreshness.isOutdated(noLinks, now))
        assertFalse(MovieFreshness.hasOnlyExpiredSources(noLinks, now))

        val oldAndEmpty = noLinks.copy(info = MovieInfo(detailsFetchedAt = now - MovieFreshness.MAX_AGE_MS - 1))
        assertTrue(MovieFreshness.isOutdated(oldAndEmpty, now))
        assertFalse(MovieFreshness.hasOnlyExpiredSources(oldAndEmpty, now))

        val freshAndEmpty = noLinks.copy(info = MovieInfo(detailsFetchedAt = now - 1_000L))
        assertFalse(MovieFreshness.isOutdated(freshAndEmpty, now))
    }
}
