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
package com.infomaniak.drive

import com.infomaniak.core.auth.models.user.User
import com.infomaniak.core.login.ApiToken
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ApprovalPushAccountFilterTest {

    @Test
    fun `approval is accepted for a connected account`() {
        assertTrue(mapOf("user_id" to "42").isForConnectedAccount(listOf(user(7), user(42))))
    }

    @Test
    fun `approval is ignored when the matching account is absent or temporary`() {
        val data = mapOf("user_id" to "42")

        assertFalse(data.isForConnectedAccount(listOf(user(7))))
        assertFalse(data.isForConnectedAccount(listOf(user(7), user(42, isTemporary = true))))
    }

    @Test
    fun `approval is ignored when the account ID is missing or malformed`() {
        val users = listOf(user(42))

        assertFalse(emptyMap<String, String>().isForConnectedAccount(users))
        assertFalse(mapOf("user_id" to "invalid").isForConnectedAccount(users))
    }

    private fun user(userId: Int, isTemporary: Boolean = false): User = mockk {
        every { id } returns userId
        every { apiToken } returns ApiToken(accessToken = "", tokenType = "Bearer", userId = userId, isTemporary = isTemporary)
    }
}
