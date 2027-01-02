package org.sovereigntv.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.sovereigntv.policy.CastProtocol
import org.sovereigntv.policy.FamilyChore
import org.sovereigntv.policy.FamilyDashboardSnapshot
import org.sovereigntv.policy.PinLockoutPolicy
import org.sovereigntv.policy.ThermostatState

/**
 * Draws instant system-level enforcement overlays via `TYPE_ACCESSIBILITY_OVERLAY`.
 *
 * Includes `CastOnly`, `Blocked`, `LockedProfile` banner, and a 10-foot D-Pad Admin PIN pad
 * verifying against [org.sovereigntv.policy.AdminPinStore] with exponential lockout
 * (`1m -> 2m -> 4m -> 5m`) via [PinLockoutPolicy].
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
        try {
            windowManager.removeView(view)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Overlay view already detached", e)
        }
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

    /** Full-screen card for denied/blocked apps (or locked/curfew/unset-PIN state). */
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

    /** Floats the Skylight Family Dashboard over any foreground app (Music Mode). */
    fun showDashboardOverlay(
        snapshot: FamilyDashboardSnapshot,
        onToggleChore: (FamilyChore) -> Unit,
        onClose: () -> Unit,
        thermostatState: ThermostatState? = null,
        onAdjustThermostat: ((Double) -> Unit)? = null,
    ) = show(
        DashboardOverlayView.buildMusicModeOverlay(context, snapshot, onToggleChore, onClose, thermostatState, onAdjustThermostat),
        focusable = true,
    )

    /** Displays a compact top-right Camera PiP card that auto-dismisses after [autoDismissMs]. */
    fun showCameraPipOverlay(entityId: String, jpegBytes: ByteArray?, autoDismissMs: Long = 30_000L) {
        val pip = SmartHomeOverlayView.buildCameraPipOverlay(context, entityId, jpegBytes, ::dismiss)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 32; y = 32 }
        dismiss()
        try {
            windowManager.addView(pip, params)
            activeOverlay = pip
            pip.postDelayed({ if (activeOverlay === pip) dismiss() }, autoDismissMs)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to attach Camera PiP overlay", e)
        }
    }

    /** Displays the chore-gated access overlay with D-Pad check-off and Admin PIN override. */
    fun showFinishChoresOverlay(
        packageName: String,
        assignee: String,
        remainingChores: List<FamilyChore>,
        onToggleChore: (FamilyChore) -> Unit,
        onAdminOverride: () -> Unit,
        onBackHome: () -> Unit,
    ) = show(
        DashboardOverlayView.buildFinishChoresOverlay(
            context, packageName, assignee, remainingChores, onToggleChore, onAdminOverride, onBackHome,
        ),
        focusable = true,
    )

    /** Compact top-right badge reminding guests which profile is pinned. */
    fun showLockedProfileBanner(profileLabel: String) {
        val pill = TextView(context).apply {
            text = "Guest Profile Locked: $profileLabel"; setTextColor(Color.WHITE); textSize = 14f
            typeface = Typeface.DEFAULT_BOLD; setPadding(28, 14, 28, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC111827")); cornerRadius = 999f; setStroke(2, Color.parseColor("#60A5FA"))
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 32; y = 28 }
        dismiss()
        try {
            windowManager.addView(pill, params); activeOverlay = pill
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to attach locked profile banner", e)
        }
    }

    /**
     * 10-foot D-Pad navigable Admin PIN pad overlay supporting 4..8 digit salted PBKDF2 PINs.
     * Enforces [PinLockoutPolicy] (1m -> 2m -> 4m -> 5m) via [verifyAdminPinAttempt].
     */
    fun showAdminPinPadOverlay(
        title: String,
        subtitle: String,
        pinVerifier: (String) -> Boolean,
        onUnlocked: () -> Unit,
        onCancel: () -> Unit,
    ) {
        val entered = StringBuilder()
        val accent = Color.parseColor("#F59E0B")

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#EE0B0E14")); setPadding(72, 36, 72, 36)
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 32, 48, 32)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF141923")); cornerRadius = 28f; setStroke(3, accent)
            }
        }
        val titleView = TextView(context).apply {
            text = title; setTextColor(Color.WHITE); textSize = 24f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }
        val subtitleView = TextView(context).apply {
            text = subtitle; setTextColor(Color.parseColor("#FFB8C0CC")); textSize = 15f; gravity = Gravity.CENTER; setPadding(0, 8, 0, 14)
        }
        val pinDisplay = TextView(context).apply {
            text = formatPinMask(0); setTextColor(Color.WHITE); textSize = 24f; typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER; setPadding(0, 6, 0, 6)
        }
        val statusView = TextView(context).apply {
            text = "Enter 4–8 digit Admin PIN and press OK"; setTextColor(Color.parseColor("#FFFDE293")); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, 4, 0, 14)
        }

        fun submitAttempt() {
            val attempt = entered.toString()
            if (attempt.length < 4) {
                statusView.text = "PIN must be at least 4 digits"
                statusView.setTextColor(Color.parseColor("#FFF28B82"))
                return
            }
            entered.clear()
            pinDisplay.text = formatPinMask(0)
            when (val result = verifyAdminPinAttempt(attempt, System.currentTimeMillis(), pinVerifier)) {
                PinResult.Unlocked -> {
                    dismiss()
                    onUnlocked()
                }
                is PinResult.WrongPin -> {
                    statusView.text = "Incorrect PIN (attempt ${result.attempts}/3)"
                    statusView.setTextColor(Color.parseColor("#FFF28B82"))
                }
                is PinResult.LockedOut -> {
                    val mins = result.remainingSeconds / 60
                    val secs = result.remainingSeconds % 60
                    statusView.text = "PIN locked out for ${mins}m ${secs}s"
                    statusView.setTextColor(Color.parseColor("#FFF28B82"))
                }
            }
        }

        card.addView(titleView)
        card.addView(subtitleView)
        card.addView(pinDisplay)
        card.addView(statusView)

        var firstKeyButton: Button? = null
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("Clear", "0", "OK"),
        )
        for (rowLabels in rows) {
            val rowLayout = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, 5, 0, 5)
            }
            for (label in rowLabels) {
                val btn = createPadButton(label) {
                    when (label) {
                        "Clear" -> {
                            entered.clear()
                            pinDisplay.text = formatPinMask(0)
                        }
                        "OK" -> submitAttempt()
                        else -> if (entered.length < MAX_PIN_LENGTH) {
                            entered.append(label.first())
                            pinDisplay.text = formatPinMask(entered.length)
                        }
                    }
                }
                if (firstKeyButton == null) firstKeyButton = btn
                rowLayout.addView(btn)
            }
            card.addView(rowLayout)
        }

        val cancelBtn = createPadButton("Cancel") {
            dismiss()
            onCancel()
        }
        card.addView(cancelBtn)

        container.addView(card)
        show(container, focusable = true)
        firstKeyButton?.post { firstKeyButton.requestFocus() }
    }

    /**
     * D-Pad PIN gate with exponential lockout (`1m -> 2m -> 4m -> 5m`) learned from `family-home-tv`.
     * Note: tightening rules (Lock, End Guest Mode) never calls this gate.
     */
    fun verifyAdminPinAttempt(
        enteredPin: String,
        nowEpochMs: Long,
        pinVerifier: (String) -> Boolean,
    ): PinResult {
        if (nowEpochMs < lockoutUntilEpochMs) {
            val remainingSeconds = ((lockoutUntilEpochMs - nowEpochMs) + 999L) / 1000L
            return PinResult.LockedOut(remainingSeconds)
        }
        if (pinVerifier(enteredPin)) {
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

    private fun createPadButton(label: String, onClick: () -> Unit): Button =
        Button(context).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 16f
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF252D3D"))
                cornerRadius = 16f
                setStroke(2, Color.parseColor("#FF3B475E"))
            }
            layoutParams = LinearLayout.LayoutParams(128, 60).apply {
                setMargins(8, 4, 8, 4)
            }
            setOnClickListener { onClick() }
        }

    private fun formatPinMask(filled: Int): String =
        if (filled == 0) "○  ○  ○  ○" else "● ".repeat(filled).trim()

    private fun createFullScreenCard(
        title: String,
        subtitle: String,
        accentColor: Int,
        primaryLabel: String,
        onPrimary: () -> Unit,
    ): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E60B0E14")); setPadding(96, 64, 96, 64)
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(64, 56, 64, 56)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF141923")); cornerRadius = 32f; setStroke(3, accentColor)
            }
        }
        val titleView = TextView(context).apply {
            text = title; setTextColor(Color.WHITE); textSize = 28f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }
        val subtitleView = TextView(context).apply {
            text = subtitle; setTextColor(Color.parseColor("#FFB8C0CC")); textSize = 18f; gravity = Gravity.CENTER; setPadding(0, 24, 0, 36)
        }
        val button = Button(context).apply {
            text = primaryLabel; setTextColor(Color.WHITE); textSize = 16f; isFocusable = true; isFocusableInTouchMode = true
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = 999f }
            setPadding(48, 20, 48, 20); setOnClickListener { onPrimary() }
        }
        card.addView(titleView); card.addView(subtitleView); card.addView(button)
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
        try {
            windowManager.addView(view, params)
            activeOverlay = view
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to attach enforcement overlay", e)
        }
    }

    companion object {
        private const val TAG = "OverlayController"
        private const val MAX_PIN_LENGTH = 8
    }
}

sealed interface PinResult {
    data object Unlocked : PinResult
    data class WrongPin(val attempts: Int) : PinResult
    data class LockedOut(val remainingSeconds: Long) : PinResult
}
