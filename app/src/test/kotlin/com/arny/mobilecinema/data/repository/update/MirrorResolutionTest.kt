package com.arny.mobilecinema.data.repository.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MirrorResolutionTest {

    @Test
    fun `mirror liveness probes the catalog root instead of the removed films path`() {
        assertEquals("https://mm.anwap.media/", mirrorCatalogUrl("https://mm.anwap.media"))
        assertEquals("https://mm.anwap.media/", mirrorCatalogUrl("https://mm.anwap.media/"))
    }

    @Test
    fun `live catalog requires 2xx and cards`() {
        assertTrue(isMirrorCatalogResponse(status = 200, hasCatalogCards = true))
        assertFalse(isMirrorCatalogResponse(status = 200, hasCatalogCards = false))
        assertFalse(isMirrorCatalogResponse(status = 302, hasCatalogCards = true))
        assertFalse(isMirrorCatalogResponse(status = 503, hasCatalogCards = true))
    }
}
