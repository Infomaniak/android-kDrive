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
package com.infomaniak.drive.documentprovider

import android.content.Context
import android.content.pm.ProviderInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.infomaniak.drive.data.cache.DriveInfosController
import com.infomaniak.drive.data.cache.FileController
import com.infomaniak.drive.data.cache.FolderFilesProvider
import com.infomaniak.drive.data.documentprovider.CloudStorageProvider
import com.infomaniak.drive.data.models.File
import com.infomaniak.drive.data.models.UserDrive
import com.infomaniak.drive.utils.AccountUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import java.io.File as IoFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Reproduction harness for Infomaniak/android-kDrive#2162.
 *
 * Acts exactly like Cryptomator's LocalStorageAccessFrameworkImpl:
 * - tree URI rooted on a folder,
 * - projection WITHOUT Document.COLUMN_FLAGS,
 * - sortOrder = null,
 * - ONE-SHOT cursor read (no ContentObserver, no requery, no EXTRA_LOADING check).
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class SafReproTest {

    companion object {

        private const val TAG = "SAFRepro"
        const val AUTHORITY = "com.infomaniak.drive.documents"

        /** The exact projection used by cryptomator/android LocalStorageAccessFrameworkImpl (no FLAGS). */
        val CRYPTOMATOR_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        )

        val FULL_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        private const val PARENT_NAME = "SAFReproParent"
        private const val VAULT_NAME = "Vault"
        private const val LEVEL1_NAME = "Level1"
        private const val LEVEL2_NAME = "Level2"
        private const val BIG_NAME = "SAFReproBig"
        private const val BIG_ENTRIES = 60

        private val context: Context = ApplicationProvider.getApplicationContext()
        private val resolver get() = context.contentResolver

        private val reportFile: IoFile by lazy {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            IoFile(dir, "saf_repro_report.txt")
        }

        /** Cached bootstrap; null when no account is connected on the device. */
        private var safSetup: SafSetup? = null
        private var bootstrapTried = false

        @BeforeAll
        @JvmStatic
        fun setupClass() {
            reportLine("===== SafRepro session start =====")
        }

        fun reportLine(line: String) {
            Log.i(TAG, line)
            println("$TAG: $line")
            try {
                reportFile.appendText("$line\n")
            } catch (ignored: Exception) {
            }
        }

        /** @return null when no account is connected (tests then abort with a clear reason). */
        fun obtainSetup(): SafSetup? {
            if (!bootstrapTried) {
                bootstrapTried = true
                safSetup = try {
                    SafSetup.create(context)
                } catch (e: Exception) {
                    reportLine("BOOTSTRAP FAILED: ${e::class.java.simpleName}: ${e.message}")
                    null
                }
                if (safSetup == null) reportLine("NO_ACCOUNT: tests requiring a connected account will be skipped")
            }
            return safSetup
        }

        fun childrenUri(treeRootDocId: String, parentDocId: String): Uri {
            val treeUri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, treeRootDocId)
            return DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        }

        /**
         * Cryptomator-style ONE-SHOT query: read the cursor once, immediately, no observer, no requery.
         */
        fun queryOnce(uri: Uri, projection: Array<String>, label: String, sort: String? = null): QueryResult {
            val t0 = SystemClock.elapsedRealtime()
            return try {
                resolver.query(uri, projection, null, null, sort)?.use { cursor ->
                    val extras: Bundle? = cursor.extras
                    val loading = extras?.containsKey(DocumentsContract.EXTRA_LOADING) == true &&
                            extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)
                    val error = extras?.getString(DocumentsContract.EXTRA_ERROR)
                    val names = ArrayList<String>()
                    val ids = ArrayList<String>()
                    while (cursor.moveToNext()) {
                        names.add(cursor.getString(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)) ?: "?")
                        ids.add(cursor.getString(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)) ?: "?")
                    }
                    val result = QueryResult(
                        count = names.size,
                        loading = loading,
                        names = names,
                        ids = ids,
                        notificationUri = cursor.notificationUri,
                        error = error,
                        elapsedMs = SystemClock.elapsedRealtime() - t0,
                        columnNames = cursor.columnNames.toList(),
                    )
                    reportLine(
                        "[$label] ONE-SHOT uri=$uri count=${result.count} loading=$loading error=$error " +
                                "elapsed=${result.elapsedMs}ms notificationUri=${result.notificationUri}"
                    )
                    if (names.isNotEmpty()) {
                        reportLine("[$label] rows: ${names.take(15)}${if (names.size > 15) "...(${names.size} total)" else ""}")
                    }
                    result
                } ?: QueryResult(-1, null, emptyList(), emptyList(), null, "null cursor", SystemClock.elapsedRealtime() - t0).also {
                    reportLine("[$label] ONE-SHOT uri=$uri returned NULL cursor")
                }
            } catch (e: Exception) {
                reportLine("[$label] ONE-SHOT uri=$uri THREW ${e::class.java.name}: ${e.message}")
                e.stackTrace.take(14).forEach { reportLine("[$label]   at $it") }
                QueryResult(-1, null, emptyList(), emptyList(), null, "${e::class.java.name}: ${e.message}", SystemClock.elapsedRealtime() - t0)
            }
        }

        /**
         * Poll-based complete listing: repeated requeries until the row count is stable and loading is false.
         * Each requery goes through the provider's restore path, which reflects the current slot content.
         */
        fun listUntilComplete(uri: Uri, projection: Array<String>, label: String, timeoutMs: Long = 45_000): QueryResult {
            var lastCount = -2
            var last: QueryResult? = null
            val t0 = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - t0 < timeoutMs) {
                val current = queryOnce(uri, projection, "$label/poll")
                last = current
                if (current.loading != true && current.count == lastCount && current.count >= 0) {
                    reportLine("[$label] stable after ${SystemClock.elapsedRealtime() - t0}ms with ${current.count} rows")
                    return current
                }
                lastCount = current.count
                Thread.sleep(1000)
            }
            reportLine("[$label] TIMEOUT after ${timeoutMs}ms, last count=${last?.count}")
            return last ?: queryOnce(uri, projection, "$label/last")
        }

        /**
         * Observer-driven requery: exactly what a well-behaved SAF client does (register on the cursor's
         * notificationUri, requery on each notifyChange). Returns one QueryResult per requery.
         */
        fun requeryOnNotify(
            uri: Uri,
            projection: Array<String>,
            label: String,
            maxNotifications: Int = 3,
            timeoutPerNotifyMs: Long = 25_000,
        ): List<QueryResult> {
            val first = queryOnce(uri, projection, "$label/first")
            val results = mutableListOf(first)
            val observeUri = first.notificationUri ?: uri
            reportLine("[$label] observing $observeUri")
            var latch = CountDownLatch(1)
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    latch.countDown()
                }
            }
            resolver.registerContentObserver(observeUri, true, observer)
            try {
                var n = 0
                while (n < maxNotifications) {
                    if (!latch.await(timeoutPerNotifyMs, TimeUnit.MILLISECONDS)) {
                        reportLine("[$label] no notify within ${timeoutPerNotifyMs}ms (job may be done, cancelled or no rows)")
                        break
                    }
                    latch = CountDownLatch(1)
                    n++
                    results += queryOnce(uri, projection, "$label/requery#$n")
                }
            } finally {
                resolver.unregisterContentObserver(observer)
            }
            return results
        }

        private fun setChromeOsField(provider: CloudStorageProvider, value: Boolean) {
            val field = CloudStorageProvider::class.java.getDeclaredField("isChromeOs")
            field.isAccessible = true
            field.setBoolean(provider, value)
        }

        /** Direct in-process queryChildDocuments call on [provider], like a same-process SAF client. */
        fun queryChildDocumentsInProcess(provider: CloudStorageProvider, parentDocumentId: String, label: String): QueryResult {
            val t0 = SystemClock.elapsedRealtime()
            return try {
                provider.queryChildDocuments(parentDocumentId, FULL_PROJECTION, /* sortOrder */ null as String?).use { cursor ->
                    val extras: Bundle? = cursor.extras
                    val loading = extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) ?: false
                    val error = extras?.getString(DocumentsContract.EXTRA_ERROR)
                    val names = ArrayList<String>()
                    while (cursor.moveToNext()) {
                        names.add(cursor.getString(cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)) ?: "?")
                    }
                    QueryResult(
                        count = names.size,
                        loading = loading,
                        names = names,
                        ids = emptyList(),
                        notificationUri = cursor.notificationUri,
                        error = error,
                        elapsedMs = SystemClock.elapsedRealtime() - t0,
                        columnNames = cursor.columnNames.toList(),
                    )
                }
            } catch (e: Exception) {
                reportLine("[$label] in-process queryChildDocuments THREW ${e::class.java.name}: ${e.message}")
                QueryResult(-1, null, emptyList(), emptyList(), null, "${e::class.java.name}: ${e.message}", SystemClock.elapsedRealtime() - t0)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 010: smoke test, works without any account
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(10)
    @DisplayName("010 - roots smoke test (provider alive, lists connected users)")
    fun rootsSmokeTest() {
        val rootsUri = DocumentsContract.buildRootsUri(AUTHORITY)
        val result = queryOnce(rootsUri, FULL_PROJECTION, "ROOTS")
        reportLine("ROOTS users count=${result.count}")
    }

    // ---------------------------------------------------------------------------------------------
    // 095: fresh listing with a custom projection must expose exactly the requested columns
    // (the fresh path used to return the canonical default-projection slot cursor).
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(95)
    @DisplayName("095 - fresh listing with custom projection: requested columns in requested order")
    fun freshListingCustomProjection() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        val uri = childrenUri(setup.parentDocId, setup.level1DocId)
        val customProjection = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        )

        val fresh = queryOnce(uri, customProjection, "95/fresh")
        reportLine("95 fresh columns=${fresh.columnNames} count=${fresh.count} loading=${fresh.loading}")
        Thread.sleep(1500)
        val requery = queryOnce(uri, customProjection, "95/requery")
        reportLine("95 requery columns=${requery.columnNames} count=${requery.count} loading=${requery.loading}")

        assertTrue(fresh.columnNames == customProjection.toList(), "fresh columns=${fresh.columnNames}")
        assertTrue(requery.columnNames == customProjection.toList(), "requery columns=${requery.columnNames}")
        assertTrue(fresh.count >= 0, "fresh failed: ${fresh.error}")
        assertTrue(requery.count == fresh.count, "fresh=${fresh.count} requery=${requery.count}")
        reportLine("95 RESULT fresh=${fresh.count}rows requery=${requery.count}rows columnsOK=true")
    }

    // ---------------------------------------------------------------------------------------------
    // 100: scenario (a) tree rooted on Parent, Cryptomator one-shot behavior
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(100)
    @DisplayName("100 - (a1) one-shot listing Parent then Vault then Level1, tree rooted on Parent")
    fun a1_oneShotTreeOnParent() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        val treeRoot = setup.parentDocId

        // Step 1: list Parent (one-shot, Cryptomator projection)
        val parent = queryOnce(childrenUri(treeRoot, setup.parentDocId), CRYPTOMATOR_PROJECTION, "A1/Parent")

        // Step 2: immediately list Vault (one-shot) - cancels the Parent job in the single-slot cache
        val vault = queryOnce(childrenUri(treeRoot, setup.vaultDocId), CRYPTOMATOR_PROJECTION, "A1/Vault")

        // Step 3: immediately list a folder BELOW Vault (one-shot)
        val level1 = queryOnce(childrenUri(treeRoot, setup.level1DocId), CRYPTOMATOR_PROJECTION, "A1/Level1")

        // Step 4: what a patient client would eventually get for Vault (notify-driven requeries)
        val vaultRequeries = requeryOnNotify(
            childrenUri(treeRoot, setup.vaultDocId),
            FULL_PROJECTION,
            "A1/Vault-requery",
            maxNotifications = 2,
        )

        reportLine(
            "A1 RESULT parentCount=${parent.count} parentLoading=${parent.loading} " +
                    "vaultCount=${vault.count} vaultLoading=${vault.loading} " +
                    "level1Count=${level1.count} level1Loading=${level1.loading}"
        )
        reportLine("A1 Vault requery sequence: " + vaultRequeries.joinToString { "${it.count}rows/loading=${it.loading}" })
    }

    @Test
    @Order(101)
    @DisplayName("101 - (a2) one-shot listing with tree rooted on Vault (deep levels)")
    fun a2_oneShotTreeOnVault() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        val treeRoot = setup.vaultDocId

        val vault = queryOnce(childrenUri(treeRoot, setup.vaultDocId), CRYPTOMATOR_PROJECTION, "A2/Vault")
        val level1 = queryOnce(childrenUri(treeRoot, setup.level1DocId), CRYPTOMATOR_PROJECTION, "A2/Level1")
        val level2 = queryOnce(childrenUri(treeRoot, setup.level2DocId), CRYPTOMATOR_PROJECTION, "A2/Level2")

        // Measure first-listing network latency for a full load of Vault
        val vaultComplete = listUntilComplete(childrenUri(treeRoot, setup.vaultDocId), FULL_PROJECTION, "A2/Vault-full")

        reportLine(
            "A2 RESULT vaultCount=${vault.count} vaultLoading=${vault.loading} " +
                    "level1Count=${level1.count} level1Loading=${level1.loading} " +
                    "level2Count=${level2.count} level2Loading=${level2.loading} " +
                    "vaultCompleteCount=${vaultComplete.count} (tree ON Vault)"
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 110: scenario (b) relist the same folder twice
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(110)
    @DisplayName("110 - (b) relist the same folder twice (second read hits restore path)")
    fun b_relistSameFolderTwice() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        val treeRoot = setup.parentDocId
        val uri = childrenUri(treeRoot, setup.level1DocId)

        val first = queryOnce(uri, FULL_PROJECTION, "B/first")
        Thread.sleep(500)
        val second = queryOnce(uri, FULL_PROJECTION, "B/second")

        reportLine(
            "B RESULT first=${first.count}rows/loading=${first.loading} " +
                    "second=${second.count}rows/loading=${second.loading} (restore path expected on second)"
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 120: scenario (c) requery during loading
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(120)
    @DisplayName("120 - (c) requery right after each notifyChange while the job is still loading")
    fun c_requeryDuringLoading() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        val treeRoot = setup.parentDocId

        val results = requeryOnNotify(
            childrenUri(treeRoot, setup.parentDocId),
            FULL_PROJECTION,
            "C/Parent",
            maxNotifications = 3,
        )

        reportLine("C RESULT sequence: " + results.joinToString { "${it.count}rows/loading=${it.loading}" })
        val withFalse = results.filter { it.loading == false }
        val prematureFalse = withFalse.any { partial -> results.any { it.count > partial.count } }
        reportLine("C premature EXTRA_LOADING=false with partial rows: $prematureFalse")
    }

    // ---------------------------------------------------------------------------------------------
    // 130: scenario (d) folder with more than 50 entries
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(130)
    @DisplayName("130 - (d) folder with more than 50 entries (paging)")
    fun d_folderWithMoreThan50Entries() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        // The biggest existing folder may not be under the drive root: root the tree on the
        // folder itself (same as A2) so enforceTree passes.
        val treeRoot = setup.bigDocId

        val results = requeryOnNotify(
            childrenUri(treeRoot, setup.bigDocId),
            FULL_PROJECTION,
            "D/Big",
            maxNotifications = 4,
            timeoutPerNotifyMs = 40_000,
        )
        reportLine("D RESULT sequence: " + results.joinToString { "${it.count}rows/loading=${it.loading}" })

        val complete = listUntilComplete(childrenUri(treeRoot, setup.bigDocId), FULL_PROJECTION, "D/Big-full", timeoutMs = 60_000)
        reportLine("D full poll result=${complete.count}rows (expected >= $BIG_ENTRIES)")
    }

    // ---------------------------------------------------------------------------------------------
    // 140: scenario (e) list a second folder while the first is still loading (slot concurrency)
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(140)
    @DisplayName("140 - (e) concurrent listing: second folder replaces the slot during first job")
    fun e_concurrentSecondListDuringLoading() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        // Root each tree on the queried folder itself (biggest folder may not be under the drive root).
        val bigTreeRoot = setup.bigDocId
        val parentTreeRoot = setup.parentDocId

        val big = queryOnce(childrenUri(bigTreeRoot, setup.bigDocId), FULL_PROJECTION, "E/Big-first")
        Thread.sleep(150)
        val parent = queryOnce(childrenUri(parentTreeRoot, setup.parentDocId), FULL_PROJECTION, "E/Parent-second")
        Thread.sleep(3000)

        // Requery Big: its uri no longer matches the slot -> should trigger a brand new job (0 rows + loading)
        val bigRequery = queryOnce(childrenUri(bigTreeRoot, setup.bigDocId), FULL_PROJECTION, "E/Big-requery-after-slot-loss")
        val bigComplete = listUntilComplete(childrenUri(bigTreeRoot, setup.bigDocId), FULL_PROJECTION, "E/Big-final", timeoutMs = 60_000)

        reportLine(
            "E RESULT bigFirst=${big.count}rows/loading=${big.loading} " +
                    "parentSecond=${parent.count}rows/loading=${parent.loading} " +
                    "bigRequery=${bigRequery.count}rows/loading=${bigRequery.loading} bigFinal=${bigComplete.count}rows"
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 155: notification delivery: observer registered BEFORE the query (no registration race)
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(155)
    @DisplayName("155 - notifyChange URI match: observer registered before query")
    fun notifyChangeUriMatch() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }
        val latch = CountDownLatch(1)
        var notified = false
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                notified = true
                latch.countDown()
            }
        }
        val uri = childrenUri(setup.parentDocId, setup.vaultDocId)
        context.contentResolver.registerContentObserver(uri, true, observer)
        try {
            val first = queryOnce(uri, FULL_PROJECTION, "155/first")
            val fired = latch.await(2, TimeUnit.SECONDS)
            reportLine(
                "155 NOTIFY observer fired=$notified (await=$fired) after first=${first.count}rows/loading=${first.loading}"
            )
            if (notified) {
                val second = queryOnce(uri, FULL_PROJECTION, "155/after-notify")
                reportLine("155 after-notify=${second.count}rows/loading=${second.loading}")
            }
        } finally {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 150: scenario (f) Chrome OS synchronous path, via reflection on the private field
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(150)
    @DisplayName("150 - (f) force isChromeOs=true: synchronous listing should return complete data")
    fun f_chromeOsSynchronousPath() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }

        val provider = CloudStorageProvider()
        provider.attachInfo(context, ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = "android.permission.MANAGE_DOCUMENTS"
                    writePermission = "android.permission.MANAGE_DOCUMENTS"
                })
        setChromeOsField(provider, true)

        val t0 = SystemClock.elapsedRealtime()
        val cursor = provider.queryChildDocuments(setup.vaultDocId, FULL_PROJECTION, /* sortOrder */ null as String?)
        val names = ArrayList<String>()
        cursor.use { c ->
            while (c.moveToNext()) {
                names.add(c.getString(c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)) ?: "?")
            }
        }
        val loading = cursor.extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false)
        reportLine(
            "F RESULT (ChromeOS forced) syncListing=${names.size}rows in ${SystemClock.elapsedRealtime() - t0}ms " +
                    "loading=$loading rows=$names"
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 096: concurrent synchronous queries on the same folder: the second caller must wait for the
    // in-flight listing instead of receiving an empty loading cursor. Runs early so its folder's
    // first listing of the session is cold enough that the second caller lands mid-listing.
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(96)
    @DisplayName("096 - concurrent synchronous queries on the same folder: no empty loading result")
    fun concurrentSyncQueriesSameFolder() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }

        val provider = CloudStorageProvider()
        provider.attachInfo(context, ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = "android.permission.MANAGE_DOCUMENTS"
                    writePermission = "android.permission.MANAGE_DOCUMENTS"
                })
        setChromeOsField(provider, false)

        val pool = Executors.newFixedThreadPool(2)
        val t0 = SystemClock.elapsedRealtime()
        val firstFuture = pool.submit<QueryResult> { queryChildDocumentsInProcess(provider, setup.level2DocId, "96/first") }
        Thread.sleep(50)
        val secondFuture = pool.submit<QueryResult> { queryChildDocumentsInProcess(provider, setup.level2DocId, "96/second") }
        val first = firstFuture.get(120, TimeUnit.SECONDS)
        val second = secondFuture.get(120, TimeUnit.SECONDS)
        pool.shutdown()
        reportLine(
            "96 RESULT first=${first.count}rows/loading=${first.loading}/${first.elapsedMs}ms " +
                    "second=${second.count}rows/loading=${second.loading}/${second.elapsedMs}ms " +
                    "total=${SystemClock.elapsedRealtime() - t0}ms error1=${first.error} error2=${second.error}"
        )
        assertTrue(first.error == null, "first error=${first.error}")
        assertTrue(second.error == null, "second error=${second.error}")
        assertTrue(first.count > 0, "first count=${first.count}")
        assertTrue(second.count > 0, "second count=${second.count}")
        assertTrue(first.loading == false, "first loading=${first.loading}")
        assertTrue(second.loading == false, "second loading=${second.loading}")
    }

    // ---------------------------------------------------------------------------------------------
    // 900: restore path with Cryptomator's reduced projection (expected provider-side crash).
    // Runs last: the cross-process restore crash kills the app process.
    // ---------------------------------------------------------------------------------------------
    @Test
    @Order(900)
    @DisplayName("900 - restore path with reduced projection: in-process exception type + cross-process provider crash")
    fun restoreWithReducedProjection() {
        val setup = obtainSetup() ?: run { assumeTrue(false, "no account connected"); return }

        // --- In-process: precise exception type, no app crash ---
        try {
            val provider = CloudStorageProvider()
            provider.attachInfo(context, ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = "android.permission.MANAGE_DOCUMENTS"
                    writePermission = "android.permission.MANAGE_DOCUMENTS"
                })
            // ChromeOS stays false (default): async path, first call returns fast with the slot registered
            queryOnce(childrenUri(setup.parentDocId, setup.level1DocId), CRYPTOMATOR_PROJECTION, "900/inproc/first")
            // Wait so the async job fills the slot: restore must serve a NON-empty cursor to hit
            // the reduced-projection read path.
            Thread.sleep(1500)
            val inProc = runCatching {
                provider.queryChildDocuments(setup.level1DocId, CRYPTOMATOR_PROJECTION, /* sortOrder */ null as String?)
            }
            reportLine(
                "900 IN-PROC restore with 5-col projection: " + if (inProc.isFailure) {
                    val ex = inProc.exceptionOrNull()!!
                    "THREW ${ex::class.java.name}: ${ex.message}"
                } else {
                    "returned cursor normally (no crash)"
                }
            )
        } catch (e: Exception) {
            reportLine("900 IN-PROC setup issue: ${e::class.java.name}: ${e.message}")
        }

        // --- Cross-process: the same restore path as a real external client (kills the app process) ---
        queryOnce(childrenUri(setup.parentDocId, setup.level2DocId), CRYPTOMATOR_PROJECTION, "900/crossproc/first")
        Thread.sleep(1500)
        val crossProc = queryOnce(
            childrenUri(setup.parentDocId, setup.level2DocId),
            CRYPTOMATOR_PROJECTION,
            "900/crossproc/restore",
        )
        reportLine(
            "900 CROSS-PROC restore with 5-col projection: error=${crossProc.error} " +
                    "count=${crossProc.count} loading=${crossProc.loading}"
        )
    }
}

class QueryResult(
    val count: Int,
    val loading: Boolean?,
    val names: List<String>,
    val ids: List<String>,
    val notificationUri: Uri?,
    val error: String?,
    val elapsedMs: Long,
    val columnNames: List<String> = emptyList(),
)

class SafSetup private constructor(
    val userId: Int,
    val driveId: Int,
    val driveName: String,
    val driveRootDocId: String,
    val parentDocId: String,
    val vaultDocId: String,
    val level1DocId: String,
    val level2DocId: String,
    val bigDocId: String,
    val bigActualCount: Int = 0,
) {

    companion object {
        private const val TAG = "SAFRepro"
        private const val DRIVE_SEP = "@"

        private const val BIG_ENTRIES = 60

        fun create(context: Context): SafSetup? {
            val user = runBlocking(Dispatchers.IO) { AccountUtils.requestCurrentUser() }
            if (user == null) return null

            val drives = DriveInfosController.getDrives(user.id).filter { !it.maintenance }
            SafReproTest.reportLine("BOOTSTRAP: drives=" + drives.joinToString { "'${it.name}'#${it.id}" })
            if (drives.isEmpty()) {
                SafReproTest.reportLine("BOOTSTRAP: user logged in but no drive found")
                return null
            }

            // Read-only account (createFolder denied on all drives): discover an existing nested
            // tree instead of creating one. Repro of #2162 only needs listings.
            for (drive in drives) {
                val driveUserDrive = UserDrive(user.id, drive.id)
                val driveRootDocId = "${user.id}/${drive.name}$DRIVE_SEP${drive.id}/1"
                try {
                    val rootChildren = listRemoteChildren(1, driveUserDrive).filter { it.isFolder() }
                    for (parent in rootChildren) {
                        val parentDocId = "${user.id}/${drive.name}$DRIVE_SEP${drive.id}/${parent.id}"
                        val parentChildren = listRemoteChildren(parent.id, driveUserDrive).filter { it.isFolder() }
                        for (vault in parentChildren) {
                            val vaultDocId = "${user.id}/${drive.name}$DRIVE_SEP${drive.id}/${vault.id}"
                            val vaultChildren = listRemoteChildren(vault.id, driveUserDrive).filter { it.isFolder() }
                            for (level1 in vaultChildren) {
                                val level1DocId = "${user.id}/${drive.name}$DRIVE_SEP${drive.id}/${level1.id}"
                                val level1Children = listRemoteChildren(level1.id, driveUserDrive)
                                val level2Folder = level1Children.firstOrNull { it.isFolder() }
                                if (level2Folder == null) continue
                                val level2DocId = "${user.id}/${drive.name}$DRIVE_SEP${drive.id}/${level2Folder.id}"
                                SafReproTest.reportLine(
                                    "BOOTSTRAP TREE FOUND on '${drive.name}'#${drive.id}: " +
                                            "parent=${parent.name}#${parent.id} vault=${vault.name}#${vault.id} " +
                                            "level1=${level1.name}#${level1.id} level2=${level2Folder.name}#${level2Folder.id}"
                                )
                                val big = findBigFolder(driveUserDrive, rootChildren + parentChildren + vaultChildren + level1Children)
                                return SafSetup(
                                    userId = user.id,
                                    driveId = drive.id,
                                    driveName = drive.name,
                                    driveRootDocId = driveRootDocId,
                                    parentDocId = parentDocId,
                                    vaultDocId = vaultDocId,
                                    level1DocId = level1DocId,
                                    level2DocId = level2DocId,
                                    bigDocId = big?.let { "${user.id}/${drive.name}$DRIVE_SEP${drive.id}/${it.id}" }
                                        ?: vaultDocId,
                                    bigActualCount = big?.let { bigCountCache[it.id] } ?: 0,
                                )
                            }
                        }
                    }
                    SafReproTest.reportLine("BOOTSTRAP: no 3-level nested tree in drive '${drive.name}'#${drive.id}")
                } catch (e: Exception) {
                    SafReproTest.reportLine("BOOTSTRAP: drive '${drive.name}'#${drive.id} discovery failed: ${e.message}")
                }
            }
            SafReproTest.reportLine("BOOTSTRAP FAILED: no nested tree found in any drive")
            return null
        }

        private val bigCountCache = mutableMapOf<Int, Int>()

        /** Finds an existing folder with the most children (ideally >= 50, no creation possible). */
        private fun findBigFolder(
            userDrive: UserDrive,
            candidates: List<File>,
        ): File? {
            var best: File? = null
            var bestCount = -1
            for (folder in candidates.filter { it.isFolder() }.distinctBy { it.id }) {
                val count = try {
                    listRemoteChildren(folder.id, userDrive).also { bigCountCache[folder.id] = it.size }.size
                } catch (ignored: Exception) {
                    continue
                }
                if (count > bestCount) {
                    best = folder
                    bestCount = count
                }
                if (count >= 60) break
            }
            SafReproTest.reportLine("BOOTSTRAP: biggest folder = ${best?.name}#${best?.id} with $bestCount children")
            return best
        }

        /** Lists the remote children of [parentFileId] via the same code path as the provider. */
        private fun listRemoteChildren(parentFileId: Int, userDrive: UserDrive): List<File> {
            val files = ArrayList<File>()
            FileController.getRealmInstance(userDrive).use { realm ->
                FolderFilesProvider.getCloudStorageFiles(
                    realm = realm,
                    folderId = parentFileId,
                    userDrive = userDrive,
                    sortType = File.SortType.NAME_AZ,
                    transaction = { page -> files.addAll(page) },
                )
            }
            return files
        }

    }
}
