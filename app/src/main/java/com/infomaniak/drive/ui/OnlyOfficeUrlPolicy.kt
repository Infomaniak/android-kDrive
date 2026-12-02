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

import java.net.URI
import java.net.URISyntaxException

internal class OnlyOfficeUrlPolicy(kDriveUrl: String, autologUrl: String) {

    private val kDrive = URI(kDriveUrl)
    private val autolog = URI(autologUrl)
    private val kSuite = URI("https://ksuite.infomaniak.com")
    private val onlyOffice = URI("https://onlyoffice.infomaniak.com")

    enum class InitialLoad { AUTHENTICATED, PUBLIC_SHARE, BLOCK }
    enum class Navigation { LOAD, CLOSE, OPEN_APP, OPEN_BROWSER, BLOCK }

    fun initialLoad(url: String): InitialLoad {
        val uri = parseWebUrl(url) ?: return InitialLoad.BLOCK
        if (uri.isAt(kDrive) && publicSharePreview.matches(uri.rawPath)) return InitialLoad.PUBLIC_SHARE

        if (!isAutolog(uri)) return InitialLoad.BLOCK
        // The app generates a single `url` parameter pointing to a private kDrive document.
        val query = uri.rawQuery?.takeIf { it.startsWith("url=") } ?: return InitialLoad.BLOCK
        val destination = parseWebUrl(query.removePrefix("url=")) ?: return InitialLoad.BLOCK
        return if (destination.isAt(kDrive) && privateEditor.matches(destination.rawPath) &&
            destination.rawQuery == null && destination.rawFragment == null
        ) {
            InitialLoad.AUTHENTICATED
        } else {
            InitialLoad.BLOCK
        }
    }

    fun navigation(url: String, isMainFrame: Boolean, hasGesture: Boolean, isRedirect: Boolean): Navigation {
        val uri = parseWebUrl(url) ?: return Navigation.BLOCK
        if (isAutolog(uri)) return if (isMainFrame) Navigation.CLOSE else Navigation.BLOCK

        val appPath = when {
            uri.isAt(kDrive) -> uri.rawPath
            uri.isAt(kSuite) && uri.rawPath == uri.normalize().rawPath && !encodedPathDelimiter.containsMatchIn(uri.rawPath) ->
                kSuiteKDrive.matchEntire(uri.rawPath)?.groupValues?.get(1)
            else -> null
        }
        if (appPath != null) {
            if (publicSharePreview.matches(appPath)) return Navigation.LOAD
            if (appPath.startsWith("/app/share/")) {
                return if (publicShareRoot.matches(appPath) && isMainFrame && hasGesture && !isRedirect) {
                    Navigation.OPEN_APP
                } else {
                    Navigation.BLOCK
                }
            }
            return if (privateEditor.matches(appPath) || !isMainFrame) Navigation.LOAD else Navigation.CLOSE
        }

        return if (isMainFrame && hasGesture && !isRedirect) Navigation.OPEN_BROWSER else Navigation.BLOCK
    }

    fun isTrustedDownload(uri: URI): Boolean = uri.isWebUrl() && (uri.isAt(kDrive) || uri.isAt(kSuite) || uri.isAt(onlyOffice))

    private fun isAutolog(uri: URI): Boolean = uri.isAt(autolog) && uri.rawPath == autolog.rawPath

    private fun URI.isAt(origin: URI): Boolean = scheme.equals("https", ignoreCase = true) &&
        host.equals(origin.host, ignoreCase = true) && (port == -1 || port == 443)

    private fun parseWebUrl(url: String): URI? = try {
        URI(url).takeIf { it.isWebUrl() }
    } catch (_: URISyntaxException) {
        null
    }

    private fun URI.isWebUrl(): Boolean = host != null && rawUserInfo == null &&
        (scheme.equals("https", ignoreCase = true) || scheme.equals("http", ignoreCase = true))

    private companion object {
        val privateEditor = Regex("/app/office/[0-9]+/[0-9]+/?")
        val publicSharePreview = Regex("/app/share/[0-9]+/[A-Za-z0-9_-]+/preview/text/[0-9]+/?")
        val publicShareRoot = Regex("/app/share/[0-9]+/[a-z0-9-]+(?:/files/[0-9]+)?/?")
        val kSuiteKDrive = Regex("(?:/[A-Za-z0-9_-]+)*?/kdrive((?:/app(?:/(?:drive|office|share|collaborate)(?:/.*)?)?)?/?)")
        val encodedPathDelimiter = Regex("%(?:2e|2f|5c)", RegexOption.IGNORE_CASE)
    }
}
