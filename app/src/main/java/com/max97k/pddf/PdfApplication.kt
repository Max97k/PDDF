// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.app.Application
import android.content.ComponentCallbacks2
import com.max97k.pddf.util.CrashDiagnosticsManager
import com.max97k.pddf.util.MemoryUtils
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class PdfApplication : Application(), ComponentCallbacks2 {

    override fun onCreate() {
        super.onCreate()
        CrashDiagnosticsManager.initialize(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            MemoryUtils.clearPdfBoxFontCache()
            MemoryUtils.clearTemporaryBitmaps()
        }
    }
}
