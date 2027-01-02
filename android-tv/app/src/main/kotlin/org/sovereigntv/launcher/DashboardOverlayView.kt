package org.sovereigntv.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.sovereigntv.policy.CalendarEvent
import org.sovereigntv.policy.FamilyChore
import org.sovereigntv.policy.FamilyDashboardSnapshot
import org.sovereigntv.policy.ThermostatState
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Builds 10-foot `TYPE_ACCESSIBILITY_OVERLAY` views that float cleanly over any foreground app
 * (e.g., Spotify / music playback continues uninterrupted underneath):
 * 1. [buildMusicModeOverlay] — Skylight-style clock, today's schedule, and D-Pad chore checkboxes.
 * 2. [buildFinishChoresOverlay] — Chore-gated access prompt with D-Pad check-off & Admin PIN override.
 */
object DashboardOverlayView {
    fun buildMusicModeOverlay(
        context: Context,
        snapshot: FamilyDashboardSnapshot,
        onToggleChore: (FamilyChore) -> Unit,
        onClose: () -> Unit,
        thermostatState: ThermostatState? = null,
        onAdjustThermostat: ((Double) -> Unit)? = null,
    ): View {
        val now = LocalDateTime.now()
        val timeText = now.format(DateTimeFormatter.ofPattern("h:mm a"))
        val dateText = now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EB0A0D12"))
            setPadding(56, 36, 56, 36)
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 24)
        }
        val clockCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        clockCol.addView(label(context, timeText, 38f, Color.WHITE, bold = true))
        clockCol.addView(label(context, "$dateText · Music Mode (playback continues underneath)", 16f, Color.parseColor("#8AB4F8")))

        val closeBtn = pillButton(context, "Close Overlay", Color.parseColor("#3B82F6"), onClose)
        header.addView(clockCol)
        if (thermostatState != null && onAdjustThermostat != null) {
            header.addView(SmartHomeOverlayView.buildThermostatTile(context, thermostatState, onAdjustThermostat))
        }
        header.addView(closeBtn)
        root.addView(header)

        val columns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        columns.addView(buildSchedulePanel(context, snapshot.events))
        columns.addView(buildChoresPanel(context, snapshot.chores, onToggleChore))
        root.addView(columns)

        closeBtn.post { closeBtn.requestFocus() }
        return root
    }

    fun buildFinishChoresOverlay(
        context: Context,
        packageName: String,
        assignee: String,
        remainingChores: List<FamilyChore>,
        onToggleChore: (FamilyChore) -> Unit,
        onAdminOverride: () -> Unit,
        onBackHome: () -> Unit,
    ): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#EE0B0E14"))
            setPadding(72, 40, 72, 40)
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 36, 48, 36)
            background = cardDrawable("#FF141923", Color.parseColor("#F59E0B"))
        }
        card.addView(label(context, "Finish Chores First ($assignee)", 26f, Color.WHITE, bold = true))
        card.addView(
            label(
                context,
                "$packageName unlocks automatically once these ${remainingChores.size} chore(s) are checked off:",
                16f,
                Color.parseColor("#FFB8C0CC"),
            ).apply { setPadding(0, 10, 0, 20) },
        )

        var firstFocusable: Button? = null
        val listLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (chore in remainingChores.take(6)) {
            val btn = choreButton(context, chore, onToggleChore)
            if (firstFocusable == null) firstFocusable = btn
            listLayout.addView(btn)
        }
        card.addView(listLayout)

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 0)
        }
        val pinBtn = pillButton(context, "Admin PIN Override", Color.parseColor("#F59E0B"), onAdminOverride)
        val homeBtn = pillButton(context, "Back to Home", Color.parseColor("#374151"), onBackHome)
        actions.addView(pinBtn)
        actions.addView(homeBtn)
        card.addView(actions)
        root.addView(card)

        (firstFocusable ?: homeBtn).post { (firstFocusable ?: homeBtn).requestFocus() }
        return root
    }

    private fun buildSchedulePanel(context: Context, events: List<CalendarEvent>): View {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            background = cardDrawable("#FF141821", Color.parseColor("#FF252D3D"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.3f).apply {
                setMargins(0, 0, 20, 0)
            }
        }
        panel.addView(label(context, "Family Schedule", 20f, Color.WHITE, bold = true).apply { setPadding(0, 0, 0, 12) })
        if (events.isEmpty()) {
            panel.addView(label(context, "No events scheduled yet.", 15f, Color.parseColor("#FFB8C0CC")))
            return panel
        }
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (ev in events.take(10)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 10, 16, 10)
                background = cardDrawable("#FF1E2533", parseColorOrBlue(ev.colorHex))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, 0, 0, 10) }
            }
            val range = "${formatTime(ev.startEpochMs)} – ${formatTime(ev.endEpochMs)}"
            row.addView(label(context, "${ev.member}: ${ev.title}", 16f, Color.WHITE, bold = true))
            row.addView(label(context, range, 13f, Color.parseColor("#FFB8C0CC")))
            content.addView(row)
        }
        panel.addView(ScrollView(context).apply { addView(content) })
        return panel
    }

    private fun buildChoresPanel(
        context: Context,
        chores: List<FamilyChore>,
        onToggleChore: (FamilyChore) -> Unit,
    ): View {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            background = cardDrawable("#FF141821", Color.parseColor("#FF252D3D"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        panel.addView(label(context, "Chores (Press OK to Check Off)", 20f, Color.WHITE, bold = true).apply { setPadding(0, 0, 0, 12) })
        if (chores.isEmpty()) {
            panel.addView(label(context, "All clear — no chores assigned.", 15f, Color.parseColor("#81C995")))
            return panel
        }
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (chore in chores.take(10)) {
            content.addView(choreButton(context, chore, onToggleChore))
        }
        panel.addView(ScrollView(context).apply { addView(content) })
        return panel
    }

    private fun choreButton(context: Context, chore: FamilyChore, onToggle: (FamilyChore) -> Unit): Button {
        val mark = if (chore.completed) "[✓]" else "[ ]"
        val border = if (chore.completed) Color.parseColor("#10B981") else Color.parseColor("#3B82F6")
        return Button(context).apply {
            text = "$mark  ${chore.title} · ${chore.assignee}"
            setTextColor(Color.WHITE)
            textSize = 15f
            isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            background = cardDrawable("#FF252D3D", border)
            setPadding(24, 14, 24, 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(0, 0, 0, 10) }
            setOnClickListener { onToggle(chore) }
        }
    }

    private fun pillButton(context: Context, text: String, fill: Int, onClick: () -> Unit): Button =
        Button(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 15f
            isAllCaps = false
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply { setColor(fill); cornerRadius = 999f }
            setPadding(32, 14, 32, 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(8, 0, 8, 0) }
            setOnClickListener { onClick() }
        }

    private fun label(context: Context, text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun cardDrawable(fillHex: String, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = 18f
            setStroke(2, strokeColor)
        }

    private fun formatTime(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("h:mm a"))

    private fun parseColorOrBlue(hex: String): Int {
        val clean = hex.trim().removePrefix("#")
        val parsed = clean.toLongOrNull(16) ?: return Color.parseColor("#3B82F6")
        return if (clean.length == 6) (0xFF000000L or parsed).toInt() else parsed.toInt()
    }
}
