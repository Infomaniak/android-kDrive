/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2022-2026 Infomaniak Network SA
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
package com.infomaniak.drive.data.cache

import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.file.FileExternalImport
import io.realm.DynamicRealm
import io.realm.RealmMigration

class FileMigration : RealmMigration {

    internal class OldSchemaVersionException(oldVersion: Long) :
        Exception("File Realm schema version $oldVersion is older than the minimum supported version 10")

    override fun migrate(realm: DynamicRealm, oldVersion: Long, newVersion: Long) {
        if (oldVersion < 10L) throw OldSchemaVersionException(oldVersion)

        var oldVersionTemp = oldVersion

        // DynamicRealm exposes an editable schema
        val schema = realm.schema

        if (oldVersionTemp == 10L) {
            schema[File::class.java.simpleName]?.removeField("isFromActivities")
            schema[File::class.java.simpleName]?.removeField("isFromSearch")
            oldVersionTemp++
        }

        // Migrated to version 12:
        // - Made FileExternalImport.directoryId nullable
        if (oldVersionTemp == 11L) {
            schema[FileExternalImport::class.java.simpleName]
                ?.setNullable(FileExternalImport::directoryId.name, true)
            oldVersionTemp++
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        return javaClass == other?.javaClass
    }

    override fun hashCode(): Int {
        return javaClass.hashCode()
    }

    companion object {
        const val DB_VERSION = 12L // Must be bumped when the schema changes
    }
}
