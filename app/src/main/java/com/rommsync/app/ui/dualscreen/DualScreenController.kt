package com.rommsync.app.ui.dualscreen

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Drives the second screen on dual-display handhelds such as the AYN Thor.
 *
 * When [enabled] and a secondary display is attached, a [Presentation] hosting Compose
 * [content] is shown on it for as long as the activity is started. The main screen keeps full
 * navigation; the companion shows always-visible controls (Sync Now, live queue, conflicts).
 *
 * The Thor exposes its bottom panel as a secondary display, the same way dual-screen 3DS/DS
 * emulators reach it, so no vendor SDK is needed. On single-screen devices this does nothing.
 */
class DualScreenController(
    private val activity: ComponentActivity,
    private val content: @Composable () -> Unit,
) : DefaultLifecycleObserver {

    private val displayManager = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private var presentation: Presentation? = null
    private var started = false
    private var enabled = false

    private val _active = MutableStateFlow(false)
    /** True while the companion panel is visible on a second screen. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _secondaryAvailable = MutableStateFlow(false)
    /** True when the device has a second display (used to show the setting only where it matters). */
    val secondaryAvailable: StateFlow<Boolean> = _secondaryAvailable.asStateFlow()

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) = refresh()
    }

    init {
        activity.lifecycle.addObserver(this)
    }

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        refresh()
    }

    override fun onStart(owner: LifecycleOwner) {
        started = true
        displayManager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        refresh()
    }

    override fun onStop(owner: LifecycleOwner) {
        started = false
        displayManager.unregisterDisplayListener(listener)
        dismiss()
    }

    private fun secondaryDisplay(): Display? {
        val presentationDisplays = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        return presentationDisplays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.state != Display.STATE_OFF }
            ?: displayManager.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.state != Display.STATE_OFF && (it.flags and Display.FLAG_PRESENTATION) != 0 }
    }

    private fun refresh() {
        val display = secondaryDisplay()
        _secondaryAvailable.value = display != null
        if (!started || !enabled || display == null) { dismiss(); return }
        if (presentation?.display?.displayId == display.displayId && presentation?.isShowing == true) return
        dismiss()
        try {
            presentation = CompanionPresentation(activity, display, content).also { it.show() }
            _active.value = true
        } catch (e: WindowManager.InvalidDisplayException) {
            Log.w(TAG, "Secondary display went away", e)
            _active.value = false
        } catch (e: WindowManager.BadTokenException) {
            Log.w(TAG, "Cannot show companion on display ${display.displayId}", e)
            _active.value = false
        }
    }

    private fun dismiss() {
        presentation?.dismiss()
        presentation = null
        _active.value = false
    }

    private class CompanionPresentation(
        private val activity: ComponentActivity,
        display: Display,
        private val content: @Composable () -> Unit,
    ) : Presentation(activity, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            // Share the activity's lifecycle/ViewModels so both screens show the same state.
            window?.decorView?.let { decor ->
                decor.setViewTreeLifecycleOwner(activity)
                decor.setViewTreeViewModelStoreOwner(activity)
                decor.setViewTreeSavedStateRegistryOwner(activity)
            }
            setContentView(ComposeView(context).apply {
                setContent { CompositionLocalProvider(LocalViewModelStoreOwner provides activity) { content() } }
            })
        }
    }

    private companion object { const val TAG = "DualScreen" }
}
