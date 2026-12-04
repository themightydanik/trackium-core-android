package tech.trackium.cargo

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import tech.trackium.designsystem.R as Design

internal object WorkspaceChrome {
    val roots = linkedMapOf(
        "Home" to R.drawable.company_nav_home,
        "Fleet" to R.drawable.company_nav_fleet,
        "Shipments" to R.drawable.company_nav_shipments,
        "Devices" to R.drawable.company_nav_devices,
        "More" to R.drawable.company_nav_more,
    )

    fun shape(fill: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius
        if (stroke != null) setStroke(1, stroke)
    }

    fun ripple(context: Context, fill: Int, radius: Float, stroke: Int? = null) =
        RippleDrawable(ColorStateList.valueOf(context.getColor(Design.color.tc_ds1_outline_subtle)),
            shape(fill,radius,stroke),shape(android.graphics.Color.WHITE,radius))

    fun navigation(context: Context, selected: String, dp: (Int) -> Int, select: (String) -> Unit) =
        LinearLayout(context).apply {
            setBackgroundColor(context.getColor(Design.color.tc_ds1_surface))
            setPadding(dp(8),dp(5),dp(8),dp(5))
            for ((destination, asset) in roots) {
                val current = selected == destination
                val tone = context.getColor(if (current) Design.color.tc_ds1_accent else Design.color.tc_ds1_text_secondary)
                val tile = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    minimumHeight = dp(58)
                    setPadding(dp(2),dp(5),dp(2),dp(5))
                    isFocusable = true
                    isSelected = current
                    contentDescription = destination
                    if (android.os.Build.VERSION.SDK_INT >= 30 && current) stateDescription = "Selected"
                    background = ripple(context,context.getColor(
                        if (current) Design.color.tc_ds1_surface_raised else Design.color.tc_ds1_surface),dp(14).toFloat())
                    addView(ImageView(context).apply {
                        setImageResource(asset)
                        setColorFilter(tone)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },LinearLayout.LayoutParams(dp(21),dp(21)))
                    addView(TextView(context).apply {
                        text = destination
                        gravity = Gravity.CENTER
                        textSize = 11f
                        setTextColor(tone)
                        if (current) setTypeface(null,Typeface.BOLD)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },LinearLayout.LayoutParams(-1,-2))
                    setOnClickListener { select(destination) }
                }
                addView(tile,LinearLayout.LayoutParams(0,-1,1f))
            }
        }
}
