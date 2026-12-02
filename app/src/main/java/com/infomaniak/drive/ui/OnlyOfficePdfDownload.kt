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

import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.net.URISyntaxException
import javax.net.ssl.HttpsURLConnection

private const val MAX_REDIRECTS = 5
private const val TIMEOUT_MS = 15_000
private val pdfSignature = "%PDF-".toByteArray(Charsets.US_ASCII)

internal fun isPdf(contentType: String?): Boolean =
    contentType?.substringBefore(';')?.trim().equals("application/pdf", ignoreCase = true)

internal fun copyOnlyOfficePdf(
    initialUri: URI,
    destination: OutputStream,
    isTrusted: (URI) -> Boolean,
    connect: (URI) -> HttpsURLConnection = {
        it.toURL().openConnection() as? HttpsURLConnection ?: throw IOException("OnlyOffice PDF requires HTTPS")
    },
) {
    var uri = initialUri
    repeat(MAX_REDIRECTS + 1) { hop ->
        if (!isTrusted(uri)) throw IOException("Untrusted OnlyOffice PDF origin")
        val connection = connect(uri)
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            when (connection.responseCode) {
                301, 302, 303, 307, 308 -> {
                    if (hop == MAX_REDIRECTS) throw IOException("Too many OnlyOffice PDF redirects")
                    val location = connection.getHeaderField("Location") ?: throw IOException("Missing PDF redirect location")
                    uri = try {
                        uri.resolve(URI(location))
                    } catch (_: URISyntaxException) {
                        throw IOException("Invalid PDF redirect location")
                    }
                }
                HttpsURLConnection.HTTP_OK -> {
                    connection.inputStream.buffered().use { input ->
                        val header = ByteArray(PDF_HEADER_SEARCH_LIMIT)
                        var headerSize = 0
                        while (headerSize < header.size) {
                            val read = input.read(header, headerSize, header.size - headerSize)
                            if (read < 0) break
                            headerSize += read
                            if (header.copyOf(headerSize).containsPdfSignature()) break
                        }
                        if (!header.copyOf(headerSize).containsPdfSignature()) throw IOException("Missing PDF signature")
                        destination.write(header, 0, headerSize)
                        input.copyTo(destination)
                    }
                    return
                }

                else -> throw IOException("OnlyOffice PDF request failed")
            }
        } finally {
            connection.disconnect()
        }
    }
}

private const val PDF_HEADER_SEARCH_LIMIT = 1024

private fun ByteArray.containsPdfSignature(): Boolean =
    (0..size - pdfSignature.size).any { start ->
        pdfSignature.indices.all { offset -> this[start + offset] == pdfSignature[offset] }
    }
