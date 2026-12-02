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

import com.infomaniak.drive.ui.OnlyOfficeUrlPolicy.InitialLoad
import com.infomaniak.drive.ui.OnlyOfficeUrlPolicy.Navigation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OnlyOfficeNavigationTest {

    private val kDrive = "https://kdrive.infomaniak.com"
    private val kSuite = "https://ksuite.infomaniak.com"
    private val autolog = "https://manager.infomaniak.com/v3/mobile_login"
    private val policy = OnlyOfficeUrlPolicy(kDrive, autolog)

    private fun navigate(url: String, mainFrame: Boolean = true, gesture: Boolean = false, redirect: Boolean = false) =
        policy.navigation(url, mainFrame, gesture, redirect)

    @Test
    fun `kSuite editor and file list paths work with and without a prefix`() {
        for (base in listOf(kDrive, "$kSuite/kdrive", "$kSuite/all/kdrive", "$kSuite/organization/example/kdrive")) {
            assertEquals(Navigation.LOAD, navigate("$base/app/office/123/456", redirect = true))
            assertEquals(Navigation.CLOSE, navigate("$base/app/drive/123/files/456"))
            assertEquals(Navigation.LOAD, navigate("$base/app/drive/123/files/456", mainFrame = false))
        }
    }

    @Test
    fun `similar paths outside the kSuite kDrive app remain external`() {
        for (url in listOf(
            "$kSuite/all/kdrive-other/app/office/123/456",
            "$kSuite/all/kdrive/other",
            "https://example.com/all/kdrive/app/office/123/456",
            "$kSuite:8443/all/kdrive/app/office/123/456",
            "$kSuite/all/kdrive/app/drive/../settings",
            "$kSuite/all/kdrive/app/drive/%2e%2e/settings",
            "$autolog-extra",
        )) {
            assertEquals(Navigation.BLOCK, navigate(url, redirect = true), url)
            assertEquals(Navigation.OPEN_BROWSER, navigate(url, gesture = true), url)
        }
    }

    @Test
    fun `public share previews stay open while share roots exit`() {
        for (base in listOf(kDrive, "$kSuite/kdrive", "$kSuite/all/kdrive")) {
            val share = "$base/app/share/123/share-id"
            assertEquals(Navigation.LOAD, navigate("$share/preview/text/456?sharelink_token=test"), base)
            assertEquals(Navigation.OPEN_APP, navigate(share, gesture = true))
            assertEquals(Navigation.BLOCK, navigate(share))
            assertEquals(Navigation.BLOCK, navigate("$share/preview/text", gesture = true))
        }
    }

    @Test
    fun `public share folder and file deeplinks are handed to the native app`() {
        for (path in listOf(
            "/app/share/123/share-id",
            "/app/share/123/share-id/files/456",
            "/all/kdrive/app/share/123/share-id",
            "/all/kdrive/app/share/123/share-id/files/456",
        )) {
            val host = if (path.startsWith("/all")) kSuite else kDrive
            assertEquals(Navigation.OPEN_APP, navigate("$host$path", gesture = true))
        }
    }

    @Test
    fun `autolog uses its exact HTTPS endpoint and never runs in a frame`() {
        assertEquals(Navigation.CLOSE, navigate("$autolog?url=$kDrive/app/office/123/456"))
        assertEquals(Navigation.BLOCK, navigate(autolog, mainFrame = false))
    }

    @Test
    fun `external browser requires a direct user gesture in the main frame`() {
        val external = "https://example.com/page"
        assertEquals(Navigation.OPEN_BROWSER, navigate(external, gesture = true))
        assertEquals(Navigation.BLOCK, navigate(external, gesture = true, redirect = true))
        assertEquals(Navigation.BLOCK, navigate(external, mainFrame = false, gesture = true))
        assertEquals(Navigation.BLOCK, navigate(external))
        assertEquals(Navigation.BLOCK, navigate("mailto:contact@example.com", gesture = true))
    }

    @Test
    fun `the print server is not trusted for WebView navigation or authentication`() {
        val url = "https://onlyoffice.infomaniak.com/rendered.pdf"
        assertEquals(Navigation.BLOCK, navigate(url, redirect = true))
        assertEquals(Navigation.BLOCK, navigate(url, mainFrame = false))
        assertEquals(InitialLoad.BLOCK, policy.initialLoad("$autolog?url=$url"))
    }

    @Test
    fun `only the expected autolog request can carry the account token`() {
        val editor = "$kDrive/app/office/123/456"
        assertEquals(InitialLoad.AUTHENTICATED, policy.initialLoad("$autolog?url=$editor"))
        assertEquals(InitialLoad.PUBLIC_SHARE, policy.initialLoad("$kDrive/app/share/123/share-id/preview/text/456"))
        for (url in listOf(
            editor,
            "$autolog?url=https://example.com/app/office/123/456",
            "$autolog?url=$editor&other=parameter",
            "$autolog-extra?url=$editor",
            "https://manager.infomaniak.com:8443/v3/mobile_login?url=$editor",
        )) {
            assertEquals(InitialLoad.BLOCK, policy.initialLoad(url), url)
        }
    }
}
