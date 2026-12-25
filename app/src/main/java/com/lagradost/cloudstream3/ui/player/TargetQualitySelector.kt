package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute

/**
 * Builds the compact target-quality chip row used by the source picker and All Extensions.
 * Persists the selection per account/profile and updates the selected chip in place so chip
 * view ids stay stable for D-pad focus links.
 */
object TargetQualitySelector {
    fun optionLabel(context: Context, qualityValue: Int): CharSequence {
        return if (qualityValue == 0) {
            context.getString(R.string.target_quality_auto)
        } else {
            Qualities.getStringByInt(qualityValue)
        }
    }

    fun labels(context: Context): List<Pair<Int, CharSequence>> {
        return buildList {
            add(0 to optionLabel(context, 0))
            QualityDataHelper.TARGET_QUALITY_VALUES.forEach { value ->
                add(value to optionLabel(context, value))
            }
        }
    }

    /**
     * @param focusUpId optional D-pad up target applied to every chip.
     * @param focusDownId optional D-pad down target applied to every chip.
     * @return the view id of the selected chip (or the first chip when nothing matches),
     * used by callers to wire surrounding views back into the chip row.
     */
    fun bind(
        context: Context,
        container: LinearLayout,
        profile: Int,
        focusUpId: Int? = null,
        focusDownId: Int? = null,
        onChanged: ((Int) -> Unit)? = null,
    ): Int {
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        val textColor = context.colorFromAttribute(R.attr.textColor)
        val focusForeground =
            ContextCompat.getDrawable(context, R.drawable.outline_drawable_forced)
        val selectedValue = QualityDataHelper.getTargetQuality(profile)
        var selectedChipId = View.NO_ID
        var firstChipId = View.NO_ID

        labels(context).forEachIndexed { index, (value, label) ->
            val chipSelected = value == selectedValue
            val chipId = View.generateViewId()
            if (index == 0) firstChipId = chipId
            if (chipSelected && selectedChipId == View.NO_ID) selectedChipId = chipId
            val chip = TextView(context).apply {
                id = chipId
                tag = value
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(textColor)
                isFocusable = true
                isClickable = true
                isSelected = chipSelected
                contentDescription = context.getString(R.string.target_quality_format, label)
                minHeight = (40 * density).toInt()
                foreground = focusForeground?.constantState?.newDrawable()?.mutate()
                setPadding(
                    (12 * density).toInt(),
                    (6 * density).toInt(),
                    (12 * density).toInt(),
                    (6 * density).toInt(),
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = (6 * density).toInt()
                }
                if (focusUpId != null && focusUpId != View.NO_ID) {
                    nextFocusUpId = focusUpId
                }
                if (focusDownId != null && focusDownId != View.NO_ID) {
                    nextFocusDownId = focusDownId
                }
                styleChip(this, isSelected, context, density)
                setOnClickListener {
                    val newValue = tag as Int
                    QualityDataHelper.setTargetQuality(profile, newValue)
                    applySelection(container, newValue, context, density)
                    onChanged?.invoke(newValue)
                }
            }
            container.addView(chip)
        }
        return if (selectedChipId != View.NO_ID) selectedChipId else firstChipId
    }

    private fun applySelection(
        container: LinearLayout,
        selectedValue: Int,
        context: Context,
        density: Float,
    ) {
        for (index in 0 until container.childCount) {
            val chip = container.getChildAt(index) as? TextView ?: continue
            val value = chip.tag as? Int ?: continue
            val isSelected = value == selectedValue
            chip.isSelected = isSelected
            styleChip(chip, isSelected, context, density)
        }
    }

    private fun styleChip(
        chip: TextView,
        isSelected: Boolean,
        context: Context,
        density: Float,
    ) {
        if (isSelected) {
            chip.setTypeface(chip.typeface, Typeface.BOLD)
            if (GlassHelper.isLiquidGlassEnabled(context) && !GlassHelper.isTv()) {
                GlassHelper.applyGlassPillSurface(chip)
            } else {
                chip.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f * density
                    setColor(
                        if (GlassHelper.isLightTheme(context)) {
                            ContextCompat.getColor(context, R.color.textColor)
                        } else {
                            Color.argb(46, 255, 255, 255)
                        }
                    )
                    setStroke(
                        density.toInt().coerceAtLeast(1),
                        Color.argb(64, 255, 255, 255),
                    )
                }
            }
        } else {
            chip.setTypeface(Typeface.create(chip.typeface, Typeface.NORMAL))
            chip.background = ColorDrawable(Color.TRANSPARENT)
        }
    }
}
