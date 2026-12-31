// Copyright 2026 Max97k. All Rights Reserved.
package com.max97k.pddf.feature.viewer

import android.content.Context
import android.content.ContextWrapper
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Log
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.max97k.pddf.R
import com.max97k.pddf.data.AppDatabase
import com.max97k.pddf.data.ReadingMode
import com.max97k.pddf.data.SecurityPreferences
import com.max97k.pddf.data.local.ReadingProgressEntity
import com.max97k.pddf.data.repository.PdfRepositoryImpl
import com.max97k.pddf.domain.repository.PdfRepository
import com.max97k.pddf.print.PdfPrintDocumentAdapter
import com.max97k.pddf.ui.components.ReadingModeBottomSheet
import com.max97k.pddf.util.FileUtils
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PdfViewerEntryPoint {
    fun pdfRepository(): PdfRepository
    fun securityPreferences(): SecurityPreferences
}

private val SMART_INVERT_MATRIX = floatArrayOf(
    -0.574f, 1.43f, 0.144f, 0f, 0f,
    0.426f, 0.43f, 0.144f, 0f, 0f,
    0.426f, 1.43f, -0.856f, 0f, 0f,
    0f, 0f, 0f, 1f, 0f
)

private fun buildReadingModePaint(
    readingMode: ReadingMode,
    isDarkTheme: Boolean,
    preserveImages: Boolean
): Paint? {
    val matrix = when (readingMode) {
        ReadingMode.SEPIA -> ColorMatrix(
            floatArrayOf(
                0.984f, 0f, 0f, 0f, 0f,
                0f, 0.941f, 0f, 0f, 0f,
                0f, 0f, 0.851f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        ReadingMode.E_INK -> ColorMatrix().apply { setSaturation(0f) }
        ReadingMode.DARK -> if (preserveImages) {
            ColorMatrix(SMART_INVERT_MATRIX)
        } else {
            ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        else -> if (isDarkTheme && preserveImages) ColorMatrix(SMART_INVERT_MATRIX) else null
    } ?: return null

    return Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
}

private fun configureViewerFragment(
    fragment: InkPdfViewerFragment,
    uri: Uri,
    uriHash: Int,
    isSearchActive: Boolean,
    context: Context,
    coroutineScope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    getTopBarVisible: () -> Boolean,
    setTopBarVisible: (Boolean) -> Unit,
    setSearchActiveState: (Boolean) -> Unit,
    onCurrentPageUpdate: (Int) -> Unit
) {
    if (fragment.documentUri != uri) {
        fragment.documentUri = uri
    }
    fragment.setSearchActive(isSearchActive)
    fragment.onImmersiveModeRequest = { enter ->
        if (getTopBarVisible() == enter) {
            setTopBarVisible(!enter)
        }
    }
    fragment.onSearchModeChanged = { active ->
        setSearchActiveState(active)
    }

    val dao = AppDatabase.getDatabase(context).readingProgressDao()
    fragment.onDocumentLoaded = { _ ->
        coroutineScope.launch(Dispatchers.IO) {
            val progress = dao.getProgress(uriHash)
            if (progress != null && progress.lastViewedPage > 0) {
                val msg = context.getString(R.string.msg_resume_from_page, progress.lastViewedPage + 1)
                val actionLabel = context.getString(R.string.action_resume)
                withContext(Dispatchers.Main) {
                    val result = snackbarHostState.showSnackbar(
                        message = msg,
                        actionLabel = actionLabel,
                        duration = SnackbarDuration.Short
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        fragment.scrollToPage(progress.lastViewedPage)
                    }
                }
            }
        }
    }

    fragment.onPageChanged = { page, totalPages ->
        onCurrentPageUpdate(page)
        coroutineScope.launch(Dispatchers.IO) {
            dao.saveProgress(
                ReadingProgressEntity(
                    documentUriHash = uriHash,
                    lastViewedPage = page,
                    totalPages = totalPages
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfViewerScreen(
    uri: Uri,
    modifier: Modifier = Modifier,
    title: String = "",
    onClose: () -> Unit,
    onShare: (() -> Unit)? = null,
    onSaveAs: (() -> Unit)? = null,
    onAddWatermark: ((String) -> Unit)? = null,
    onRotateAll: ((Int) -> Unit)? = null,
    onExtract: (() -> Unit)? = null,
    viewModel: PdfViewerViewModel? = null
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val uriHash = remember(uri) { uri.toString().hashCode() }
    val isDarkTheme = isSystemInDarkTheme()
    val view = LocalView.current
    val fragmentActivity = remember(context) { context.findFragmentActivity() }
    val insetsController = remember(fragmentActivity, view) {
        fragmentActivity?.window?.let { WindowCompat.getInsetsController(it, view) }
    }

    val owner = LocalViewModelStoreOwner.current
    val effectiveViewModel: PdfViewerViewModel? = viewModel ?: remember(owner, context) {
        owner?.let {
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return PdfViewerViewModel(AppDatabase.getDatabase(context.applicationContext).bookmarkDao()) as T
                }
            }
            runCatching { ViewModelProvider(it, factory)[PdfViewerViewModel::class.java] }.getOrNull()
        }
    }

    var topBarVisible by rememberSaveable { mutableStateOf(true) }
    var isSearchActive by rememberSaveable { mutableStateOf(false) }
    var showWatermarkDialog by rememberSaveable { mutableStateOf(false) }
    var showReadingModeSheet by rememberSaveable { mutableStateOf(false) }
    var showPrintDialog by remember { mutableStateOf(false) }
    var showPageOverview by rememberSaveable { mutableStateOf(false) }
    var showMoreMenu by rememberSaveable { mutableStateOf(false) }
    var showBookmarksSheet by rememberSaveable { mutableStateOf(false) }
    var showAddBookmarkDialog by rememberSaveable { mutableStateOf(false) }
    var currentPageIndex by remember { mutableStateOf<Int?>(null) }

    val viewerEntryPoint = remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(context.applicationContext, PdfViewerEntryPoint::class.java)
        }.getOrNull()
    }
    val securityPreferences = viewerEntryPoint?.securityPreferences()
        ?: remember(context) { SecurityPreferences(context.applicationContext) }
    val readingMode by securityPreferences.readingMode.collectAsStateWithLifecycle()
    val preserveImages by securityPreferences.preserveEmbeddedImages.collectAsStateWithLifecycle()
    val layerPaint = remember(readingMode, isDarkTheme, preserveImages) {
        buildReadingModePaint(readingMode, isDarkTheme, preserveImages)
    }

    if (showWatermarkDialog) {
        PdfWatermarkDialog(
            onDismissRequest = { showWatermarkDialog = false },
            onApply = { text ->
                onAddWatermark?.invoke(text)
                showWatermarkDialog = false
            }
        )
    }

    LaunchedEffect(uri, effectiveViewModel) {
        effectiveViewModel?.loadBookmarks(uri)
    }
    val bookmarks = effectiveViewModel?.bookmarks?.collectAsStateWithLifecycle()?.value ?: emptyList()

    val containerId = rememberSaveable { View.generateViewId() }
    val fragmentTag = remember(containerId) { "pdf_viewer_$containerId" }

    val repository = remember(viewerEntryPoint, context) {
        viewerEntryPoint?.pdfRepository()
            ?: PdfRepositoryImpl(context.applicationContext, Dispatchers.IO)
    }

    val ttsController = remember { PdfTextToSpeechController(context, repository, coroutineScope) }
    var ttsBarVisible by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { ttsController.pause() }
    DisposableEffect(ttsController) { onDispose { ttsController.release() } }

    LaunchedEffect(topBarVisible, insetsController) {
        insetsController?.let { controller ->
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (topBarVisible) controller.show(WindowInsetsCompat.Type.systemBars())
            else controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(insetsController) {
        onDispose { insetsController?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    if (showPrintDialog) {
        PdfPrintOptionsDialog(
            onDismiss = { showPrintDialog = false },
            onConfirm = { isGrayscale, pageRange ->
                showPrintDialog = false
                val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                printManager?.let {
                    val fileName = FileUtils.getFileName(context, uri)
                    val adapter = PdfPrintDocumentAdapter(
                        context = context,
                        originalUri = uri,
                        fileName = fileName,
                        isTempFile = false,
                        isGrayscale = isGrayscale,
                        customPageRange = pageRange
                    )
                    it.print(fileName, adapter, PrintAttributes.Builder().build())
                }
            }
        )
    }

    var outline by remember { mutableStateOf<List<OutlineItem>>(emptyList()) }
    var showOutlineDrawer by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        showOutlineDrawer = false
        outline = repository.getOutline(uri.toString())
    }

    val isCurrentPageBookmarked = bookmarks.any { it.pageIndex == currentPageIndex }

    BackHandler(enabled = isSearchActive) { isSearchActive = false }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            AnimatedVisibility(
                visible = topBarVisible,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .zIndex(20f)
            ) {
                TopAppBar(
                    windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                    title = {
                        Text(
                            text = title.ifEmpty { stringResource(R.string.title_pdf_viewer) },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                        val closeDesc = stringResource(R.string.btn_close)
                        IconButton(onClick = onClose) {
                            Icon(painter = painterResource(R.drawable.ic_m3_close), contentDescription = closeDesc)
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            showBookmarksSheet = false
                            isSearchActive = !isSearchActive
                            if (isSearchActive) topBarVisible = true
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_m3_search),
                                contentDescription = stringResource(
                                    if (isSearchActive) R.string.btn_exit_search_pdf else R.string.btn_search_pdf
                                )
                            )
                        }
                        if (onSaveAs != null) {
                            IconButton(onClick = onSaveAs) {
                                Icon(painterResource(R.drawable.ic_m3_save), contentDescription = stringResource(R.string.btn_save_as))
                            }
                        }
                        if (onShare != null) {
                            IconButton(onClick = onShare) {
                                Icon(painterResource(R.drawable.ic_m3_share), contentDescription = stringResource(R.string.btn_share_file))
                            }
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(painterResource(R.drawable.ic_m3_more_vert), contentDescription = stringResource(R.string.cd_more_options))
                            }
                            DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                                if (outline.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.title_table_of_contents)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_m3_list), contentDescription = null) },
                                        onClick = { showMoreMenu = false; showOutlineDrawer = true }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_view_bookmarks)) },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_m3_bookmark), contentDescription = null) },
                                    onClick = { showMoreMenu = false; showBookmarksSheet = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.btn_page_overview)) },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_m3_grid_view), contentDescription = null) },
                                    onClick = { showMoreMenu = false; showPageOverview = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.btn_reading_mode)) },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_m3_palette), contentDescription = null) },
                                    onClick = { showMoreMenu = false; showReadingModeSheet = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.cd_tts)) },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_m3_record_voice_over), contentDescription = null) },
                                    onClick = {
                                        showMoreMenu = false
                                        ttsBarVisible = !ttsBarVisible
                                        if (!ttsBarVisible) ttsController.stop()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.btn_print)) },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_m3_print), contentDescription = null) },
                                    onClick = { showMoreMenu = false; showPrintDialog = true }
                                )
                                if (onRotateAll != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.btn_rotate_cw)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_m3_refresh), contentDescription = null) },
                                        onClick = { showMoreMenu = false; onRotateAll(90) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.btn_rotate_ccw)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_m3_refresh), contentDescription = null) },
                                        onClick = { showMoreMenu = false; onRotateAll(-90) }
                                    )
                                }
                                if (onExtract != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.btn_extract_pages)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_m3_settings), contentDescription = null) },
                                        onClick = { showMoreMenu = false; onExtract() }
                                    )
                                }
                                if (onAddWatermark != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_watermark)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_m3_palette), contentDescription = null) },
                                        onClick = { showMoreMenu = false; showWatermarkDialog = true }
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp)
                    )
                )
            }

            if (showReadingModeSheet) {
                ReadingModeBottomSheet(
                    currentMode = readingMode,
                    preserveImages = preserveImages,
                    onPreserveImagesChanged = { checked ->
                        coroutineScope.launch { securityPreferences.savePreserveImages(checked) }
                    },
                    onModeSelected = { newMode ->
                        coroutineScope.launch { securityPreferences.saveReadingMode(newMode) }
                    },
                    onDismiss = { showReadingModeSheet = false }
                )
            }

            if (fragmentActivity != null) {
                val fragmentManager = fragmentActivity.supportFragmentManager
                val committed = remember(containerId) { booleanArrayOf(false) }

                LaunchedEffect(isSearchActive) {
                    if (!fragmentManager.isDestroyed) {
                        (fragmentManager.findFragmentByTag(fragmentTag) as? InkPdfViewerFragment)
                            ?.setSearchActive(isSearchActive)
                    }
                }

                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        FragmentContainerView(ctx).apply {
                            id = containerId
                            if (layerPaint != null) setLayerType(View.LAYER_TYPE_HARDWARE, layerPaint)
                        }
                    },
                    update = { containerView ->
                        val desiredType = if (layerPaint != null) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
                        if (containerView.layerType != desiredType || containerView.tag != layerPaint) {
                            containerView.setLayerType(desiredType, layerPaint)
                            containerView.tag = layerPaint
                        }

                        if (!fragmentManager.isStateSaved && !fragmentManager.isDestroyed) {
                            val existing = fragmentManager.findFragmentByTag(fragmentTag) as? InkPdfViewerFragment
                            val applyConfig: (InkPdfViewerFragment) -> Unit = { frag ->
                                configureViewerFragment(
                                    fragment = frag,
                                    uri = uri,
                                    uriHash = uriHash,
                                    isSearchActive = isSearchActive,
                                    context = context,
                                    coroutineScope = coroutineScope,
                                    snackbarHostState = snackbarHostState,
                                    getTopBarVisible = { topBarVisible },
                                    setTopBarVisible = { topBarVisible = it },
                                    setSearchActiveState = { active -> if (isSearchActive != active) isSearchActive = active },
                                    onCurrentPageUpdate = { currentPageIndex = it }
                                )
                            }
                            if (existing == null && !committed[0]) {
                                committed[0] = true
                                val fragment = InkPdfViewerFragment()
                                fragmentManager.commit(allowStateLoss = true) {
                                    setReorderingAllowed(true)
                                    replace(containerId, fragment, fragmentTag)
                                    runOnCommit {
                                        if (!fragmentManager.isDestroyed && fragment.isAdded && !fragment.isDetached) {
                                            runCatching { applyConfig(fragment) }
                                                .onFailure { Log.e("PdfViewerScreen", "Failed to setup fragment", it) }
                                        }
                                    }
                                }
                            } else if (existing != null && existing.isAdded && !existing.isDetached) {
                                runCatching { applyConfig(existing) }
                                    .onFailure { Log.e("PdfViewerScreen", "Failed to update fragment", it) }
                            }
                        }
                    }
                )

                AnimatedVisibility(
                    visible = topBarVisible && !ttsBarVisible,
                    enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                    exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
                        tonalElevation = 6.dp,
                        shadowElevation = 8.dp,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (outline.isNotEmpty()) {
                                IconButton(onClick = { showOutlineDrawer = true }) {
                                    Icon(
                                        painterResource(R.drawable.ic_m3_list),
                                        contentDescription = stringResource(R.string.title_table_of_contents),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(onClick = {
                                val activePage = currentPageIndex
                                    ?: (fragmentManager.findFragmentByTag(fragmentTag) as? InkPdfViewerFragment)?.getCurrentPage()
                                    ?: 0
                                currentPageIndex = activePage
                                if (isCurrentPageBookmarked) {
                                    effectiveViewModel?.deleteBookmark(activePage)
                                } else {
                                    showAddBookmarkDialog = true
                                }
                            }) {
                                Icon(
                                    painter = if (isCurrentPageBookmarked) painterResource(R.drawable.ic_m3_bookmark) else painterResource(R.drawable.ic_m3_bookmark_border),
                                    contentDescription = stringResource(R.string.cd_bookmark),
                                    tint = if (isCurrentPageBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { showPageOverview = true }) {
                                Icon(painterResource(R.drawable.ic_m3_grid_view), contentDescription = stringResource(R.string.btn_page_overview), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { showReadingModeSheet = true }) {
                                Icon(painterResource(R.drawable.ic_m3_palette), contentDescription = stringResource(R.string.btn_reading_mode), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = {
                                ttsBarVisible = !ttsBarVisible
                                if (!ttsBarVisible) ttsController.stop()
                            }) {
                                Icon(painterResource(R.drawable.ic_m3_record_voice_over), contentDescription = stringResource(R.string.cd_tts), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = ttsBarVisible, modifier = Modifier.align(Alignment.BottomCenter)) {
                    val isPlaying by ttsController.isPlaying.collectAsStateWithLifecycle()
                    val currentPage by ttsController.currentPage.collectAsStateWithLifecycle()
                    val totalPages by ttsController.totalPages.collectAsStateWithLifecycle()
                    val rate by ttsController.playbackRate.collectAsStateWithLifecycle()

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceColorAtElevation(8.dp),
                        tonalElevation = 8.dp,
                        shadowElevation = 8.dp
                    ) {
                        Column(modifier = Modifier.navigationBarsPadding().padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { ttsController.previousPage() }) {
                                    Icon(painterResource(R.drawable.ic_m3_skip_previous), stringResource(R.string.cd_previous_page))
                                }
                                IconButton(onClick = {
                                    if (isPlaying) ttsController.pause() else ttsController.play(uri.toString(), currentPage)
                                }) {
                                    Icon(
                                        if (isPlaying) painterResource(R.drawable.ic_m3_pause) else painterResource(R.drawable.ic_m3_play_arrow),
                                        stringResource(if (isPlaying) R.string.cd_pause else R.string.cd_play)
                                    )
                                }
                                IconButton(onClick = { ttsController.stop() }) {
                                    Icon(painterResource(R.drawable.ic_m3_stop), stringResource(R.string.cd_stop))
                                }
                                IconButton(onClick = { ttsController.nextPage() }) {
                                    Icon(painterResource(R.drawable.ic_m3_skip_next), stringResource(R.string.cd_next_page))
                                }
                                IconButton(onClick = { ttsController.stop(); ttsBarVisible = false }) {
                                    Icon(painterResource(R.drawable.ic_m3_close), stringResource(R.string.btn_close))
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                val rateSliderState = remember {
                                    SliderState(value = rate, steps = 14, trackRange = 0.5f..2.0f)
                                }
                                LaunchedEffect(rate) {
                                    if (rateSliderState.value != rate) {
                                        rateSliderState.value = rate
                                    }
                                }
                                Text(stringResource(R.string.label_tts_speed, rate), modifier = Modifier.padding(end = 8.dp))
                                Slider(
                                    state = rateSliderState,
                                    onValueChange = {
                                        rateSliderState.value = it
                                        ttsController.setRate(it)
                                    }
                                )
                            }
                            Text(
                                text = stringResource(R.string.label_tts_page, currentPage, if (totalPages > 0) totalPages.toString() else "-"),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            )
                        }
                    }
                }

                DisposableEffect(containerId, fragmentManager) {
                    onDispose {
                        if (!fragmentManager.isDestroyed) {
                            val fragment = fragmentManager.findFragmentByTag(fragmentTag)
                            if (fragment != null) {
                                (fragment as? InkPdfViewerFragment)?.let {
                                    it.onImmersiveModeRequest = null
                                    it.onSearchModeChanged = null
                                    it.onDocumentLoaded = null
                                    it.onPageChanged = null
                                }
                                runCatching {
                                    fragmentManager.commitNow(allowStateLoss = true) { remove(fragment) }
                                }.onFailure {
                                    fragmentManager.commit(allowStateLoss = true) { remove(fragment) }
                                }
                            }
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.error_pdf_preview), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (showPageOverview) {
                var currentPage by remember { mutableStateOf(0) }
                LaunchedEffect(Unit) {
                    currentPage = (fragmentActivity?.supportFragmentManager?.findFragmentByTag(fragmentTag) as? InkPdfViewerFragment)?.getCurrentPage() ?: 0
                }
                PdfPageOverviewDialog(
                    uri = uri,
                    currentPage = currentPage,
                    onDismiss = { showPageOverview = false },
                    onPageSelected = { pageIndex ->
                        showPageOverview = false
                        (fragmentActivity?.supportFragmentManager?.findFragmentByTag(fragmentTag) as? InkPdfViewerFragment)?.gotoPage(pageIndex)
                    }
                )
            }

            if (showOutlineDrawer) {
                BackHandler(enabled = true) { showOutlineDrawer = false }
                Box(modifier = Modifier.fillMaxSize().zIndex(60f)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.5f))
                            .clickable { showOutlineDrawer = false }
                    )
                    AnimatedVisibility(
                        visible = showOutlineDrawer,
                        enter = slideInHorizontally { -it } + fadeIn(),
                        exit = slideOutHorizontally { -it } + fadeOut(),
                        modifier = Modifier.fillMaxHeight().widthIn(max = 340.dp).align(Alignment.CenterStart)
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                            color = MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp),
                            tonalElevation = 6.dp,
                            shadowElevation = 12.dp
                        ) {
                            PdfOutlineDrawer(
                                outline = outline,
                                onClose = { showOutlineDrawer = false },
                                onPageClicked = { pageIndex ->
                                    showOutlineDrawer = false
                                    val frag = fragmentActivity?.supportFragmentManager?.fragments
                                        ?.firstOrNull { it is InkPdfViewerFragment } as? InkPdfViewerFragment
                                    frag?.gotoPage(pageIndex)
                                }
                            )
                        }
                    }
                }
            }
        }

        if (showAddBookmarkDialog && currentPageIndex != null) {
            val noteState = rememberTextFieldState()
            AlertDialog(
                onDismissRequest = { showAddBookmarkDialog = false },
                title = { Text(stringResource(R.string.title_add_bookmark)) },
                text = {
                    Column {
                        Text(stringResource(R.string.content_desc_page, (currentPageIndex ?: 0) + 1))
                        OutlinedTextField(
                            state = noteState,
                            label = { Text(stringResource(R.string.label_note_optional)) },
                            lineLimits = TextFieldLineLimits.SingleLine,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        effectiveViewModel?.addBookmark(currentPageIndex ?: 0, noteState.text.toString().ifEmpty { null })
                        showAddBookmarkDialog = false
                    }) { Text(stringResource(R.string.btn_save)) }
                },
                dismissButton = {
                    TextButton(onClick = { showAddBookmarkDialog = false }) { Text(stringResource(R.string.btn_cancel)) }
                }
            )
        }

        if (showBookmarksSheet) {
            ModalBottomSheet(onDismissRequest = { showBookmarksSheet = false }, sheetState = rememberModalBottomSheetState()) {
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                    Text(stringResource(R.string.title_bookmarks), style = MaterialTheme.typography.titleLarge)
                    if (bookmarks.isEmpty()) {
                        Text(stringResource(R.string.msg_no_bookmarks), modifier = Modifier.padding(top = 16.dp))
                    } else {
                        LazyColumn(modifier = Modifier.padding(top = 8.dp)) {
                            items(bookmarks, key = { it.pageIndex }) { bookmark ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val frag = fragmentActivity?.supportFragmentManager?.findFragmentByTag(fragmentTag) as? InkPdfViewerFragment
                                            frag?.scrollToPage(bookmark.pageIndex)
                                            showBookmarksSheet = false
                                        }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(stringResource(R.string.content_desc_page, bookmark.pageIndex + 1), fontWeight = FontWeight.Bold)
                                        if (!bookmark.note.isNullOrEmpty()) {
                                            Text(bookmark.note, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    IconButton(onClick = { effectiveViewModel?.deleteBookmark(bookmark.pageIndex) }) {
                                        Icon(painterResource(R.drawable.ic_m3_delete), contentDescription = stringResource(R.string.cd_delete_bookmark))
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
