/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.ui.fileList.preview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class PreviewListStoreTest {
    @Test
    fun `large lists retain their order and composite identities`() {
        val keys = List(150_000) { (it % 1000) to (it / 1000) }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { PreviewListStore.writeKeys(it, keys) }

        assertEquals(keys, PreviewListStore.readKeys(DataInputStream(ByteArrayInputStream(bytes.toByteArray()))))
    }

    @Test
    fun `truncated lists fail instead of returning partial results`() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeInt(1) }

        assertThrows(IllegalArgumentException::class.java) {
            PreviewListStore.readKeys(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        }

        @Test
        fun `cleanup removes expired snapshots and orphaned sidecars without deleting recent writes`(@TempDir directory: File) {
            val now = System.currentTimeMillis()
            val expiredAt = now - TimeUnit.DAYS.toMillis(31)
            val expired = File(directory, UUID.randomUUID().toString()).apply { writeText(""); setLastModified(expiredAt) }
            val orphan = File(directory, "${UUID.randomUUID()}.new").apply { writeText(""); setLastModified(expiredAt) }
            val activeToken = UUID.randomUUID().toString()
            val recent = File(directory, "$activeToken.new").apply { writeText(""); setLastModified(now) }
            val backup = File(directory, "$activeToken.bak").apply { writeText(""); setLastModified(expiredAt) }

            PreviewListStore(directory).deleteExpired(now)

            assertFalse(expired.exists())
            assertFalse(orphan.exists())
            assertTrue(recent.exists())
            assertTrue(backup.exists())
        }
    }
}
