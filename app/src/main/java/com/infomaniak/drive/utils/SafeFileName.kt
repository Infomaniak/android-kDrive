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
package com.infomaniak.drive.utils

import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/**
 * Reduces a file name received from outside the app (display names shared through
 * ACTION_SEND intents, subject lines, user rename dialogs...) to a single safe path component.
 * Path separators are removed without discarding the remaining display text, and anything that
 * could resolve outside the target directory (empty, ".", "..") is rejected.
 *
 * Returns null when no safe name can be derived, so callers can fall back to a locally
 * generated name instead of trusting external input.
 */
fun String?.toSafeFileName(): String? {
    if (isNullOrBlank()) return null
    val fileName = replace("/", "").replace("\\", "")
    return fileName.takeIf { it.isSafePathSegment() }
}

private fun String.isSafePathSegment(): Boolean {
    return isNotBlank() && this != "." && this != ".." && none { it == '/' || it == '\\' || it == '\u0000' }
}

private fun String.isSafeRelativePath(): Boolean {
    if (isBlank() || contains('\\') || contains('\u0000')) return false

    val relativePath = removePrefix("/")
    if (relativePath.isEmpty() || relativePath.startsWith("/")) return false

    return relativePath.split('/').all { it.isSafePathSegment() }
}

/**
 * Resolves a child without allowing traversal, absolute-path tricks, or symlinks in any relative path component.
 */
internal fun IOFile.resolveContainedPath(relativePath: String): IOFile? {
    if (!relativePath.isSafeRelativePath()) return null

    val relative = relativePath.removePrefix("/")
    var currentPath = toPath().toAbsolutePath().normalize()
    for (component in relative.split('/')) {
        currentPath = currentPath.resolve(component)
        if (runCatching { Files.isSymbolicLink(currentPath) }.getOrDefault(true)) return null
    }

    val root = runCatching { canonicalFile }.getOrNull() ?: return null
    val candidate = IOFile(this, relative)
    val normalizedRoot = root.toPath().toAbsolutePath().normalize()
    val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
    return canonicalCandidate.takeIf {
        it != root && it.toPath().toAbsolutePath().normalize().startsWith(normalizedRoot)
    }
}

internal fun IOFile.resolveContainedFile(fileName: String): IOFile? {
    if (!fileName.isSafePathSegment()) return null
    return resolveContainedPath(fileName)
}

internal fun IOFile.createUniqueTempFile(): IOFile {
    if (!isDirectory) throw IOException("Invalid temporary directory: $this")
    return IOFile.createTempFile("kdrive-", ".tmp", this)
}

private fun String.sha256(): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun idPrefixedFileName(fileId: Int, fileName: String): String {
    return "${fileId}_${fileName.sha256()}"
}

internal fun publicShareCachePath(driveId: Int, publicShareUuid: String, fileId: Int, fileName: String): String {
    val key = "$driveId:${publicShareUuid.length}:$publicShareUuid:$fileId"
    return "${key.sha256()}/${idPrefixedFileName(fileId, fileName)}"
}
