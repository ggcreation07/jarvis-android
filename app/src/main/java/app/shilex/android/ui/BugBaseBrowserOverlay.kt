package app.shilex.android.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.shilex.android.bugbounty.BugBaseWebSync

/**
 * Full-screen in-app BugBase browser so the user can log into BugBase (`https://bugbase.ai/`)
 * directly inside JARVIS and sync any open program's visible scope rules with one tap.
 *
 * Security invariants:
 * - User authenticates directly in Android WebView; JARVIS never reads passwords, cookies, or tokens.
 * - Restricts navigation to HTTPS non-internal URLs via [BugBaseWebSync.isAllowedWebViewUrl].
 * - "Sync This Page Scope" only reads `document.title`, `location.href`, and `document.body.innerText`.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BugBaseBrowserOverlay(
    initialUrl: String,
    onClose: () -> Unit,
    onSyncVisiblePage: (title: String, url: String, visibleText: String) -> Unit,
) {
    val context = LocalContext.current
    val safeStartUrl = remember(initialUrl) {
        BugBaseWebSync.normalizeAndValidateUrl(initialUrl).getOrDefault(BugBaseWebSync.DEFAULT_BUGBASE_URL)
    }

    var currentUrl by remember { mutableStateOf(safeStartUrl) }
    var pageTitle by remember { mutableStateOf("BugBase") }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var showUrlEditor by remember { mutableStateOf(false) }
    var urlInput by remember(safeStartUrl) { mutableStateOf(safeStartUrl) }
    var feedbackMessage by remember { mutableStateOf("") }

    val webView = remember {
        WebView(context).apply {
            val view = this
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
                builtInZoomControls = true
                displayZoomControls = false
            }
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(view, true)
            }
        }
    }

    DisposableEffect(webView) {
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                loadProgress = newProgress
                isLoading = newProgress in 1..99
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) pageTitle = title
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString().orEmpty()
                if (BugBaseWebSync.isAllowedWebViewUrl(target)) return false
                feedbackMessage = "Blocked non-HTTPS or local URL for safety."
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    urlInput = url
                }
                isLoading = true
                canGoBack = view?.canGoBack() == true
                canGoForward = view?.canGoForward() == true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    urlInput = url
                }
                isLoading = false
                canGoBack = view?.canGoBack() == true
                canGoForward = view?.canGoForward() == true
            }
        }
        webView.loadUrl(safeStartUrl)
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    BackHandler {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            onClose()
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("bugbase_browser_close_button"),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close BugBase browser")
                    }
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "HTTPS connection",
                        tint = Accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pageTitle.ifBlank { "BugBase" },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = currentUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { if (webView.canGoBack()) webView.goBack() },
                        enabled = canGoBack,
                        modifier = Modifier.testTag("bugbase_browser_back_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back page")
                    }
                    IconButton(
                        onClick = { if (webView.canGoForward()) webView.goForward() },
                        enabled = canGoForward,
                        modifier = Modifier.testTag("bugbase_browser_forward_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward page")
                    }
                    IconButton(
                        onClick = { webView.reload() },
                        modifier = Modifier.testTag("bugbase_browser_reload_button"),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reload page")
                    }
                    IconButton(
                        onClick = { openHttpsUrl(context, currentUrl) },
                        modifier = Modifier.testTag("bugbase_browser_external_button"),
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Open in external browser")
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { showUrlEditor = !showUrlEditor },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (showUrlEditor) "Hide URL" else "Edit URL")
                    }
                    TextButton(
                        onClick = {
                            feedbackMessage = ""
                            webView.loadUrl(BugBaseWebSync.DEFAULT_BUGBASE_URL)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("BugBase Home")
                    }
                }

                if (showUrlEditor) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            label = { Text("BugBase HTTPS URL") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bugbase_browser_url_input"),
                        )
                        Button(
                            onClick = {
                                BugBaseWebSync.normalizeAndValidateUrl(urlInput).fold(
                                    onSuccess = { valid ->
                                        feedbackMessage = ""
                                        showUrlEditor = false
                                        webView.loadUrl(valid)
                                    },
                                    onFailure = { err ->
                                        feedbackMessage = err.message ?: "Invalid HTTPS URL."
                                    },
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Go") }
                    }
                }

                if (isLoading) {
                    LinearProgressIndicator(
                        progress = { (loadProgress.coerceIn(5, 100)) / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                    )
                } else {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = { webView },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = feedbackMessage.ifBlank {
                            "Log in yourself on BugBase, open any program page, then tap Sync to import its visible scope."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (feedbackMessage.isNotBlank()) Accent else Muted,
                    )
                    Button(
                        onClick = {
                            feedbackMessage = "Reading visible scope from current page..."
                            webView.evaluateJavascript(BugBaseWebSync.READ_VISIBLE_PAGE_JS) { raw ->
                                BugBaseWebSync.parseBrowserExtractionJson(raw.orEmpty()).fold(
                                    onSuccess = { extracted ->
                                        onSyncVisiblePage(extracted.title, extracted.url, extracted.visibleText)
                                    },
                                    onFailure = { err ->
                                        feedbackMessage = err.message ?: "Could not sync page yet."
                                    },
                                )
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("bugbase_browser_sync_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Sync This Page Scope to JARVIS")
                    }
                }
            }
        }
    }
}
