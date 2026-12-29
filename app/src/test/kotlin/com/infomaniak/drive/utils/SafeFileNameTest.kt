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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files

class SafeFileNameTest {

    @TempDir
    lateinit var tempDir: IOFile

    @Test
    fun `keeps simple names untouched`() {
        assertEquals("report.pdf", "report.pdf".toSafeFileName())
        assertEquals("mon fichier.txt", "mon fichier.txt".toSafeFileName())
    }

    @Test
    fun `removes separators without discarding display text`() {
        assertEquals("....etcbar.txt", "../../etc/bar.txt".toSafeFileName())
        assertEquals("....databasesuser_database", "../../databases/user_database".toSafeFileName())
        assertEquals("....databases...user_database-wal", "../../databases/./././user_database-wal".toSafeFileName())
        assertEquals("....foo", "..\\..\\foo".toSafeFileName())
        assertEquals("Invoice 122026.txt", "Invoice 12/2026.txt".toSafeFileName())
        assertEquals("Invoice 122026.txt", "Invoice 12\\2026.txt".toSafeFileName())
    }

    @Test
    fun `rejects names that remain unsafe after separator removal`() {
        assertNull("..".toSafeFileName())
        assertNull(".".toSafeFileName())
        assertNull("./".toSafeFileName())
        assertNull("../".toSafeFileName())
        assertEquals("foo..", "foo/..".toSafeFileName())
        assertEquals("foo....", "foo/../..".toSafeFileName())
    }

    @Test
    fun `rejects empty and separator-only names`() {
        assertNull("".toSafeFileName())
        assertNull("   ".toSafeFileName())
        assertNull(null.toSafeFileName())
        assertNull("/".toSafeFileName())
    }

    @Test
    fun `keeps name when only trailing separators`() {
        assertEquals("foo", "foo///".toSafeFileName())
        assertEquals("foo", "foo\\".toSafeFileName())
    }

    @Test
    fun `rejects null character in names`() {
        assertNull("bad\u0000name".toSafeFileName())
    }

    @Test
    fun `resolves ordinary remote paths inside root`() {
        val root = tempDir.resolve("root").apply { mkdirs() }

        val resolved = root.resolveContainedPath("/Documents/reports/report.pdf")

        assertEquals(IOFile(root, "Documents/reports/report.pdf").canonicalFile, resolved)
        assertEquals(IOFile(root, "report.pdf").canonicalFile, root.resolveContainedFile("report.pdf"))
    }

    @Test
    fun `rejects traversal and malformed remote paths`() {
        val root = tempDir.resolve("root").apply { mkdirs() }
        val unsafePaths = listOf(
            "",
            "/",
            "../outside.txt",
            "/../outside.txt",
            "Documents/../../outside.txt",
            "Documents/./report.pdf",
            "Documents//report.pdf",
            "Documents/",
            "..\\outside.txt",
            "Documents\\..\\outside.txt",
            "//server/share/report.pdf",
            "bad\u0000name/report.pdf",
        )

        unsafePaths.forEach { path -> assertNull(root.resolveContainedPath(path), path) }
    }

    @Test
    fun `strict file resolver rejects separators and parent components`() {
        val root = tempDir.resolve("root").apply { mkdirs() }

        listOf("", ".", "..", "../report.pdf", "/report.pdf", "folder/report.pdf", "..\\report.pdf")
            .forEach { name -> assertNull(root.resolveContainedFile(name), name) }
    }

    @Test
    fun `rejects sibling prefix and symlink escapes`() {
        val root = tempDir.resolve("root").apply { mkdirs() }
        val sibling = tempDir.resolve("root-sibling").apply { mkdirs() }
        assertNull(root.resolveContainedPath("../root-sibling/escaped.txt"))

        val linkCreated = runCatching {
            Files.createSymbolicLink(root.toPath().resolve("link"), sibling.toPath())
        }.isSuccess
        assumeTrue(linkCreated, "Symbolic links are not available on this platform")

        assertNull(root.resolveContainedPath("link/escaped.txt"))
    }

    @Test
    fun `rejects a symlinked fixed root`() {
        val storage = tempDir.resolve("storage").apply { mkdirs() }
        val outside = tempDir.resolve("outside").apply { mkdirs() }
        val linkCreated = runCatching {
            Files.createSymbolicLink(storage.toPath().resolve("offline_storage"), outside.toPath())
        }.isSuccess
        assumeTrue(linkCreated, "Symbolic links are not available on this platform")

        assertNull(storage.resolveContainedPath("offline_storage/7/42"))
    }

    @Test
    fun `rejects symlinks even when their targets stay inside root`() {
        val root = tempDir.resolve("root").apply { mkdirs() }
        val targetDirectory = root.resolve("actual").apply { mkdirs() }
        val targetFile = targetDirectory.resolve("report.pdf").apply { writeText("report") }
        val linksCreated = runCatching {
            Files.createSymbolicLink(root.toPath().resolve("alias"), targetDirectory.toPath())
            Files.createSymbolicLink(root.toPath().resolve("alias.pdf"), targetFile.toPath())
        }.isSuccess
        assumeTrue(linksCreated, "Symbolic links are not available on this platform")

        assertNotNull(root.resolveContainedPath("actual/report.pdf"))
        assertNull(root.resolveContainedPath("alias/report.pdf"))
        assertNull(root.resolveContainedFile("alias.pdf"))
    }

    @Test
    fun `unique temp files are created atomically without collisions`() {
        val first = tempDir.createUniqueTempFile()
        val second = tempDir.createUniqueTempFile()

        assertNotEquals(first.canonicalPath, second.canonicalPath)
        assertTrue(first.isFile)
        assertTrue(second.isFile)

        first.writeText("first")
        second.writeText("second")
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
    }

    @Test
    fun `internal cache names are bounded and isolate distinct files`() {
        assertTrue(idPrefixedFileName(42, "report.pdf").matches(Regex("42_[0-9a-f]{64}")))
        assertNotEquals(idPrefixedFileName(42, "first.txt"), idPrefixedFileName(42, "second.txt"))
        assertNotEquals(idPrefixedFileName(42, "a/b"), idPrefixedFileName(42, "ab"))
        assertNotEquals(idPrefixedFileName(42, "same.txt"), idPrefixedFileName(43, "same.txt"))

        val root = tempDir.resolve("root").apply { mkdirs() }
        val cacheName = idPrefixedFileName(42, "../../databases/user_database")
        val resolved = root.resolveContainedPath("7/$cacheName")
        assertEquals(IOFile(root, "7/$cacheName").canonicalFile, resolved)
    }

    @Test
    fun `internal cache paths stay bounded for long display names`() {
        val longName = "Invoice/".repeat(100) + "2026.txt"

        assertTrue(idPrefixedFileName(Int.MIN_VALUE, longName).length <= 76)
        assertTrue(publicShareCachePath(7, "share-a", Int.MIN_VALUE, longName).length <= 141)
    }

    @Test
    fun `public share cache paths are deterministic isolated and contained`() {
        val path = publicShareCachePath(driveId = 7, publicShareUuid = "share-a", fileId = 42, fileName = "report.pdf")

        assertEquals(path, publicShareCachePath(7, "share-a", 42, "report.pdf"))
        assertTrue(path.matches(Regex("[0-9a-f]{64}/42_[0-9a-f]{64}")))
        assertNotEquals(path, publicShareCachePath(8, "share-a", 42, "report.pdf"))
        assertNotEquals(path, publicShareCachePath(7, "share-b", 42, "report.pdf"))
        assertNotEquals(path, publicShareCachePath(7, "share-a", 43, "report.pdf"))
        assertNotEquals(path, publicShareCachePath(7, "share-a", 42, "other.pdf"))
        assertNotEquals(
            publicShareCachePath(7, "share-a", 42, "a/b"),
            publicShareCachePath(7, "share-a", 42, "ab"),
        )

        val maliciousPath = publicShareCachePath(7, "share-a", 42, "../../databases/user_database")
        assertTrue(maliciousPath.matches(Regex("[0-9a-f]{64}/42_[0-9a-f]{64}")))
        val resolved = tempDir.resolveContainedPath(maliciousPath)
        assertNotNull(resolved)
        assertTrue(resolved?.toPath()?.startsWith(tempDir.canonicalFile.toPath()) == true)
    }
}
