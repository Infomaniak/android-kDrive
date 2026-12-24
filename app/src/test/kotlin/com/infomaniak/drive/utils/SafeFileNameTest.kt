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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SafeFileNameTest {

    @Test
    fun `keeps simple names untouched`() {
        assertEquals("report.pdf", "report.pdf".toSafeFileName())
        assertEquals("mon fichier.txt", "mon fichier.txt".toSafeFileName())
    }

    @Test
    fun `keeps only the last path segment`() {
        assertEquals("bar.txt", "../../etc/bar.txt".toSafeFileName())
        assertEquals("user_database", "../../databases/user_database".toSafeFileName())
        assertEquals("user_database-wal", "../../databases/./././user_database-wal".toSafeFileName())
        assertEquals("foo", "..\\..\\foo".toSafeFileName())
    }

    @Test
    fun `rejects parent directory components`() {
        assertNull("..".toSafeFileName())
        assertNull(".".toSafeFileName())
        assertNull("foo/..".toSafeFileName())
        assertNull("foo/../..".toSafeFileName())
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
}
