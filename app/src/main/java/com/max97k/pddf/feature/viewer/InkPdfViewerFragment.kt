// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.feature.viewer

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.view.PdfView
import androidx.pdf.viewer.fragment.PdfViewerFragment

/**
 * A thin subclass of [PdfViewerFragment] that bridges the immersive-mode callback
 * and search state changes to Compose-friendly lambdas and manages document/search
 * lifecycles and toolbox visibility.
 *
 * [PdfViewerFragment.onRequestImmersiveMode] is the only way to be notified when
 * the user taps the PDF page body and the fragment wishes to toggle full-screen
 * reading mode.
 */
class InkPdfViewerFragment : PdfViewerFragment() {

    companion object {
        private const val TAG = "InkPdfViewerFragment"
    }

    /** Invoked on the main thread whenever the fragment requests an immersive-mode change. */
    var onImmersiveModeRequest: ((enterImmersive: Boolean) -> Unit)? = null

    /** Invoked on the main thread whenever search active state changes (e.g. user closes native search bar). */
    var onSearchModeChanged: ((isActive: Boolean) -> Unit)? = null

    /** Tracks whether the document has finished loading successfully. */
    var isDocumentLoaded: Boolean = false
        internal set

    /** Tracks desired search active state while document is loading or unattached. */
    var pendingSearchActive: Boolean = false
        internal set

    /** Notifies when document is loaded so we can check reading progress */
    var onDocumentLoaded: ((Int) -> Unit)? = null

    /** Tracks the current visible page. Called periodically. */
    var onPageChanged: ((Int, Int) -> Unit)? = null

    private val pagePollHandler = Handler(Looper.getMainLooper())
    private var pagePollRunnable: Runnable? = null
    private var lastReportedPage: Int = -1
    private var lastReportedTotalPages: Int = -1
    private var pdfViewRef: PdfView? = null
    private var pdfDocumentRef: PdfDocument? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val searchViewId = view.resources.getIdentifier("pdfSearchView", "id", view.context.packageName)
        val searchView = if (searchViewId != 0) view.findViewById<View>(searchViewId) else null
        searchView?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val isVisible = searchView.visibility == View.VISIBLE
            onSearchModeChanged?.invoke(isVisible)
        }
    }

    @OptIn(ExperimentalPdfApi::class)
    override fun onPdfViewCreated(pdfView: PdfView) {
        super.onPdfViewCreated(pdfView)
        pdfViewRef = pdfView
        // Disable androidx.pdf's scrollY-based auto-immersive listener: on short or single-page
        // landscape PDFs, horizontal panning or container relayout fires onScrollChange with
        // scrollY == 0 and forces immersiveMode = false, immediately popping bars back open.
        pdfView.setOnScrollChangeListener(null)
    }

    override fun onDestroyView() {
        stopPagePolling()
        pdfViewRef = null
        pdfDocumentRef = null
        super.onDestroyView()
    }

    override fun onRequestImmersiveMode(enterImmersive: Boolean) {
        super.onRequestImmersiveMode(enterImmersive)
        onImmersiveModeRequest?.invoke(enterImmersive)
    }

    override fun onLoadDocumentSuccess(document: PdfDocument) {
        super.onLoadDocumentSuccess(document)
        pdfDocumentRef = document
        handleDocumentLoadedSuccess()
    }

    /** Overload for direct or test invocation without [PdfDocument] parameter. */
    fun onLoadDocumentSuccess() {
        handleDocumentLoadedSuccess()
    }

    private fun stopPagePolling() {
        pagePollRunnable?.let { pagePollHandler.removeCallbacks(it) }
        pagePollRunnable = null
    }

    private fun handleDocumentLoadedSuccess() {
        isDocumentLoaded = true
        stopPagePolling()

        val pdfView = pdfViewRef
        if (pdfView != null) {
            val runnable = object : Runnable {
                override fun run() {
                    if (isAdded && !isDetached && isDocumentLoaded) {
                        val page = pdfViewRef?.firstVisiblePage ?: 0
                        val totalPages = pdfDocumentRef?.pageCount ?: 0

                        if (page != lastReportedPage || totalPages != lastReportedTotalPages) {
                            lastReportedPage = page
                            lastReportedTotalPages = totalPages
                            onPageChanged?.invoke(page, totalPages)
                        }
                        pagePollHandler.postDelayed(this, 1000)
                    }
                }
            }
            pagePollRunnable = runnable
            pagePollHandler.postDelayed(runnable, 500)
        }

        onDocumentLoaded?.invoke(pdfDocumentRef?.pageCount ?: 0)

        if (pendingSearchActive) {
            try {
                if (isAdded && !isDetached) {
                    isTextSearchActive = true
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to activate pending search in onLoadDocumentSuccess", e)
            }
        }
    }

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)
        Log.e(TAG, "Failed to load PDF document", error)
        isDocumentLoaded = false
        pdfDocumentRef = null
        stopPagePolling()
    }

    fun scrollToPage(page: Int) {
        gotoPage(page)
    }

    /**
     * Sets whether text search is active. If the document is not yet loaded or
     * the fragment is not attached, queues the state in [pendingSearchActive].
     */
    fun setSearchActive(active: Boolean) {
        pendingSearchActive = active
        if (isDocumentLoaded && isAdded && !isDetached) {
            try {
                isTextSearchActive = active
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to set text search active: $active", e)
            }
        }
    }

    /** Jumps to a specific page via the public [PdfView.scrollToPage] API. */
    fun gotoPage(pageIndex: Int) {
        if (!isDocumentLoaded || !isAdded || isDetached) return
        pdfViewRef?.scrollToPage(pageIndex)
    }

    /** Gets the currently visible page via the public [PdfView.firstVisiblePage] API. */
    fun getCurrentPage(): Int {
        if (!isDocumentLoaded || !isAdded || isDetached) return 0
        return pdfViewRef?.firstVisiblePage ?: 0
    }

    fun getFirstVisiblePage(): Int? = getCurrentPage()
}
