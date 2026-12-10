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
package com.infomaniak.drive.data.cache

import androidx.test.core.app.ApplicationProvider
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UserDrive
import io.realm.Realm
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

class SharedVideoCacheTest {

    private val userDrive = UserDrive(userId = UUID.randomUUID().hashCode(), driveId = 20, sharedWithMe = true)

    @BeforeEach
    fun setUp() {
        Realm.init(ApplicationProvider.getApplicationContext())
    }

    @AfterEach
    fun tearDown() {
        Realm.deleteRealm(FileController.getRealmConfiguration(userDrive))
    }

    @Test
    fun lookupUsesBothFileAndDriveIds() {
        FileController.getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                it.insert(File(uid = "42_10", id = 42, driveId = 10, name = "other.mp4"))
                it.insert(File(uid = "42_20", id = 42, driveId = 20, name = "expected.mp4"))
            }
        }

        assertEquals("expected.mp4", FileController.getFileByUid(42, userDrive)?.name)
        assertNull(FileController.getFileByUid(42, userDrive.copy(driveId = 30)))
    }

    @Test
    fun remoteFileDoesNotInheritOrLinkToAnotherDrivesFiles() = runBlocking {
        FileController.getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                it.insert(File(uid = "7_10", id = 7, driveId = 10, name = "wrong folder"))
                it.insert(File(uid = "7_20", id = 7, driveId = 20, name = "correct folder"))
                it.insert(File(uid = "42_10", id = 42, driveId = 10, path = "/wrong", isOffline = true))
            }
        }

        val remoteFile = File(uid = "42_20", id = 42, driveId = 20, parentId = 7, name = "video.mp4")
        FileController.saveRemoteFileToDb(remoteFile, userDrive, OkHttpClient())

        FileController.getRealmInstance(userDrive).use { realm ->
            val saved = realm.where(File::class.java).equalTo(File::uid.name, "42_20").findFirst()!!
            val correctParent = realm.where(File::class.java).equalTo(File::uid.name, "7_20").findFirst()!!
            val wrongParent = realm.where(File::class.java).equalTo(File::uid.name, "7_10").findFirst()!!
            assertFalse(saved.isOffline)
            assertEquals("", saved.path)
            assertEquals(listOf("42_20"), correctParent.children.map { it.uid })
            assertTrue(wrongParent.children.isEmpty())
        }
    }

    @Test
    fun remoteFileKeepsItsOwnOfflineState() = runBlocking {
        FileController.getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                it.insert(File(uid = "42_10", id = 42, driveId = 10, path = "/wrong"))
                it.insert(File(uid = "42_20", id = 42, driveId = 20, path = "/correct", isOffline = true))
            }
        }

        FileController.saveRemoteFileToDb(File(uid = "42_20", id = 42, driveId = 20), userDrive, OkHttpClient())

        val saved = FileController.getFileByUid(42, userDrive)!!
        assertTrue(saved.isOffline)
        assertEquals("/correct", saved.path)
    }

    @Test
    fun missingParentIsFetchedFromTheCorrectDrive() = runBlocking {
        FileController.getRealmInstance(userDrive).use { realm ->
            realm.executeTransaction {
                it.insert(File(uid = "7_10", id = 7, driveId = 10, name = "wrong folder"))
            }
        }
        val requestedPaths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requestedPaths.add(request.url.encodedPath)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"result":"success","data":{"id":7,"drive_id":20,"parent_id":0,"name":"correct folder"}}""".toResponseBody())
                .build()
        }.build()

        FileController.saveRemoteFileToDb(File(uid = "42_20", id = 42, driveId = 20, parentId = 7), userDrive, client)

        assertEquals(listOf("/3/drive/20/files/7"), requestedPaths)
        FileController.getRealmInstance(userDrive).use { realm ->
            val correctParent = realm.where(File::class.java).equalTo(File::uid.name, "7_20").findFirst()!!
            val wrongParent = realm.where(File::class.java).equalTo(File::uid.name, "7_10").findFirst()!!
            assertEquals(listOf("42_20"), correctParent.children.map { it.uid })
            assertTrue(wrongParent.children.isEmpty())
        }
    }
}
