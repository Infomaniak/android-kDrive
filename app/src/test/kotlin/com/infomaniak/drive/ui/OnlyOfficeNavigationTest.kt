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

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OnlyOfficeNavigationTest {

    private val kDriveHost = "kdrive.infomaniak.com"

    private fun uri(host: String, path: String): Uri = mockk {
        every { this@mockk.host } returns host
        every { this@mockk.path } returns path
        every { this@mockk.toString() } returns "https://$host$path"
    }

    @Test
    fun `kSuite editor and file list paths work with and without a prefix`() {
        for (prefix in listOf("", "/all", "/organization/example")) {
            val editor = uri("ksuite.infomaniak.com", "$prefix/kdrive/app/office/123/456")
            val fileList = uri("ksuite.infomaniak.com", "$prefix/kdrive/app/drive/123/files/456")

            assertTrue(OnlyOfficeActivity.isOfficeUrl(editor, kDriveHost))
            assertTrue(OnlyOfficeActivity.isKDriveWebAppUrl(editor, kDriveHost))
            assertFalse(OnlyOfficeActivity.isOfficeUrl(fileList, kDriveHost))
            assertTrue(OnlyOfficeActivity.isKDriveWebAppUrl(fileList, kDriveHost))
        }
    }

    @Test
    fun `similar paths outside the kSuite kDrive app remain external`() {
        for ((host, path) in listOf(
            "ksuite.infomaniak.com" to "/all/kdrive-other/app/office/123",
            "example.com" to "/all/kdrive/app/office/123",
            "ksuite.infomaniak.com" to "/all/other/app/office/123",
        )) {
            val url = uri(host, path)
            assertFalse(OnlyOfficeActivity.isOfficeUrl(url, kDriveHost))
            assertFalse(OnlyOfficeActivity.isKDriveWebAppUrl(url, kDriveHost))
        }
    }

    @Test
    fun `existing kDrive editor and file list routes remain supported`() {
        val editor = uri(kDriveHost, "/app/office/123/456")
        val fileList = uri(kDriveHost, "/app/drive/123/files/456")

        assertTrue(OnlyOfficeActivity.isOfficeUrl(editor, kDriveHost))
        assertFalse(OnlyOfficeActivity.isOfficeUrl(fileList, kDriveHost))
        assertTrue(OnlyOfficeActivity.isKDriveWebAppUrl(fileList, kDriveHost))
    }
}
