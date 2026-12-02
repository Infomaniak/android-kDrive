/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.infomaniak.drive.ui

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection

class OnlyOfficePdfDownloadTest {

    private val start = URI("https://kdrive.infomaniak.com/document.pdf")
    private val renderedPdf = URI("https://onlyoffice.infomaniak.com/rendered.pdf")
    private val policy = OnlyOfficeUrlPolicy("https://kdrive.infomaniak.com", "https://manager.infomaniak.com/v3/mobile_login")

    @Test
    fun `trusted redirects can return a PDF`() {
        val redirect = response(302, location = renderedPdf.toString())
        val pdf = "%PDF-1.7\nexample".toByteArray()
        val document = response(200, type = "application/pdf", body = pdf)
        val output = ByteArrayOutputStream()

        copyOnlyOfficePdf(start, output, policy::isTrustedDownload) { uri ->
            if (uri == start) redirect else {
                assertEquals(renderedPdf, uri)
                document
            }
        }

        assertArrayEquals(pdf, output.toByteArray())
        verify { redirect.instanceFollowRedirects = false }
    }

    @Test
    fun `redirects outside the trusted HTTPS origins are not requested`() {
        for (location in listOf(
            "https://example.com/document.pdf",
            "http://kdrive.infomaniak.com/document.pdf",
            "https://kdrive.infomaniak.com:8443/document.pdf",
            "http://onlyoffice.infomaniak.com/document.pdf",
            "https://onlyoffice.infomaniak.com:8443/document.pdf",
        )) {
            val redirect = response(302, location = location)
            assertThrows<IOException> {
                copyOnlyOfficePdf(start, ByteArrayOutputStream(), policy::isTrustedDownload) { uri ->
                    assertEquals(start, uri)
                    redirect
                }
            }
        }
    }

    @Test
    fun `non PDF responses are rejected before reaching the print destination`() {
        for (document in listOf(
            response(200, type = "text/html", body = "<html>not a PDF".toByteArray()),
            response(200, type = "application/octet-stream", body = "not a PDF".toByteArray()),
        )) {
            val output = ByteArrayOutputStream()
            assertThrows<IOException> { copyOnlyOfficePdf(start, output, policy::isTrustedDownload) { document } }
            assertEquals(0, output.size())
        }
    }

    @Test
    fun `PDF content is printed even when the server uses a generic MIME type or leading bytes`() {
        val content = "prefix".toByteArray() + "%PDF-1.7\nexample".toByteArray()
        val document = response(200, type = "application/octet-stream", body = content)
        val output = ByteArrayOutputStream()

        copyOnlyOfficePdf(renderedPdf, output, policy::isTrustedDownload) { document }

        assertArrayEquals(content, output.toByteArray())
    }

    private fun response(code: Int, location: String? = null, type: String? = null, body: ByteArray = byteArrayOf()) =
        mockk<HttpsURLConnection>(relaxed = true) {
            every { responseCode } returns code
            every { getHeaderField("Location") } returns location
            every { contentType } returns type
            every { inputStream } returns body.inputStream()
        }
}
