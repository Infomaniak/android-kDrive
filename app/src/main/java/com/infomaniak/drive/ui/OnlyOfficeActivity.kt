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
package com.infomaniak.drive.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.addCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isGone
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebSettingsCompat.FORCE_DARK_OFF
import androidx.webkit.WebSettingsCompat.FORCE_DARK_ON
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewFeature
import com.infomaniak.core.common.extensions.isNightModeEnabled
import com.infomaniak.core.legacy.R as RCore
import com.infomaniak.core.network.AUTOLOG_URL
import com.infomaniak.core.sentry.SentryLog
import com.infomaniak.core.twofactorauth.front.TwoFactorAuthApprovalAutoManagedBottomSheet
import com.infomaniak.core.twofactorauth.front.addComposeOverlay
import com.infomaniak.core.ui.showToast
import com.infomaniak.drive.KDRIVE_WEBAPP
import com.infomaniak.drive.R
import com.infomaniak.drive.databinding.ActivityOnlyOfficeBinding
import com.infomaniak.drive.twoFactorAuthManager
import com.infomaniak.drive.ui.OnlyOfficeUrlPolicy.InitialLoad
import com.infomaniak.drive.ui.OnlyOfficeUrlPolicy.Navigation
import com.infomaniak.drive.utils.AccountUtils
import io.sentry.Sentry
import io.sentry.SentryLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

class OnlyOfficeActivity : AppCompatActivity() {

    private val binding by lazy { ActivityOnlyOfficeBinding.inflate(layoutInflater) }
    private var filePathCallback: ValueCallback<Array<out Uri?>?>? = null
    private val urlPolicy = OnlyOfficeUrlPolicy(KDRIVE_WEBAPP, AUTOLOG_URL)
    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        filePathCallback?.onReceiveValue(uris.toTypedArray())
        filePathCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?): Unit = with(binding) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        addComposeOverlay {
            TwoFactorAuthApprovalAutoManagedBottomSheet(twoFactorAuthManager, isInDarkTheme = isNightModeEnabled())
        }

        // The web app has no meaningful WebView history: its first entry is the autolog URL, which only
        // exists to authenticate the user before redirecting to the editor. Going back there (from either
        // the system back or the web app's back button) must close the editor instead.
        onBackPressedDispatcher.addCallback { finish() }

        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        setDarkMode()

        intent.getStringExtra(ONLYOFFICE_URL_TAG)?.let { url ->
            intent.getStringExtra(ONLYOFFICE_FILENAME_TAG)?.let { fileName ->
                initWebview(url, fileName)
            }
        } ?: finish()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebview(url: String, fileName: String) {
        lifecycleScope.launch {
            val headers = when (urlPolicy.initialLoad(url)) {
                InitialLoad.AUTHENTICATED -> {
                    val token = AccountUtils.requestCurrentUser()?.apiToken?.accessToken
                    if (token.isNullOrBlank()) {
                        showToast(R.string.anErrorHasOccurred)
                        finish()
                        return@launch
                    }
                    mapOf("Authorization" to "Bearer $token")
                }
                InitialLoad.PUBLIC_SHARE -> emptyMap()
                InitialLoad.BLOCK -> {
                    SentryLog.w(TAG, "Blocked unexpected OnlyOffice launch URL")
                    showToast(R.string.anErrorHasOccurred)
                    finish()
                    return@launch
                }
            }

            with(binding.webView) {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = buildWebViewClient()
                webChromeClient = OnlyOfficeWebChromeClient()

                setDownloadListener { downloadUrl, _, _, mimeType, _ ->
                    val uri = try {
                        URI(downloadUrl)
                    } catch (_: URISyntaxException) {
                        null
                    }
                    if (uri != null && urlPolicy.isTrustedDownload(uri) &&
                        (isPdf(mimeType) || uri.path.endsWith(".pdf", ignoreCase = true))
                    ) {
                        sendToPrintPDF(uri, fileName)
                    } else {
                        SentryLog.w(TAG, "Blocked unsupported OnlyOffice download")
                    }
                }

                loadUrl(url, headers)
            }
        }
    }

    private fun buildWebViewClient(): WebViewClient = object : WebViewClientCompat() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            return when (urlPolicy.navigation(uri.toString(), request.isForMainFrame, request.hasGesture(), request.isRedirect)) {
                Navigation.LOAD -> false
                Navigation.CLOSE -> {
                    finish()
                    true
                }
                Navigation.OPEN_APP -> {
                    startActivity(Intent(this@OnlyOfficeActivity, LaunchActivity::class.java).apply {
                        action = Intent.ACTION_VIEW
                        data = uri
                    })
                    true
                }
                Navigation.OPEN_BROWSER -> {
                    try {
                        startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER).setData(uri))
                    } catch (_: ActivityNotFoundException) {
                        showToast(RCore.string.browserNotFound)
                    }
                    true
                }
                Navigation.BLOCK -> true
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) destroyWebView()
        super.onDestroy()
    }

    private fun destroyWebView(): Unit = with(binding.webView) {
        // Close the webview properly so that OnlyOffice is notified that the document has been closed and releases its lock.
        // We also ensure release without its plant on certain devices.
        stopLoading()
        (parent as? ViewGroup)?.removeView(this)
        webChromeClient = null
        removeAllViews()
        destroy()
    }

    @SuppressLint("RequiresFeature")
    private fun setDarkMode() = with(binding) {
        if (SDK_INT >= 29 &&
            WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
        ) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, isNightModeEnabled())
        } else {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)
            ) {
                WebSettingsCompat.setForceDarkStrategy(webView.settings, WebSettingsCompat.DARK_STRATEGY_WEB_THEME_DARKENING_ONLY)
                WebSettingsCompat.setForceDark(
                    webView.settings,
                    if (isNightModeEnabled()) FORCE_DARK_ON else FORCE_DARK_OFF
                )
            }
        }
    }

    /**
     * If the file is not a correct PDF, an exception will be thrown in the main thread by PrintManager
     * OnlyOfficeActivity will be "finish" and there is nothing we can do about it
     * https://stackoverflow.com/questions/60508970/malformed-pdf-print-doesnt-catch-runtimeexception
     */
    private fun sendToPrintPDF(uri: URI, filename: String) {
        val printDocumentAdapter: PrintDocumentAdapter = object : PrintDocumentAdapter() {

            override fun onWrite(
                pages: Array<PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal,
                resultCallback: WriteResultCallback
            ) {
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            copyOnlyOfficePdf(uri, output, urlPolicy::isTrustedDownload)
                        }
                        resultCallback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    } catch (_: IOException) {
                        SentryLog.w(TAG, "OnlyOffice print download failed validation or could not be read")
                        resultCallback.onWriteFailed(getString(R.string.anErrorHasOccurred))
                    }
                }
            }

            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes?,
                cancellationSignal: CancellationSignal,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal.isCanceled) {
                    callback.onLayoutCancelled()
                    return
                }
                val printDocumentInfo = PrintDocumentInfo
                    .Builder(filename)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .build()
                callback.onLayoutFinished(printDocumentInfo, true)
            }

        }

        (this.getSystemService(PRINT_SERVICE) as PrintManager).apply {
            try {
                print("PRINT_ONLYOFFICE_PDF_SERVICE", printDocumentAdapter, null)
            } catch (activityNotFoundException: ActivityNotFoundException) {
                showToast(R.string.errorNoSupportingAppFound)
                Sentry.captureException(activityNotFoundException) { scope -> scope.level = SentryLevel.WARNING }
            }
        }
    }

    private inner class OnlyOfficeWebChromeClient : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) = with(binding) {
            progressBar.progress = newProgress
            if (newProgress == 100) progressBar.isGone = true
        }

        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<out Uri?>?>?,
            fileChooserParams: FileChooserParams?
        ): Boolean {
            this@OnlyOfficeActivity.filePathCallback = filePathCallback
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            return true
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            if (consoleMessage != null) {
                val lineNumber = consoleMessage.lineNumber()
                val messageLevel = consoleMessage.messageLevel()
                val sourceId = consoleMessage.sourceId()
                val message = "${consoleMessage.message()} \n\tat $sourceId line $lineNumber"
                when (messageLevel) {
                    ConsoleMessage.MessageLevel.ERROR -> SentryLog.e(TAG, message)
                    ConsoleMessage.MessageLevel.WARNING -> SentryLog.w(TAG, message)
                    else -> return super.onConsoleMessage(consoleMessage)
                }
                return true
            }
            return super.onConsoleMessage(consoleMessage)
        }
    }

    companion object {
        private val TAG = OnlyOfficeActivity::class.java.simpleName
        const val ONLYOFFICE_URL_TAG = "office_url_tag"
        const val ONLYOFFICE_FILENAME_TAG = "office_filename_tag"
    }
}
