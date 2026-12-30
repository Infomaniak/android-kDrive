/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.drive.data.cache

import io.mockk.mockk
import io.realm.DynamicRealm
import io.realm.Realm
import io.realm.RealmConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class FileRealmMigrationTest {

    @Test
    fun `migration rejects schemas older than v10`() {
        val realm = mockk<DynamicRealm>()

        listOf(-1L, 0L, 9L).forEach { oldVersion ->
            assertThrows<FileMigration.OldSchemaVersionException> {
                FileMigration().migrate(realm, oldVersion, FileMigration.DB_VERSION)
            }
        }
    }

    @Test
    fun `old File schema is deleted and reopened`() {
        val configuration = mockk<RealmConfiguration>()
        val realm = mockk<Realm>()
        val events = mutableListOf<String>()
        var openings = 0

        val result = FileController.getRealmInstance(
            configuration = configuration,
            openRealm = {
                events += "open"
                if (openings++ < 2) throw FileMigration.OldSchemaVersionException(9L)
                realm
            },
            deleteRealm = { events += "delete" },
        )

        assertSame(realm, result)
        assertEquals(listOf("open", "open", "delete", "open"), events)
    }

    @Test
    fun `recreated File schema is reopened without deleting it again`() {
        val configuration = mockk<RealmConfiguration>()
        val realm = mockk<Realm>()
        var openings = 0
        var deleted = false

        val result = FileController.getRealmInstance(
            configuration = configuration,
            openRealm = {
                if (openings++ == 0) throw FileMigration.OldSchemaVersionException(9L)
                realm
            },
            deleteRealm = { deleted = true },
        )

        assertSame(realm, result)
        assertEquals(2, openings)
        assertFalse(deleted)
    }

    @Test
    fun `other Realm opening failures do not delete the File schema`() {
        val configuration = mockk<RealmConfiguration>()
        val failure = IllegalStateException("Broken Realm")
        var deleted = false

        val thrown = assertThrows<IllegalStateException> {
            FileController.getRealmInstance(
                configuration = configuration,
                openRealm = { throw failure },
                deleteRealm = { deleted = true },
            )
        }

        assertSame(failure, thrown)
        assertFalse(deleted)
    }
}
