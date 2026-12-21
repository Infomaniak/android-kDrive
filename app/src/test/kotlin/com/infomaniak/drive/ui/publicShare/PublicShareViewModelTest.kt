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
package com.infomaniak.drive.ui.publicShare

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.SavedStateHandle
import com.infomaniak.core.network.models.ApiResponse
import com.infomaniak.core.network.models.ApiResponseStatus
import com.infomaniak.drive.MainApplication
import com.infomaniak.drive.data.api.CursorApiResponse
import com.infomaniak.drive.data.api.publicshare.PublicShareApiRepository
import com.infomaniak.drive.data.api.publicshare.PublicShareToken
import com.infomaniak.drive.data.models.ArchiveUUID
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.ShareLink
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PublicShareViewModelTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        mockkObject(PublicShareApiRepository)
        coEvery { PublicShareApiRepository.submitPublicSharePassword(20, "share", "password") } returns
                ApiResponse(result = ApiResponseStatus.SUCCESS, data = PublicShareToken("auth-token"))
        coEvery { PublicShareApiRepository.getPublicShareInfo(20, "share", "auth-token") } returns
                ApiResponse(result = ApiResponseStatus.SUCCESS, data = ShareLink())
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `accepted token is forwarded to share info root and paginated preview files`() = runTest {
        val state = shareState()
        val viewModel = viewModel(state)
        val root = File(id = 42)
        val child = File(id = 43)
        coEvery { PublicShareApiRepository.getPublicShareRootFile(20, "share", 42, "auth-token") } returns
                ApiResponse(result = ApiResponseStatus.SUCCESS, data = root)
        coEvery {
            PublicShareApiRepository.getPublicShareChildrenFiles(20, "share", 42, File.SortType.NAME_AZ, null, "auth-token")
        } returns CursorApiResponse(
            result = ApiResponseStatus.SUCCESS, data = listOf(child), hasMore = true, cursor = "next",
        )
        coEvery {
            PublicShareApiRepository.getPublicShareChildrenFiles(20, "share", 42, File.SortType.NAME_AZ, "next", "auth-token")
        } returns CursorApiResponse(result = ApiResponseStatus.SUCCESS, data = emptyList(), hasMore = false)

        viewModel.submitPublicSharePassword("password").join()
        viewModel.initPublicShare().join()
        viewModel.rootFileId = 42
        viewModel.downloadPublicShareFiles(42, File.SortType.NAME_AZ, false)
        assertEquals("auth-token", viewModel.rootSharedFile.value?.publicShareAuthToken)
        assertEquals(listOf(child), viewModel.getPreviewFolderFiles(42, File.SortType.NAME_AZ))
        assertEquals("auth-token", child.publicShareAuthToken)
        coVerify(exactly = 1) { PublicShareApiRepository.getPublicShareInfo(20, "share", "auth-token") }
        coVerify(exactly = 1) { PublicShareApiRepository.getPublicShareRootFile(20, "share", 42, "auth-token") }
        coVerify(exactly = 1) {
            PublicShareApiRepository.getPublicShareChildrenFiles(20, "share", 42, File.SortType.NAME_AZ, "next", "auth-token")
        }
    }

    @Test
    fun `restored authentication retains token but cannot authenticate another share or drive`() = runTest {
        val state = shareState()
        assertFalse(viewModel(state).hasBeenAuthenticated)
        viewModel(state).submitPublicSharePassword("password").join()
        val restoredState = SavedStateHandle(state.keys().associateWith { state.get<Any?>(it) })
        val restored = viewModel(restoredState)

        assertTrue(restored.hasBeenAuthenticated)
        assertEquals("auth-token", restored.publicShareAuthToken)
        restored.initPublicShare().join()
        coVerify(exactly = 1) { PublicShareApiRepository.getPublicShareInfo(20, "share", "auth-token") }

        restoredState["publicShareUuid"] = "other-share"
        assertFalse(restored.hasBeenAuthenticated)
        assertNull(restored.publicShareAuthToken)
        restoredState["publicShareUuid"] = "share"
        restoredState["driveId"] = 21
        assertFalse(restored.hasBeenAuthenticated)
        assertNull(restored.publicShareAuthToken)
    }

    @Test
    fun `accepted token is forwarded to archive and import requests`() = runTest {
        val viewModel = viewModel(shareState())
        val archiveBody = ArchiveUUID.ArchiveBody(intArrayOf(42))
        coEvery { PublicShareApiRepository.buildPublicShareArchive(20, "share", archiveBody, "auth-token") } returns
                ApiResponse(result = ApiResponseStatus.SUCCESS, data = ArchiveUUID("archive"))
        coEvery {
            PublicShareApiRepository.importPublicShareFiles(
                20, "share", 12, 30, 40, listOf(42), emptyList(), authToken = "auth-token",
            )
        } returns ApiResponse(result = ApiResponseStatus.SUCCESS, data = emptyList())

        viewModel.submitPublicSharePassword("password").join()
        viewModel.buildArchive(archiveBody).join()
        viewModel.importFilesToDrive(12, 30, 40, listOf(42), emptyList()).join()

        coVerify(exactly = 1) { PublicShareApiRepository.buildPublicShareArchive(20, "share", archiveBody, "auth-token") }
        coVerify(exactly = 1) {
            PublicShareApiRepository.importPublicShareFiles(
                20, "share", 12, 30, 40, listOf(42), emptyList(), authToken = "auth-token",
            )
        }
    }

    private fun shareState() = SavedStateHandle(mapOf("driveId" to 20, "publicShareUuid" to "share"))

    private fun viewModel(state: SavedStateHandle) = PublicShareViewModel(mockk<MainApplication>(), state)
}
