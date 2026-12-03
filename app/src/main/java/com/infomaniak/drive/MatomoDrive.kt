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
package com.infomaniak.drive

import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import com.infomaniak.core.common.extensions.capitalizeFirstChar
import com.infomaniak.core.ksuite.ui.utils.MatomoKSuite
import com.infomaniak.core.matomo.Matomo
import com.infomaniak.core.matomo.Matomo.TrackerAction
import com.infomaniak.drive.data.models.BulkOperationType
import com.infomaniak.drive.data.models.File.SortType
import org.matomo.sdk.Tracker

object MatomoDrive : Matomo {

    override val tracker: Tracker by lazy(::buildTracker)
    override val siteId = 8

    enum class MatomoCategory(val value: String) {
        Account("account"),
        Categories("categories"),
        ColorFolder("colorFolder"),
        Comment("comment"),
        DeepLink("deeplink"),
        DisplayStyle("displayStyle"),
        Drive("drive"),
        Dropbox("dropbox"),
        FavoritesFileAction("favoritesFileAction"),
        FileAction("fileAction"),
        FileList("fileList"),
        FileListFileAction("fileListFileAction"),
        InAppReview("appReview"),
        InAppUpdate("inAppUpdate"),
        MediaPlayer("mediaPlayer"),
        MySharesFileAction("mySharesFileAction"),
        NewElement("newElement"),
        OfflineFileAction("offlineFileAction"),
        PdfActivityAction("pdfActivityAction"),
        PhotoSync("photoSync"),
        PicturesFileAction("picturesFileAction"),
        Preview("preview"),
        PublicShareAction("publicShareAction"),
        RecentChangesFileAction("recentChangesFileAction"),
        Search("search"),
        Settings("settings"),
        ShareAndRights("shareAndRights"),
        SharedWithMeFileAction("sharedWithMeFileAction"),
        Shortcuts("shortcuts"),
        SyncModal("syncModal"),
        Trash("trash"),
        TrashFileAction("trashFileAction"),
        SettingsDataManagement("settingsDataManagement")
    }

    enum class MatomoName(val value: String) {
        Add("add"),
        Assign("assign"),
        Bulk("bulk"),
        BulkSaveToKDrive("bulkSaveToKDrive"),
        BulkSingle("bulkSingle"),
        CancelExternalImport("cancelExternalImport"),
        ChangeLimitStorage("changeLimitStorage"),
        ColorFolder("colorFolder"),
        Configure("configure"),
        ConvertToDropbox("convertToDropbox"),
        ConvertToFolder("convertToFolder"),
        Copy("copy"),
        CreateAccountAd("createAccountAd"),
        CreateCommonFolder("createCommonFolder"),
        CreateDatedFolders("createDatedFolders"),
        CreateDropbox("createDropbox"),
        CreateFolderOnTheFly("createFolderOnTheFly"),
        CreatePrivateFolder("createPrivateFolder"),
        Delete("delete"),
        DeleteAfterImport("deleteAfterImport"),
        DeleteFromTrash("deleteFromTrash"),
        DeleteUser("deleteUser"),
        Disabled("disabled"),
        DiscoverLater("discoverLater"),
        DiscoverNow("discoverNow"),
        Dislike("dislike"),
        Download("download"),
        DownloadAllFiles("downloadAllFiles"),
        DownloadFromLink("downloadFromLink"),
        DropboxQuotaExceeded("dropboxQuotaExceeded"),
        Duration("duration"),
        Edit("edit"),
        EmptyTrash("emptyTrash"),
        Enabled("enabled"),
        ExpirationDateLink("expirationDateLink"),
        Favorite("favorite"),
        Feedback("feedback"),
        FilterCategory("filterCategory"),
        FilterDate("filterDate"),
        FilterFileType("filterFileType"),
        ImportVideos("importVideos"),
        InstallUpdate("installUpdate"),
        Internal("internal"),
        InviteUser("inviteUser"),
        Like("like"),
        LockApp("lockApp"),
        LoggedIn("loggedIn"),
        LongPressDirectAccess("longPressDirectAccess"),
        Move("move"),
        Offline("offline"),
        OpenBookmark("openBookmark"),
        OpenCreationWebview("openCreationWebview"),
        OpenFromUserMenuCard("openFromUserMenuCard"),
        OpenLoginWebview("openLoginWebview"),
        OpenWith("openWith"),
        Pause("pause"),
        Play("play"),
        PresentAlert("alertPresented"),
        PrintPdf("printPdf"),
        ProtectWithPassword("protectWithPassword"),
        PublicShare("publicShare"),
        PublicShareExpired("publicShareExpired"),
        PublicShareLink("publicShareLink"),
        PublicShareWithPassword("publicShareWithPassword"),
        PutInTrash("putInTrash"),
        Remove("remove"),
        RemoveDriveUser("removeDriveUser"),
        Rename("rename"),
        RestoreGivenFolder("restoreGivenFolder"),
        RestoreOriginFolder("restoreOriginFolder"),
        RestrictedShareLink("restrictedShareLink"),
        SaveDropbox("saveDropbox"),
        SaveToKDrive("saveToKDrive"),
        SendFileCopy("sendFileCopy"),
        ShareButton("shareButton"),
        ShareLink("shareLink"),
        ShareLinkExpiryDate("shareLinkExpiryDate"),
        ShareLinkPassword("shareLinkPassword"),
        ShareLinkQuotaExceeded("shareLinkQuotaExceeded"),
        ShowSourceCode("showSourceCode"),
        StopShare("stopShare"),
        Switch("switch"),
        SwitchDoubleTap("switchDoubleTap"),
        SwitchEmailOnFileImport("switchEmailOnFileImport"),
        SwitchExpirationDate("switchExpirationDate"),
        SwitchLimitStorageSpace("switchLimitStorageSpace"),
        SwitchProtectWithPassword("switchProtectWithPassword"),
        SyncAll("syncAll"),
        SyncFromDate("syncFromDate"),
        SyncNew("syncNew"),
        SyncOnlyWifi("syncOnlyWifi"),
        SyncWifiAndData("syncWifiAndData"),
        ToggleFullScreen("toggleFullScreen"),
        TrashStorageLimit("trashStorageLimit"),
        TryAddingFileWithDriveFull("tryAddingFileWithDriveFull"),
        Update("update"),
        UploadFile("uploadFile"),
        ValidatePassword("validatePassword"),
        ViewGrid("viewGrid"),
        ViewList("viewList"),
    }

    //region Track global events
    fun trackEvent(
        category: MatomoCategory,
        name: MatomoName,
        action: TrackerAction = TrackerAction.CLICK,
        value: Float? = null,
    ) {
        trackEvent(category.value, name.value, action, value)
    }
    //endregion

    //region Track specific events
    fun trackAccountEvent(name: MatomoName) {
        trackEvent(MatomoCategory.Account, name)
    }

    fun trackCategoriesEvent(name: MatomoName, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackEvent(MatomoCategory.Categories, name, action, value)
    }

    fun trackFileActionEvent(name: MatomoName, value: Boolean? = null, category: MatomoCategory = MatomoCategory.FileAction) {
        trackEvent(category, name, value = value?.toFloat())
    }

    fun trackPublicShareActionEvent(name: MatomoName, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackEvent(MatomoCategory.PublicShareAction, name, action, value)
    }

    fun trackPdfActivityActionEvent(name: MatomoName, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackEvent(MatomoCategory.PdfActivityAction, name, action, value)
    }

    fun trackShareRightsEvent(name: MatomoName, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackShareRightsEvent(name.value, action, value)
    }

    fun trackShareRightsEvent(name: String, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackEvent(MatomoCategory.ShareAndRights.value, name, action, value)
    }

    fun trackNewElementEvent(name: MatomoName, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackNewElementEvent(name.value, action, value)
    }

    fun trackNewElementEvent(name: String, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackEvent(MatomoCategory.NewElement.value, name, action, value)
    }

    fun trackTrashEvent(name: MatomoName, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackEvent(MatomoCategory.Trash, name, action, value)
    }

    fun trackInAppUpdate(name: MatomoName) {
        trackEvent(MatomoCategory.InAppUpdate, name)
    }

    fun trackInAppReview(name: MatomoName) {
        trackEvent(MatomoCategory.InAppReview, name)
    }

    fun trackDeepLink(name: MatomoName) {
        trackEvent(MatomoCategory.DeepLink, name)
    }

    fun trackMyKSuiteEvent(name: String) {
        trackEvent(MatomoKSuite.CATEGORY_MY_KSUITE, name)
    }

    fun trackMyKSuiteUpgradeBottomSheetEvent(name: String) {
        trackEvent(MatomoKSuite.CATEGORY_MY_KSUITE_UPGRADE_BOTTOM_SHEET, name)
    }

    fun trackKSuiteProBottomSheetEvent(name: String) {
        trackEvent(MatomoKSuite.CATEGORY_KSUITE_PRO_BOTTOM_SHEET, name)
    }

    fun trackDropboxEvent(name: MatomoName, action: TrackerAction = TrackerAction.CLICK, value: Float? = null) {
        trackEvent(MatomoCategory.Dropbox, name, action, value)
    }

    fun trackSearchEvent(name: MatomoName) {
        trackEvent(MatomoCategory.Search, name)
    }

    fun trackCommentEvent(name: MatomoName) {
        trackEvent(MatomoCategory.Comment, name)
    }

    fun trackEventDataManagement(name: MatomoName) {
        trackEvent(MatomoCategory.SettingsDataManagement, name)
    }

    fun trackBulkActionEvent(category: MatomoCategory, action: BulkOperationType, fileCount: Int) {
        trackBulkActionEvent(category, action.toMatomoString(), fileCount)
    }

    // Action suffixes are shared with iOS. A null fileCount means the count is unknown (everything selected).
    fun trackBulkActionEvent(category: MatomoCategory, actionName: String, fileCount: Int?) {
        trackEvent(category.value, bulkEventName(actionName, fileCount), value = fileCount?.toFloat())
    }

    internal fun bulkEventName(actionName: String, fileCount: Int?): String {
        val matomoName = if (fileCount == 1) MatomoName.BulkSingle else MatomoName.Bulk
        return matomoName.value + actionName
    }

    internal fun BulkOperationType.toMatomoString(): String = when (this) {
        BulkOperationType.TRASH -> "Trash"
        BulkOperationType.MOVE -> "Move"
        BulkOperationType.COPY -> "Copy"
        BulkOperationType.COPY_TO_DRIVE -> "CopyToDrive"
        BulkOperationType.COLOR_FOLDER -> "ColorFolder"
        BulkOperationType.MANAGE_CATEGORIES -> "ManageCategories"
        BulkOperationType.ADD_OFFLINE -> "SetOffline"
        BulkOperationType.REMOVE_OFFLINE -> "RemoveOffline"
        BulkOperationType.ADD_FAVORITES -> "AddFavorite"
        BulkOperationType.REMOVE_FAVORITES -> "RemoveFavorite"
        BulkOperationType.RESTORE_IN -> "RestoreIn"
        BulkOperationType.RESTORE_TO_ORIGIN -> "RestoreToOrigin"
        BulkOperationType.DELETE_PERMANENTLY -> "DeletePermanently"
    }

    fun trackMediaPlayerEvent(name: MatomoName, value: Float? = null) {
        trackEvent(MatomoCategory.MediaPlayer, name, value = value)
    }

    fun trackSettingsEvent(name: MatomoName, value: Boolean? = null) {
        trackSettingsEvent(name.value, value = value)
    }

    fun trackSettingsEvent(name: String, value: Boolean? = null) {
        trackEvent(MatomoCategory.Settings.value, name, value = value?.toFloat())
    }

    fun trackPhotoSyncEvent(name: MatomoName, value: Boolean? = null) {
        trackEvent(MatomoCategory.PhotoSync, name, value = value?.toFloat())
    }
    //endregion

    fun SortType.toMatomoName(): String = when (this) {
        SortType.NAME_AZ -> "sortNameAsc"
        SortType.NAME_ZA -> "sortNameDesc"
        SortType.OLDER -> "sortOlder"
        SortType.RECENT -> "sortRecent"
        SortType.SMALLER -> "sortSmaller"
        SortType.BIGGER -> "sortBigger"
        SortType.LEAST_RELEVANT -> "sortLeastRelevant"
        SortType.MOST_RELEVANT -> "sortMostRelevant"
        SortType.OLDER_TRASHED -> "sortOlder"
        SortType.RECENT_TRASHED -> "sortRecent"
        // No shared name for these Android-only criteria, keep the legacy name
        SortType.OLDEST_ADDED,
        SortType.MOST_RECENT_ADDED -> name
    }

    // Locale-independent, same names as iOS (theme + capitalized Theme raw value)
    internal fun themeEventName(nightMode: Int): String = when (nightMode) {
        AppCompatDelegate.MODE_NIGHT_NO -> "themeLight"
        AppCompatDelegate.MODE_NIGHT_YES -> "themeDark"
        else -> "themeSystem"
    }

    //region Track screens
    fun Fragment.trackScreen() {
        trackScreen(path = this::class.java.name, title = this::class.java.simpleName)
    }
    //endregion

    fun shouldOptOut(shouldOptOut: Boolean) {
        tracker.isOptOut = shouldOptOut
    }
}
