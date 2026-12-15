package app.shilex.android.orb

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.Diag
import app.shilex.android.R
import app.shilex.android.control.ControlService
import app.shilex.android.ui.Accent
import app.shilex.android.ui.Muted
import app.shilex.android.ui.ShilexTheme
import app.shilex.android.ui.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Floating draggable mini-map window showing live directions over ANY screen on the phone.
 * Uses TYPE_APPLICATION_OVERLAY when "Display over other apps" is allowed, or falls back to
 * TYPE_ACCESSIBILITY_OVERLAY via [ControlService] so it works even without overlay permission.
 */
object MiniMapWindow {
    data class MapRoute(
        val destination: String,
        val mode: String = "driving",
        val url: String,
        val hasLocation: Boolean,
        val requestId: Long = System.currentTimeMillis(),
    )

    private val main = Handler(Looper.getMainLooper())
    private var host: OverlayHost? = null
    private var windowManager: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    private var activeWebView: WebView? = null
    private var expanded = false
    private var minimized = false

    private val _route = MutableStateFlow<MapRoute?>(null)
    val route: StateFlow<MapRoute?> = _route.asStateFlow()

    val isShowing: Boolean get() = host != null

    /** True if the app can draw the floating mini-map directly over any screen. */
    fun canShowOverlay(context: Context): Boolean =
        AndroidSettings.canDrawOverlays(context) || ControlService.instance != null

    fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Opens (or updates) the floating mini-map window with directions to [destination].
     * Returns true if the floating overlay is shown; false if neither overlay nor accessibility is available.
     */
    fun show(context: Context, destination: String, mode: String = "driving"): Boolean {
        val cleanDest = destination.trim()
        if (cleanDest.isEmpty()) return false
        val app = context.applicationContext
        if (!canShowOverlay(app)) return false

        val normalizedMode = normalizeMode(mode)
        val hasLoc = hasLocationPermission(app)
        val loc = if (hasLoc) bestLastKnownLocation(app) else null
        val url = buildDirectionsUrl(cleanDest, normalizedMode, loc?.latitude, loc?.longitude)
        val newRoute = MapRoute(cleanDest, normalizedMode, url, hasLoc)

        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { showOnMain(app, newRoute) }
        } else {
            showOnMain(app, newRoute)
        }
        return true
    }

    /** Re-checks GPS location after permission is granted and reloads the open mini-map route. */
    fun refreshLocation(context: Context) {
        val current = _route.value ?: return
        if (!isShowing) return
        show(context, current.destination, current.mode)
    }

    fun hide(context: Context? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { hideOnMain() }
        } else {
            hideOnMain()
        }
    }

    private fun showOnMain(app: Context, newRoute: MapRoute) {
        _route.value = newRoute
        if (host != null) {
            if (minimized) {
                minimized = false
                applyWindowSize(app)
            }
            Diag.i("minimap: updated destination")
            return
        }

        val useAppOverlay = AndroidSettings.canDrawOverlays(app)
        val accessibilityService = ControlService.instance
        val windowContext: Context = when {
            useAppOverlay -> app
            accessibilityService != null -> accessibilityService
            else -> return
        }
        val windowType = if (useAppOverlay) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val wm = windowContext.getSystemService(WindowManager::class.java)
        val metrics = windowContext.resources.displayMetrics
        val density = metrics.density
        expanded = false
        minimized = false
        val (w, h) = computeWindowSize(metrics.widthPixels, metrics.heightPixels, density, expanded = false, minimized = false)

        val p = WindowManager.LayoutParams(
            w,
            h,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((metrics.widthPixels - w) / 2).coerceAtLeast(0)
            y = (TOP_MARGIN_DP * density).roundToInt()
        }

        val themedContext = ContextThemeWrapper(windowContext, R.style.Theme_Shilex)
        val overlay = OverlayHost(themedContext) { hideOnMain() }
        overlay.open {
            val currentRoute by route.collectAsStateWithLifecycle()
            var isExpanded by remember { mutableStateOf(false) }
            var isMinimized by remember { mutableStateOf(false) }
            ShilexTheme {
                currentRoute?.let { activeRoute ->
                    MiniMapCard(
                        route = activeRoute,
                        expanded = isExpanded,
                        minimized = isMinimized,
                        onDrag = { dx, dy -> move(windowContext, dx, dy) },
                        onToggleMinimize = {
                            isMinimized = !isMinimized
                            minimized = isMinimized
                            applyWindowSize(windowContext)
                        },
                        onToggleExpand = {
                            if (isMinimized) {
                                isMinimized = false
                                minimized = false
                            } else {
                                isExpanded = !isExpanded
                                expanded = isExpanded
                            }
                            applyWindowSize(windowContext)
                        },
                        onOpenFullMaps = {
                            val intent = nativeNavigationIntent(app, activeRoute.destination, activeRoute.mode)
                            runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            hideOnMain()
                        },
                        onRequestLocation = {
                            runCatching {
                                app.startActivity(
                                    MiniMapActivity.locationPermissionIntent(app, activeRoute.destination, activeRoute.mode)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                        onClose = { hideOnMain() },
                        onWebViewCreated = { activeWebView = it },
                    )
                }
            }
        }

        runCatching { wm.addView(overlay.view, p) }
            .onSuccess {
                host = overlay
                windowManager = wm
                params = p
                Diag.i("minimap: shown (overlay=${if (useAppOverlay) "app" else "accessibility"})")
            }
            .onFailure {
                overlay.close()
                Diag.w("minimap: failed to attach (${it.javaClass.simpleName})")
            }
    }

    private fun hideOnMain() {
        val overlay = host ?: return
        val wm = windowManager
        host = null
        windowManager = null
        params = null
        _route.value = null
        runCatching {
            activeWebView?.stopLoading()
            activeWebView?.destroy()
        }
        activeWebView = null
        runCatching { wm?.removeView(overlay.view) }
        overlay.close()
        Diag.i("minimap: hidden")
    }

    private fun move(context: Context, dx: Int, dy: Int) {
        val p = params ?: return
        val wm = windowManager ?: return
        val view = host?.view ?: return
        val screen = context.resources.displayMetrics
        p.x = (p.x + dx).coerceIn(0, (screen.widthPixels - p.width).coerceAtLeast(0))
        p.y = (p.y + dy).coerceIn(0, (screen.heightPixels - p.height).coerceAtLeast(0))
        runCatching { wm.updateViewLayout(view, p) }
    }

    private fun applyWindowSize(context: Context) {
        val p = params ?: return
        val wm = windowManager ?: return
        val view = host?.view ?: return
        val metrics = context.resources.displayMetrics
        val (w, h) = computeWindowSize(metrics.widthPixels, metrics.heightPixels, metrics.density, expanded, minimized)
        p.width = w
        p.height = h
        p.x = p.x.coerceIn(0, (metrics.widthPixels - w).coerceAtLeast(0))
        p.y = p.y.coerceIn(0, (metrics.heightPixels - h).coerceAtLeast(0))
        runCatching { wm.updateViewLayout(view, p) }
    }

    private fun computeWindowSize(
        screenW: Int,
        screenH: Int,
        density: Float,
        expanded: Boolean,
        minimized: Boolean,
    ): Pair<Int, Int> {
        if (minimized) {
            val w = (MINIMIZED_WIDTH_DP * density).roundToInt().coerceAtMost((screenW * 0.85f).roundToInt())
            val h = (MINIMIZED_HEIGHT_DP * density).roundToInt()
            return w to h
        }
        val targetW = ((if (expanded) EXPANDED_WIDTH_DP else COMPACT_WIDTH_DP) * density).roundToInt()
        val targetH = ((if (expanded) EXPANDED_HEIGHT_DP else COMPACT_HEIGHT_DP) * density).roundToInt()
        val maxW = (screenW * 0.94f).roundToInt()
        val maxH = (screenH * 0.68f).roundToInt()
        return targetW.coerceAtMost(maxW) to targetH.coerceAtMost(maxH)
    }

    @SuppressLint("MissingPermission")
    fun bestLastKnownLocation(context: Context): Location? {
        if (!hasLocationPermission(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        return providers
            .mapNotNull { provider -> runCatching { lm.getLastKnownLocation(provider) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    /** Normalizes travel mode strings to one of driving, two_wheeler, walking, transit. */
    fun normalizeMode(mode: String?): String = when (mode?.trim()?.lowercase()) {
        "walk", "walking", "foot", "paidal" -> "walking"
        "bike", "two_wheeler", "two-wheeler", "twowheeler", "scooter", "motorcycle" -> "two_wheeler"
        "transit", "bus", "train", "metro", "public" -> "transit"
        else -> "driving"
    }

    fun modeLabel(mode: String): String = when (normalizeMode(mode)) {
        "walking" -> "Walking"
        "two_wheeler" -> "Two-wheeler"
        "transit" -> "Transit"
        else -> "Driving"
    }

    /** Google Maps Directions web URL that renders cleanly inside WebView without external redirects. */
    fun buildDirectionsUrl(destination: String, mode: String = "driving", originLat: Double? = null, originLng: Double? = null): String {
        val webMode = when (normalizeMode(mode)) {
            "walking" -> "walking"
            "transit" -> "transit"
            else -> "driving"
        }
        val dest = Uri.encode(destination.trim())
        val originPart = if (originLat != null && originLng != null) "&origin=$originLat,$originLng" else ""
        return "https://www.google.com/maps/dir/?api=1$originPart&destination=$dest&travelmode=$webMode"
    }

    /** Native Google Maps turn-by-turn navigation intent (with browser fallback if Maps isn't installed). */
    fun nativeNavigationIntent(context: Context, destination: String, mode: String = "driving"): Intent {
        val navMode = when (normalizeMode(mode)) {
            "walking" -> "w"
            "two_wheeler" -> "l"
            "transit" -> "r"
            else -> "d"
        }
        val navUri = Uri.parse("google.navigation:q=${Uri.encode(destination.trim())}&mode=$navMode")
        val mapsIntent = Intent(Intent.ACTION_VIEW, navUri).setPackage(MAPS_PACKAGE)
        if (context.packageManager.resolveActivity(mapsIntent, 0) != null) return mapsIntent
        return Intent(Intent.ACTION_VIEW, Uri.parse(buildDirectionsUrl(destination, mode)))
    }

    private const val MAPS_PACKAGE = "com.google.android.apps.maps"
    private const val TOP_MARGIN_DP = 56f
    private const val COMPACT_WIDTH_DP = 310f
    private const val COMPACT_HEIGHT_DP = 290f
    private const val EXPANDED_WIDTH_DP = 360f
    private const val EXPANDED_HEIGHT_DP = 450f
    private const val MINIMIZED_WIDTH_DP = 250f
    private const val MINIMIZED_HEIGHT_DP = 56f
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MiniMapCard(
    route: MiniMapWindow.MapRoute,
    expanded: Boolean,
    minimized: Boolean,
    onDrag: (Int, Int) -> Unit,
    onToggleMinimize: () -> Unit,
    onToggleExpand: () -> Unit,
    onOpenFullMaps: () -> Unit,
    onRequestLocation: () -> Unit,
    onClose: () -> Unit,
    onWebViewCreated: (WebView) -> Unit,
) {
    var progress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(route.requestId, route.url) {
        webViewRef?.loadUrl(route.url)
    }

    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxSize()
            .shadow(14.dp, shape)
            .clip(shape)
            .background(Surface, shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
    ) {
        // Draggable header bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .pointerInput(Unit) {
                    detectDragGestures { change, delta ->
                        change.consume()
                        onDrag(delta.x.roundToInt(), delta.y.roundToInt())
                    }
                }
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                Icons.Filled.Place,
                contentDescription = "Destination",
                tint = Accent,
                modifier = Modifier.size(18.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    route.destination,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!minimized) {
                    Text(
                        "${MiniMapWindow.modeLabel(route.mode)} · Drag to move",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        maxLines = 1,
                    )
                }
            }
            IconButton(
                onClick = onToggleMinimize,
                modifier = Modifier.size(36.dp).testTag("minimap_minimize_button"),
            ) {
                Icon(
                    if (minimized) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp,
                    contentDescription = if (minimized) "Restore map" else "Minimize map",
                    modifier = Modifier.size(20.dp),
                )
            }
            if (!minimized) {
                IconButton(
                    onClick = onOpenFullMaps,
                    modifier = Modifier.size(36.dp).testTag("minimap_navigate_button"),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "Start turn-by-turn navigation in Google Maps",
                        tint = Accent,
                        modifier = Modifier.size(19.dp),
                    )
                }
                IconButton(
                    onClick = { webViewRef?.reload() },
                    modifier = Modifier.size(36.dp).testTag("minimap_reload_button"),
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "Reload map",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(36.dp).testTag("minimap_close_button"),
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Close map",
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        if (!minimized) {
            if (progress in 1..99) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = Accent,
                )
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize().testTag("minimap_webview"),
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
                                    // Keep map inside the mini window; block external intent:// or Play Store bounces.
                                    if (scheme != "http" && scheme != "https") return true
                                    if (uri.host?.contains("play.google.com") == true) return true
                                    return false
                                }
                            }
                            loadUrl(route.url)
                            webViewRef = this
                            onWebViewCreated(this)
                        }
                    },
                )
            }

            // Compact footer bar for size toggle, full navigation & GPS prompt
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (!route.hasLocation) {
                    TextButton(
                        onClick = onRequestLocation,
                        modifier = Modifier.testTag("minimap_allow_gps_button"),
                    ) {
                        Text("Allow GPS", color = Accent, style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    TextButton(
                        onClick = onToggleExpand,
                        modifier = Modifier.testTag("minimap_resize_button"),
                    ) {
                        Text(if (expanded) "Compact" else "Bigger", color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                }
                TextButton(
                    onClick = onOpenFullMaps,
                    modifier = Modifier.testTag("minimap_open_maps_button"),
                ) {
                    Text("Start Navigation", color = Accent, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
