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
import com.infomaniak.core.twofactorauth.back.notifications.TwoFactorAuthNotifications
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DriveMessagingRoutingTest {

    private val forwarded = mutableListOf<Map<String, String>>()
    private val lookedUpUserIds = mutableListOf<Int>()

    @Test
    fun `approval is forwarded for a connected account`() = runTest {
        val data = approvalData(userId = "42")

        val routing = route(data, users = mapOf(42 to user(42)))

        assertEquals(PushRouting.ApprovalForwarded, routing)
        assertEquals(listOf(data), forwarded)
        assertEquals(listOf(42), lookedUpUserIds)
    }

    @Test
    fun `approval is ignored when the account is missing`() = runTest {
        val routing = route(approvalData(userId = "42"), users = emptyMap())

        assertEquals(PushRouting.ApprovalIgnored, routing)
        assertEquals(emptyList<Map<String, String>>(), forwarded)
    }

    @Test
    fun `approval is ignored when the account token is temporary`() = runTest {
        val routing = route(approvalData(userId = "42"), users = mapOf(42 to user(42, isTemporary = true)))

        assertEquals(PushRouting.ApprovalIgnored, routing)
        assertEquals(emptyList<Map<String, String>>(), forwarded)
    }

    @Test
    fun `malformed or missing account IDs are ignored without a lookup`() = runTest {
        val users = mapOf(42 to user(42))

        assertEquals(PushRouting.ApprovalIgnored, route(approvalData(userId = "invalid"), users))
        assertEquals(PushRouting.ApprovalIgnored, route(mapOf("type" to TwoFactorAuthNotifications.TYPE), users))
        assertEquals(emptyList<Int>(), lookedUpUserIds)
        assertEquals(emptyList<Map<String, String>>(), forwarded)
    }

    @Test
    fun `other push types are not forwarded`() = runTest {
        val routing = route(mapOf("type" to "other", "user_id" to "42"), users = mapOf(42 to user(42)))

        assertEquals(PushRouting.UnexpectedType, routing)
        assertEquals(emptyList<Int>(), lookedUpUserIds)
        assertEquals(emptyList<Map<String, String>>(), forwarded)
    }

    private suspend fun route(data: Map<String, String>, users: Map<Int, User>): PushRouting {
        return routePushData(
            data = data,
            getUserById = { userId -> lookedUpUserIds += userId; users[userId] },
            onApprovalChallengePushed = { forwarded += it },
        )
    }

    private fun approvalData(userId: String) = mapOf("type" to TwoFactorAuthNotifications.TYPE, "user_id" to userId)

    private fun user(userId: Int, isTemporary: Boolean = false): User = mockk {
        every { id } returns userId
        every { apiToken } returns ApiToken(accessToken = "", tokenType = "Bearer", userId = userId, isTemporary = isTemporary)
    }
}
