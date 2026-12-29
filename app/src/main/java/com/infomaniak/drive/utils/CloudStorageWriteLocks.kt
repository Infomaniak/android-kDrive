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

import kotlinx.coroutines.sync.Mutex

internal data class CloudStorageWriteKey(
    val userId: Int,
    val driveId: Int,
    val document: String,
) : Comparable<CloudStorageWriteKey> {
    override fun compareTo(other: CloudStorageWriteKey): Int {
        return compareValuesBy(this, other, { it.userId }, { it.driveId }, { it.document })
    }
}

internal fun cloudStorageWriteKey(userId: Int, driveId: Int, fileId: Int) = CloudStorageWriteKey(
    userId = userId,
    driveId = driveId,
    document = "id:$fileId",
)

internal data class CloudStorageDocument(
    val userId: Int,
    val driveId: Int,
    val fileId: Int?,
    val remoteFolder: Int,
    val fileName: String,
) {
    fun matches(userId: Int, driveId: Int, fileId: Int, remoteFolder: Int, fileName: String): Boolean {
        return this.userId == userId && this.driveId == driveId &&
                (this.fileId == fileId || (this.fileId == null &&
                        this.remoteFolder == remoteFolder && this.fileName == fileName))
    }

    fun writeKey() = CloudStorageWriteKey(
        userId = userId,
        driveId = driveId,
        document = fileId?.let { "id:$it" } ?: "legacy:$remoteFolder:${fileName.length}:$fileName",
    )
}

internal object CloudStorageWriteLocks {
    private data class Entry(val mutex: Mutex = Mutex(), var references: Int = 0)

    private val locks = mutableMapOf<CloudStorageWriteKey, Entry>()

    private fun acquire(key: CloudStorageWriteKey): Entry = synchronized(locks) {
        locks.getOrPut(key) { Entry() }.also { it.references++ }
    }

    private fun release(key: CloudStorageWriteKey, entry: Entry) = synchronized(locks) {
        if (--entry.references == 0) locks.remove(key)
    }

    suspend fun <T> withLock(key: CloudStorageWriteKey, action: suspend () -> T): T {
        return withLocks(setOf(key), action)
    }

    suspend fun <T> withLocks(keys: Set<CloudStorageWriteKey>, action: suspend () -> T): T {
        val sortedKeys = keys.sorted()
        if (sortedKeys.isEmpty()) return action()

        val entries = sortedKeys.map { key -> key to acquire(key) }
        val acquired = mutableListOf<Entry>()
        try {
            entries.forEach { (_, entry) ->
                entry.mutex.lock()
                acquired += entry
            }
            return action()
        } finally {
            acquired.asReversed().forEach { entry -> entry.mutex.unlock() }
            entries.forEach { (key, entry) -> release(key, entry) }
        }
    }
}
