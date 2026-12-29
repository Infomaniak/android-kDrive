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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class CloudStorageWriteLocksTest {

    @Test
    fun `same document critical sections are serialized`() = runBlocking {
        val key = cloudStorageWriteKey(userId = 7, driveId = 42, fileId = 100)
        val active = AtomicInteger()
        val maxActive = AtomicInteger()

        coroutineScope {
            repeat(10) {
                launch(Dispatchers.Default) {
                    CloudStorageWriteLocks.withLock(key) {
                        val current = active.incrementAndGet()
                        maxActive.accumulateAndGet(current) { first, second -> maxOf(first, second) }
                        delay(10)
                        active.decrementAndGet()
                    }
                }
            }
        }

        assertEquals(1, maxActive.get())
    }

    @Test
    fun `different documents can make progress concurrently`() = runBlocking {
        val bothInside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val keys = listOf(
            cloudStorageWriteKey(userId = 7, driveId = 42, fileId = 100),
            cloudStorageWriteKey(userId = 7, driveId = 42, fileId = 101),
        )

        coroutineScope {
            val jobs = keys.map { key ->
                launch(Dispatchers.Default) {
                    CloudStorageWriteLocks.withLock(key) {
                        if (active.incrementAndGet() == 2) bothInside.complete(Unit)
                        release.await()
                        active.decrementAndGet()
                    }
                }
            }
            withTimeout(5_000) { bothInside.await() }
            release.complete(Unit)
            jobs.joinAll()
        }
    }

    @Test
    fun `overlapping key sets are acquired in a consistent order`() = runBlocking {
        val first = cloudStorageWriteKey(userId = 7, driveId = 42, fileId = 100)
        val second = cloudStorageWriteKey(userId = 7, driveId = 42, fileId = 101)

        withTimeout(5_000) {
            coroutineScope {
                listOf(setOf(first, second), setOf(second, first)).map { keys ->
                    launch(Dispatchers.Default) {
                        CloudStorageWriteLocks.withLocks(keys) { delay(20) }
                    }
                }.joinAll()
            }
        }
    }
}
