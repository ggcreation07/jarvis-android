package app.shilex.android.orb

import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.shilex.android.R

/**
 * A Compose view that can live in a window JARVIS adds over other apps. Compose needs a
 * lifecycle, saved-state owner, and view-model store owner, which an Activity normally provides;
 * this gives it its own, alive from [open] until [close]. [onBack] runs when Back is pressed in
 * a focusable window.
 */
class OverlayHost(context: Context, private val onBack: (() -> Unit)? = null) :
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private var opened = false
    private var closed = false
    private var backCallback: OnBackInvokedCallback? = null

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    val view: FrameLayout = object : FrameLayout(context) {
        init {
            setBackgroundColor(Color.TRANSPARENT)
            setWillNotDraw(true)
            elevation = 0f
            outlineProvider = null
            clipChildren = false
            clipToPadding = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                defaultFocusHighlightEnabled = false
            }
            if (onBack != null) {
                isFocusable = true
                isFocusableInTouchMode = true
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (onBack != null) {
                requestFocus()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerBackCallback()
                }
            }
        }

        override fun onDetachedFromWindow() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                unregisterBackCallback()
            }
            super.onDetachedFromWindow()
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun registerBackCallback() {
            if (backCallback != null) return
            val cb = OnBackInvokedCallback { onBack?.invoke() }
            runCatching {
                findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
                backCallback = cb
            }
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun unregisterBackCallback() {
            val cb = backCallback ?: return
            backCallback = null
            runCatching { findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb) }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && onBack != null) {
                if (event.action == KeyEvent.ACTION_DOWN) return true
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack.invoke()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    fun open(content: @Composable () -> Unit) {
        if (opened || closed) return
        opened = true
        runCatching { saved.performRestore(null) }
        runCatching { registry.currentState = Lifecycle.State.RESUMED }
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
        view.addView(
            ComposeView(view.context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                elevation = 0f
                outlineProvider = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    defaultFocusHighlightEnabled = false
                }
                setContent(content)
            },
        )
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching {
            if (registry.currentState != Lifecycle.State.DESTROYED) {
                registry.currentState = Lifecycle.State.DESTROYED
            }
        }
        runCatching { view.removeAllViews() }
        runCatching { store.clear() }
    }

    companion object {
        /**
         * Creates a display- and theme-backed Context safe for `TYPE_APPLICATION_OVERLAY` Compose
         * & TextureView hosts on Android 8–16 (prevents "Context not associated with a display" and
         * missing theme attribute crashes on MIUI/HyperOS/ColorOS/OneUI).
         */
        fun buildOverlayContext(base: Context): Context {
            val appCtx = base.applicationContext ?: base
            val visualCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val dm = appCtx.getSystemService(DisplayManager::class.java)
                    val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                    if (display != null) {
                        appCtx.createDisplayContext(display)
                            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                    } else {
                        appCtx
                    }
                }.getOrDefault(appCtx)
            } else {
                appCtx
            }
            return ContextThemeWrapper(visualCtx, R.style.Theme_Shilex)
        }
    }
}
