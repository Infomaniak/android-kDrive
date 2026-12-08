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
package com.infomaniak.drive.ui.fileList.preview.playback

import android.app.Application
import com.infomaniak.core.network.models.ApiResponse
import com.infomaniak.core.network.models.ApiResponseStatus
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.drive.data.api.publicshare.PublicShareApiRepository
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UserDrive
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackViewModelTest {

    private val userDrive = UserDrive(userId = 12, driveId = 20, sharedWithMe = true)
    private lateinit var viewModel: PlaybackViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(FileController, PublicShareApiRepository, SentryLog)
        viewModel = PlaybackViewModel(mockk<Application>())
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    @Test
    fun `shared video is loaded from the specified drive cache`() = runTest {
        val file = mockk<File>()
        every { FileController.getFileByUid(42, userDrive) } returns file

        assertSame(file, loadFile())
        verify(exactly = 1) { FileController.getFileByUid(42, userDrive) }
        verify(exactly = 0) { FileController.getFileByUidOrId(any(), any()) }
    }

    @Test
    fun `public share continues to use the public API`() = runTest {
        val file = File()
        coEvery { PublicShareApiRepository.getPublicShareRootFile(20, "share", 42, "token") } returns
                ApiResponse(result = ApiResponseStatus.SUCCESS, data = file)

        assertSame(file, loadFile(publicShareUuid = "share", publicShareAuthToken = "token"))
        assertEquals("share", file.publicShareUuid)
        assertEquals("token", file.publicShareAuthToken)
        verify(exactly = 0) { FileController.getFileByUid(any(), any()) }
    }

    private suspend fun loadFile(
        publicShareUuid: String? = null,
        publicShareAuthToken: String? = null,
    ): File? {
        val result = CompletableDeferred<File?>()
        viewModel.loadFile(42, userDrive, publicShareUuid, publicShareAuthToken) { result.complete(it) }
        return result.await()
    }
}
