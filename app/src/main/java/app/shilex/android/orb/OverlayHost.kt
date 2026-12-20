package app.shilex.android.orb

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.KeyEvent
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * A Compose view that can live in a window JARVIS adds over other apps. Compose needs a
 * lifecycle and a saved-state owner, which an Activity normally provides; this gives it its
 * own, alive from [open] until [close]. [onBack] runs when Back is pressed in a focusable window.
 */
class OverlayHost(context: Context, private val onBack: (() -> Unit)? = null) : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    private var backCallback: OnBackInvokedCallback? = null

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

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
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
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
        registry.currentState = Lifecycle.State.DESTROYED
        view.removeAllViews()
    }
}
