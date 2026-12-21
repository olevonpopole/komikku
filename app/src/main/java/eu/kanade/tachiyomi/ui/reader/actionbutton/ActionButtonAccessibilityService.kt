package eu.kanade.tachiyomi.ui.reader.actionbutton

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import java.lang.ref.WeakReference

/**
 * KMK: Accessibility service that sees hardware key events before the system policy and apps.
 * Some vendor side buttons (e.g. Honor's shortcut button) never reach regular apps, so this
 * forwards them to the open reader. It does nothing while no reader is in the foreground.
 */
class ActionButtonAccessibilityService : AccessibilityService() {

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val reader = activeReader?.get() ?: return false
        return reader.handleActionButtonServiceKey(event)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    companion object {
        @Volatile
        var activeReader: WeakReference<ReaderActivity>? = null
    }
}
