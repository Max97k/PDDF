// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.AuthenticationRequest
import androidx.biometric.BiometricPrompt
import androidx.biometric.compose.rememberAuthenticationLauncher
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.max97k.pddf.data.SecurityPreferences
import com.max97k.pddf.feature.decrypt.PDFDecryptorScreen
import com.max97k.pddf.feature.vault.BiometricHelper
import com.max97k.pddf.ui.theme.MyApplicationTheme
import com.max97k.pddf.util.FileUtils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var isRedirectingNoHistory = false

    private val pickPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                FileUtils.takePersistableUriPermissionSafely(
                    this,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.onAction(MainUiAction.SelectFiles(uris))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (intent != null && (intent.flags and Intent.FLAG_ACTIVITY_NO_HISTORY) != 0) {
            isRedirectingNoHistory = true
            startActivity(ExternalIntentActivity.buildSafeMainRelaunchIntent(this, intent))
            finish()
            return
        }
        if (savedInstanceState == null) {
            FileUtils.cleanUpDecryptedCache(
                context = this,
                preserveIncomingSession = intent?.getStringExtra(EXTRA_INCOMING_SESSION_ID)
            )
        }

        // Apply FLAG_SECURE synchronously before setContent{} so that the very first
        // frame and the Recent-Tasks thumbnail (captured during onPause) are already
        // protected when the user has the setting enabled.
        if (SecurityPreferences.readScreenshotProtectionSync(this)) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
        }

        enableEdgeToEdge()
        lifecycleScope.launch(Dispatchers.IO) {
            setupDynamicShortcuts()
        }
        handleIntent(intent)
        viewModel.onAction(MainUiAction.SilentCheckForUpdates)
        setContent {
            val windowSizeClass = currentWindowAdaptiveInfo().windowSizeClass
            val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
            MyApplicationTheme(themeMode = themeMode) {
                val snackbarHostState = remember { SnackbarHostState() }
                val authLauncher = rememberAuthenticationLauncher { result ->
                    if (result.isSuccess()) {
                        viewModel.onAction(MainUiAction.SetPasswordListDialogVisible(true))
                    } else if (result.isError()) {
                        result.error()?.let { err ->
                            if (err.errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                                err.errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                            ) {
                                android.widget.Toast.makeText(
                                    this@MainActivity,
                                    err.errString,
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }

                // Handle TriggerBiometricAuth effect here in Activity scope via biometric-compose 1.4.
                LaunchedEffect(Unit) {
                    viewModel.uiEffect.collect { effect ->
                        if (effect is UiEffect.TriggerBiometricAuth) {
                            if (!BiometricHelper.canAuthenticate(this@MainActivity)) {
                                viewModel.onAction(MainUiAction.SetPasswordListDialogVisible(true))
                            } else {
                                val request = AuthenticationRequest.biometricRequest(
                                    title = getString(R.string.biometric_prompt_title),
                                    AuthenticationRequest.Biometric.Fallback.DeviceCredential
                                ) {
                                    setSubtitle(getString(R.string.biometric_prompt_subtitle))
                                    setMinStrength(AuthenticationRequest.Biometric.Strength.Class3())
                                }
                                authLauncher.launch(request)
                            }
                        }
                    }
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    snackbarHost = { SnackbarHost(snackbarHostState) }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = innerPadding.calculateBottomPadding())
                    ) {
                        PDFDecryptorScreen(
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxSize(),
                            snackbarHostState = snackbarHostState,
                            windowSizeClass = windowSizeClass
                        )
                    }
                }
            }
        }
    }

    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int
    ) {
        val group = KeyboardShortcutGroup(
            getString(R.string.app_name),
            listOf(
                KeyboardShortcutInfo(getString(R.string.btn_select_pdfs), KeyEvent.KEYCODE_O, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.btn_print), KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.btn_close), KeyEvent.KEYCODE_ESCAPE, 0)
            )
        )
        data?.add(group)
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
    }

    override fun onPause() {
        super.onPause()
        viewModel.onAppBackgrounded()
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppForegrounded()
        viewModel.onAction(MainUiAction.SilentCheckForUpdates)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isRedirectingNoHistory && isFinishing && !isChangingConfigurations) {
            FileUtils.cleanUpDecryptedCache(this)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        viewModel.onUserInteraction()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        viewModel.onUserInteraction()
        return super.dispatchTouchEvent(ev)
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        viewModel.onUserInteraction()
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_INCOMING_SESSION_ID)?.let { sessionId ->
            FileUtils.cleanUpIncomingCache(this, preserveSessionId = sessionId)
        }
        handleIntent(intent)
    }

    private fun setupDynamicShortcuts() {
        val shortcutManager = getSystemService(ShortcutManager::class.java)
        if (shortcutManager != null) {
            val selectPdfShortcut = ShortcutInfo.Builder(this, "shortcut_select_pdf")
                .setShortLabel(getString(R.string.shortcut_select_pdf_short))
                .setLongLabel(getString(R.string.shortcut_select_pdf_long))
                .setIcon(Icon.createWithResource(this, R.drawable.ic_shortcut_select_pdf))
                .setIntent(Intent(this, MainActivity::class.java).apply {
                    action = "com.max97k.pddf.ACTION_SELECT_PDF"
                })
                .build()

            val savedPasswordsShortcut = ShortcutInfo.Builder(this, "shortcut_saved_passwords")
                .setShortLabel(getString(R.string.shortcut_saved_passwords_short))
                .setLongLabel(getString(R.string.shortcut_saved_passwords_long))
                .setIcon(Icon.createWithResource(this, R.drawable.ic_shortcut_saved_passwords))
                .setIntent(Intent(this, MainActivity::class.java).apply {
                    action = "com.max97k.pddf.ACTION_SHOW_SAVED_PASSWORDS"
                })
                .build()

            val batchProcessShortcut = ShortcutInfo.Builder(this, "shortcut_batch_process")
                .setShortLabel(getString(R.string.title_processing_batch))
                .setLongLabel(getString(R.string.title_processing_batch))
                .setIcon(Icon.createWithResource(this, R.drawable.ic_shortcut_select_pdf)) // Use existing icon for batch
                .setIntent(Intent(this, MainActivity::class.java).apply {
                    action = "com.max97k.pddf.ACTION_BATCH_PROCESS"
                })
                .build()

            shortcutManager.dynamicShortcuts = listOf(selectPdfShortcut, savedPasswordsShortcut, batchProcessShortcut)
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action

        if (action == ACTION_OPEN_STAGED_URIS) {
            val stagedUris = intent
                .getParcelableArrayListExtra(EXTRA_STAGED_URIS, Uri::class.java)
                .orEmpty()
            if (stagedUris.isNotEmpty()) {
                viewModel.onAction(MainUiAction.SelectFiles(stagedUris))
            }
            return
        } else if (action == ACTION_SHOW_SAVED_PASSWORDS) {
            viewModel.onAction(MainUiAction.SetPasswordListDialogVisible(true))
            return
        } else if (action == ACTION_SELECT_PDF || action == ACTION_BATCH_PROCESS) {
            viewModel.onAction(MainUiAction.RequestFilePicker)
            pickPdfLauncher.launch(arrayOf("application/pdf"))
            return
        }

        val uris = mutableListOf<Uri>()

        if (Intent.ACTION_VIEW == action) {
            intent.data?.let { uris.add(it) }
        } else if (Intent.ACTION_SEND == action) {
            val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Parcelable::class.java) as? Uri
            if (uri != null) {
                uris.add(uri)
            } else {
                intent.clipData?.let { clipData ->
                    if (clipData.itemCount > 0) {
                        clipData.getItemAt(0).uri?.let { uris.add(it) }
                    }
                }
            }
        } else if (Intent.ACTION_SEND_MULTIPLE == action) {
            val streamUris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Parcelable::class.java)
                ?.mapNotNull { it as? Uri }
            if (!streamUris.isNullOrEmpty()) {
                uris.addAll(streamUris)
            } else {
                intent.clipData?.let { clipData ->
                    for (i in 0 until clipData.itemCount) {
                        clipData.getItemAt(i).uri?.let { uris.add(it) }
                    }
                }
            }
        }

        if (uris.isNotEmpty()) {
            viewModel.onAction(MainUiAction.SelectFiles(uris))
        }
    }

    companion object {
        const val ACTION_OPEN_STAGED_URIS = "com.max97k.pddf.ACTION_OPEN_STAGED_URIS"
        const val EXTRA_STAGED_URIS = "com.max97k.pddf.EXTRA_STAGED_URIS"
        const val EXTRA_INCOMING_SESSION_ID = "com.max97k.pddf.EXTRA_INCOMING_SESSION_ID"
        const val ACTION_SELECT_PDF = "com.max97k.pddf.ACTION_SELECT_PDF"
        const val ACTION_SHOW_SAVED_PASSWORDS = "com.max97k.pddf.ACTION_SHOW_SAVED_PASSWORDS"
        const val ACTION_BATCH_PROCESS = "com.max97k.pddf.ACTION_BATCH_PROCESS"
    }
}

fun getFileName(context: Context, uri: Uri): String {
    return FileUtils.getFileName(context, uri)
}
