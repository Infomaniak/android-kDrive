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
package com.infomaniak.drive.extensions

import androidx.core.os.LocaleListCompat
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class AppCompatActivityExtensionsTest {

    @Test
    fun `a later supported locale matches regardless of region`() {
        assertTrue(systemLocales(Locale.JAPAN, Locale.CANADA_FRENCH).hasSupportedLanguage())
    }

    @Test
    fun `unsupported and empty lists do not match or read beyond their bounds`() {
        assertFalse(systemLocales(Locale.JAPAN, Locale.KOREA).hasSupportedLanguage())
        assertFalse(systemLocales().hasSupportedLanguage())
    }

    private fun systemLocales(vararg locales: Locale): LocaleListCompat = mockk {
        every { size() } returns locales.size
        every { this@mockk[any()] } answers { locales[firstArg<Int>()] }
    }
}
