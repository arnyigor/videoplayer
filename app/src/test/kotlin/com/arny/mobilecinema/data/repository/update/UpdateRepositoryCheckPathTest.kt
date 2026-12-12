package com.arny.mobilecinema.data.repository.update

import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * Регрессия проверки частичного архива (§3.1): наличие подтверждает только успешный
 * HTTP-статус, отсутствие — только 404. Ошибка 5xx раньше считалась «отлично от 404»
 * и могла тихо перевести обновление на загрузку полного архива.
 */
class UpdateRepositoryCheckPathTest {

    @Test fun `successful status confirms the partial archive`() {
        assertTrue(archiveAvailability(HttpStatusCode.OK))
    }

    @Test fun `only 404 confirms the partial archive is absent`() {
        assertFalse(archiveAvailability(HttpStatusCode.NotFound))
    }

    @Test fun `server error is an error and never a silent absence`() {
        assertThrows(IOException::class.java) {
            archiveAvailability(HttpStatusCode.ServiceUnavailable)
        }
        assertThrows(IOException::class.java) {
            archiveAvailability(HttpStatusCode.InternalServerError)
        }
    }
}
