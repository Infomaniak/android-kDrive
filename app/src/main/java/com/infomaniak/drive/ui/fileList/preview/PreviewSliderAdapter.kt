/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2022-2025 Infomaniak Network SA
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
package com.infomaniak.drive.ui.fileList.preview

import androidx.annotation.OptIn
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.infomaniak.drive.data.models.ExtensionType
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.ui.fileList.preview.playback.PreviewAudioFragment

class PreviewSliderAdapter(
    manager: FragmentManager,
    lifecycle: Lifecycle,
    private val userDrive: UserDrive,
    private val isPublicShared: Boolean = false,
) : FragmentStateAdapter(manager, lifecycle) {

    private var files = ArrayList<File>()
    private var filePagesIds: ArrayList<Long> = ArrayList()
    private val pendingPages = mutableSetOf<Pair<Int, Int>>()

    override fun getItemCount() = files.size

    @OptIn(UnstableApi::class)
    override fun createFragment(position: Int): Fragment {
        val file = getFile(position)
        if (isPending(file)) return Fragment()
        val args = PreviewFragmentArgs(
            fileId = file.id,
            userDrive = if (isPublicShared) userDrive else userDrive.copy(driveId = file.driveId),
            isPublicShared = isPublicShared,
        ).toBundle()

        return when (file.getFileType()) {
            ExtensionType.IMAGE -> PreviewPictureFragment()
            ExtensionType.VIDEO -> PreviewVideoFragment()
            ExtensionType.AUDIO -> PreviewAudioFragment()
            ExtensionType.PDF -> PreviewPDFFragment()
            else -> if (file.isOnlyOfficePreview()) PreviewPDFFragment() else PreviewOtherFragment()
        }.apply { arguments = args }
    }

    fun setFiles(files: ArrayList<File>, pending: Set<Pair<Int, Int>>) {
        pendingPages.clear()
        pendingPages.addAll(pending)
        this.files = files.filter { !it.isFolder() } as ArrayList<File>
        this.filePagesIds = this.files.map { it.previewItemId() } as ArrayList
    }

    fun getPosition(file: File): Int = files.indexOfFirst { it.id == file.id && it.driveId == file.driveId }

    fun getFile(position: Int): File = files[position]

    fun isPending(file: File): Boolean = (file.id to file.driveId) in pendingPages

    fun resolveFile(file: File) {
        val index = getPosition(file)
        if (index < 0 || !isPending(files[index])) return
        pendingPages.remove(file.id to file.driveId)
        files[index] = file
        filePagesIds[index] = getItemId(index)
        notifyItemChanged(index)
    }

    fun updateFile(fileId: Int, driveId: Int, transaction: (file: File) -> Unit) {
        val filePosition = files.indexOfFirst { it.id == fileId && it.driveId == driveId }
        if (filePosition >= 0) transaction(files[filePosition])
    }

    fun addFile(file: File) {
        files.add(file)
        filePagesIds.add(file.previewItemId())
        notifyItemInserted(files.lastIndex)
    }

    fun deleteFile(file: File): Boolean {
        val index = getPosition(file)
        if (index >= 0) {
            filePagesIds.removeAt(index)
            val removed = files.removeAt(index)
            pendingPages.remove(removed.id to removed.driveId)
            notifyItemRemoved(index)
        }
        return files.isEmpty()
    }

    override fun getItemId(position: Int): Long = files[position].previewItemId()

    override fun containsItem(itemId: Long): Boolean = filePagesIds.contains(itemId)

    private fun File.previewItemId(): Long =
        // Use a different stable ID so the pager replaces the placeholder with the typed fragment.
        previewItemId(id, driveId).let { if (isPending(this)) it.inv() else it }
}
