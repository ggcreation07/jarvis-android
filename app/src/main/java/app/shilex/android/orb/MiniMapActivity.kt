package app.shilex.android.orb

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.util.Rational
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.shilex.android.ui.Accent
import app.shilex.android.ui.Background
import app.shilex.android.ui.Muted
import app.shilex.android.ui.ShilexTheme
import app.shilex.android.ui.Surface

/**
 * Picture-in-Picture fallback map activity (when neither Display over other apps nor
 * Accessibility is enabled), and also handles requesting Location permission from the
 * floating [MiniMapWindow].
 */
class MiniMapActivity : ComponentActivity() {
    private var destination by mutableStateOf("")
    private var mode by mutableStateOf("driving")
    private var mapUrl by mutableStateOf("")
    private var inPip by mutableStateOf(false)
    private var gpsOnly by mutableStateOf(false)
    private var webView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        readIntent(intent)
        setContent {
            val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                if (gpsOnly) {
                    MiniMapWindow.refreshLocation(this)
                    finish()
                } else {
                    reloadUrl()
                }
            }
            LaunchedEffect(gpsOnly) {
                if (gpsOnly || !MiniMapWindow.hasLocationPermission(this@MiniMapActivity)) {
                    askLocation.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                }
            }
            if (!gpsOnly) {
                ShilexTheme {
                    MiniMapScreen(
                        destination = destination,
                        mode = mode,
                        url = mapUrl,
                        inPip = inPip,
                        canOverlay = MiniMapWindow.canShowOverlay(this),
                        onEnterPip = ::enterSmallWindow,
                        onOpenOverlaySettings = {
                            startActivity(
                                Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        },
                        onOpenFullMaps = {
                            startActivity(MiniMapWindow.nativeNavigationIntent(this, destination, mode))
                            finish()
                        },
                        onClose = { finish() },
                        onWebViewCreated = { webView = it },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readIntent(intent)
        webView?.loadUrl(mapUrl)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!gpsOnly && !inPip) enterSmallWindow()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    override fun onDestroy() {
        runCatching {
            webView?.stopLoading()
            webView?.destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun readIntent(intent: Intent?) {
        gpsOnly = intent?.getBooleanExtra(EXTRA_REQUEST_GPS_ONLY, false) == true
        destination = intent?.getStringExtra(EXTRA_DESTINATION).orEmpty()
        mode = MiniMapWindow.normalizeMode(intent?.getStringExtra(EXTRA_MODE))
        reloadUrl()
    }

    private fun reloadUrl() {
        val loc = MiniMapWindow.bestLastKnownLocation(this)
        mapUrl = MiniMapWindow.buildDirectionsUrl(destination, mode, loc?.latitude, loc?.longitude)
        webView?.loadUrl(mapUrl)
    }

    private fun enterSmallWindow() {
        if (MiniMapWindow.canShowOverlay(this)) {
            MiniMapWindow.show(this, destination, mode)
            finish()
            return
        }
        runCatching {
            val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(10, 11))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setAutoEnterEnabled(true)
            }
            enterPictureInPictureMode(builder.build())
        }
    }

    companion object {
        private const val EXTRA_DESTINATION = "destination"
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_REQUEST_GPS_ONLY = "request_gps_only"

        fun intent(context: Context, destination: String, mode: String = "driving"): Intent =
            Intent(context, MiniMapActivity::class.java)
                .putExtra(EXTRA_DESTINATION, destination)
                .putExtra(EXTRA_MODE, mode)

        fun locationPermissionIntent(context: Context, destination: String, mode: String = "driving"): Intent =
            intent(context, destination, mode).putExtra(EXTRA_REQUEST_GPS_ONLY, true)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MiniMapScreen(
    destination: String,
    mode: String,
    url: String,
    inPip: Boolean,
    canOverlay: Boolean,
    onEnterPip: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenFullMaps: () -> Unit,
    onClose: () -> Unit,
    onWebViewCreated: (WebView) -> Unit,
) {
    var progress by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().background(Background)) {
        if (!inPip) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Surface)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.Place, contentDescription = null, tint = Accent, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f)) {
                    Text(destination, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${MiniMapWindow.modeLabel(mode)} directions", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                TextButton(
                    onClick = onEnterPip,
                    modifier = Modifier.testTag("pip_map_button"),
                ) {
                    Text("Small window", color = Accent)
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp).testTag("pip_map_close_button"),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Close")
                }
            }
        }

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Accent,
            )
        }

        Box(Modifier.fillMaxWidth().weight(1f)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.setGeolocationEnabled(true)
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        webChromeClient = object : WebChromeClient() {
                            override fun onGeolocationPermissionsShowPrompt(
                                origin: String?,
                                callback: GeolocationPermissions.Callback?,
                            ) {
                                callback?.invoke(origin, true, false)
                            }

                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val uri = request?.url ?: return false
                                val scheme = uri.scheme?.lowercase().orEmpty()
                                if (scheme != "http" && scheme != "https") return true
                                if (uri.host?.contains("play.google.com") == true) return true
                                return false
                            }
                        }
                        loadUrl(url)
                        onWebViewCreated(this)
                    }
                },
            )
        }

        if (!inPip) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Surface)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!canOverlay) {
                    TextButton(
                        onClick = onOpenOverlaySettings,
                        modifier = Modifier.testTag("pip_enable_overlay_button"),
                    ) {
                        Text("Float over any app", color = Muted)
                    }
                }
                Box(Modifier.weight(1f))
                Button(
                    onClick = onOpenFullMaps,
                    modifier = Modifier.testTag("pip_start_navigation_button"),
                ) {
                    Text("Start Navigation")
                }
            }
        }
    }
}
