package org.sovereigntv.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.sovereigntv.policy.CastProtocol
import org.sovereigntv.policy.PinLockoutPolicy

/**
 * Draws instant system-level enforcement overlays via `TYPE_ACCESSIBILITY_OVERLAY`.
 *
 * Pattern learned from `tv-hero`: calling `startActivity()` from a background service
 * right after pressing Home is delayed by Android TV (~5s), whereas accessibility overlays
 * appear immediately with zero flicker and work even when stock Google TV resists replacing Home.
 */
class OverlayController(
    private val context: Context,
    private val windowManager: WindowManager,
) {
    private var activeOverlay: View? = null
    private var consecutivePinFailures: Int = 0
    private var lockoutUntilEpochMs: Long = 0L

    fun dismiss() {
        val view = activeOverlay ?: return
        runCatching { windowManager.removeView(view) }
        activeOverlay = null
    }

    /** Full-screen 10-foot card for apps configured as `GuestAppPolicy.CastOnly`. */
    fun showCastOnlyOverlay(
        packageName: String,
        protocols: Set<CastProtocol>,
        requirePairingPin: Boolean,
        onBackHome: () -> Unit,
    ) {
        val protocolLabel = protocols.joinToString(" · ") { protocol ->
            when (protocol) {
                CastProtocol.GOOGLE_CAST -> "Google Cast"
                CastProtocol.DIAL -> "DIAL"
                CastProtocol.AIR_PLAY -> "AirPlay"
                CastProtocol.F_CAST -> "FCast"
            }
        }

        val root = createFullScreenCard(
            title = "Cast Only in Guest Mode",
            subtitle = "To keep household history private, $packageName cannot be browsed directly on this TV.\n\n" +
                "Open it on your own phone and cast via: $protocolLabel" +
                if (requirePairingPin) "\n\nPairing PIN required on screen." else "",
            accentColor = Color.parseColor("#3B82F6"),
            primaryLabel = "Back to Home",
            onPrimary = {
                dismiss()
                onBackHome()
            },
        )
        show(root, focusable = true)
    }

    /** Full-screen card for denied/blocked apps (or locked/curfew state). */
    fun showBlockedOverlay(
        packageName: String,
        reason: String,
        onBackHome: () -> Unit,
    ) {
        val root = createFullScreenCard(
            title = "App Restricted",
            subtitle = "$packageName is not available right now ($reason).",
            accentColor = Color.parseColor("#EF4444"),
            primaryLabel = "Back to Home",
            onPrimary = {
                dismiss()
                onBackHome()
            },
        )
        show(root, focusable = true)
    }

    /** Compact top-right badge reminding guests which profile is pinned. */
    fun showLockedProfileBanner(profileLabel: String) {
        val pill = TextView(context).apply {
            text = "Guest Profile Locked: $profileLabel"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(28, 14, 28, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC111827"))
                cornerRadius = 999f
                setStroke(2, Color.parseColor("#60A5FA"))
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 32
            y = 28
        }
        dismiss()
        runCatching {
            windowManager.addView(pill, params)
            activeOverlay = pill
        }
    }

    /**
     * D-Pad PIN gate with exponential lockout (`1m → 2m → 4m → 5m`) learned from `family-home-tv`.
     * Note: tightening rules (Lock, End Guest Mode) never calls this gate.
     */
    fun verifyAdminPinAttempt(expectedPin: String, enteredPin: String, nowEpochMs: Long): PinResult {
        if (nowEpochMs < lockoutUntilEpochMs) {
            val remainingSeconds = ((lockoutUntilEpochMs - nowEpochMs) + 999L) / 1000L
            return PinResult.LockedOut(remainingSeconds)
        }
        if (enteredPin == expectedPin) {
            consecutivePinFailures = 0
            lockoutUntilEpochMs = 0L
            return PinResult.Unlocked
        }
        consecutivePinFailures += 1
        val lockoutMinutes = PinLockoutPolicy.lockoutMinutesForFailures(consecutivePinFailures)
        if (lockoutMinutes > 0) {
            lockoutUntilEpochMs = nowEpochMs + lockoutMinutes * 60_000L
            return PinResult.LockedOut(lockoutMinutes * 60L)
        }
        return PinResult.WrongPin(consecutivePinFailures)
    }

    private fun createFullScreenCard(
        title: String,
        subtitle: String,
        accentColor: Int,
        primaryLabel: String,
        onPrimary: () -> Unit,
    ): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E60B0E14"))
            setPadding(96, 64, 96, 64)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(64, 56, 64, 56)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF141923"))
                cornerRadius = 32f
                setStroke(3, accentColor)
            }
        }

        val titleView = TextView(context).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val subtitleView = TextView(context).apply {
            text = subtitle
            setTextColor(Color.parseColor("#FFB8C0CC"))
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 36)
        }

        val button = Button(context).apply {
            text = primaryLabel
            setTextColor(Color.WHITE)
            textSize = 16f
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(accentColor)
                cornerRadius = 999f
            }
            setPadding(48, 20, 48, 20)
            setOnClickListener { onPrimary() }
        }

        card.addView(titleView)
        card.addView(subtitleView)
        card.addView(button)
        container.addView(card)
        button.post { button.requestFocus() }
        return container
    }

    private fun show(view: View, focusable: Boolean) {
        val flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        )
        dismiss()
        runCatching {
            windowManager.addView(view, params)
            activeOverlay = view
        }
    }
}

sealed interface PinResult {
    data object Unlocked : PinResult
    data class WrongPin(val attempts: Int) : PinResult
    data class LockedOut(val remainingSeconds: Long) : PinResult
}
