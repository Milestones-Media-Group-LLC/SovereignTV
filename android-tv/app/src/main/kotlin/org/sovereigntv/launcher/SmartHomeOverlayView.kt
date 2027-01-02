package org.sovereigntv.launcher

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.sovereigntv.policy.ThermostatState

/**
 * Builds local-only smart-home overlay views (strictly suppressed in Guest Mode):
 * 1. [buildCameraPipOverlay] — compact 30s auto-dismissing Camera PiP card over any app.
 * 2. [buildThermostatTile] — compact D-Pad thermostat widget embedded in the Family Dashboard.
 */
object SmartHomeOverlayView {
    fun buildCameraPipOverlay(
        context: Context,
        entityId: String,
        jpegBytes: ByteArray?,
        onDismiss: () -> Unit,
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 16, 20, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F0141923"))
                cornerRadius = 20f
                setStroke(3, Color.parseColor("#3B82F6"))
            }
        }
        val title = TextView(context).apply {
            text = "Camera · $entityId"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 10)
        }
        card.addView(title)

        val bitmap = jpegBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (bitmap != null) {
            val imageView = ImageView(context).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(360, 202)
            }
            card.addView(imageView)
        } else {
            val placeholder = TextView(context).apply {
                text = "Camera feed unavailable"
                textSize = 14f
                setTextColor(Color.parseColor("#FFB8C0CC"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(360, 120)
            }
            card.addView(placeholder)
        }

        val dismissBtn = Button(context).apply {
            text = "Dismiss"
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#374151"))
                cornerRadius = 999f
            }
            setPadding(24, 8, 24, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.END
                setMargins(0, 10, 0, 0)
            }
            setOnClickListener { onDismiss() }
        }
        card.addView(dismissBtn)
        return card
    }

    fun buildThermostatTile(
        context: Context,
        state: ThermostatState,
        onAdjustTemp: (Double) -> Unit,
    ): View {
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 12, 20, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1E2533"))
                cornerRadius = 16f
                setStroke(2, Color.parseColor("#10B981"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(0, 0, 16, 0) }
        }

        val info = TextView(context).apply {
            text = "${state.currentTemp.toInt()}° → ${state.targetTemp.toInt()}° (${state.hvacMode})"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, 0, 12, 0)
        }
        val minusBtn = stepButton(context, "−") { onAdjustTemp(state.targetTemp - 1.0) }
        val plusBtn = stepButton(context, "+") { onAdjustTemp(state.targetTemp + 1.0) }

        tile.addView(info)
        tile.addView(minusBtn)
        tile.addView(plusBtn)
        return tile
    }

    private fun stepButton(context: Context, symbol: String, onClick: () -> Unit): Button =
        Button(context).apply {
            text = symbol
            textSize = 16f
            setTextColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF252D3D"))
                cornerRadius = 12f
                setStroke(2, Color.parseColor("#FF3B475E"))
            }
            layoutParams = LinearLayout.LayoutParams(52, 44).apply { setMargins(4, 0, 4, 0) }
            setOnClickListener { onClick() }
        }
}
