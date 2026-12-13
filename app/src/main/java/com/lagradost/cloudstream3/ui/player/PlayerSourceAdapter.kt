package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.SourceHealthTier
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.GlassHelper
import androidx.core.graphics.toColorInt
import androidx.core.graphics.drawable.toDrawable

/**
 * Liquid Glass adapter for in-player and Cast source pickers.
 * Renders clean two-line rows with hairline metadata pills and semantic vector status dots.
 */
class PlayerSourceAdapter(
    private val context: Context,
) : BaseAdapter() {

    private var items: List<Pair<ExtractorLink?, Any?>> = emptyList()
    private val inflater = LayoutInflater.from(context)
    private val isLight = GlassHelper.isLightTheme(context)
    private val density = context.resources.displayMetrics.density

    private data class HealthVisuals(
        val dotColor: Int,
        val textColor: Int,
        val fillColor: Int,
        val strokeColor: Int,
    )

    private class ViewHolder(view: View) {
        val title: TextView = view.findViewById(R.id.source_title)
        val metaRow: LinearLayout = view.findViewById(R.id.source_meta_row)
        val qualityBadge: TextView = view.findViewById(R.id.source_quality_badge)
        val protocolBadge: TextView = view.findViewById(R.id.source_protocol_badge)
        val audioBadge: TextView = view.findViewById(R.id.source_audio_badge)
        val healthPill: LinearLayout = view.findViewById(R.id.source_health_pill)
        val healthDot: View = view.findViewById(R.id.source_health_dot)
        val healthText: TextView = view.findViewById(R.id.source_health_text)
    }

    fun updateItems(newItems: List<Pair<ExtractorLink?, Any?>>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): Pair<ExtractorLink?, Any?> = items[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view: View
        val holder: ViewHolder
        if (convertView == null) {
            view = inflater.inflate(R.layout.player_source_choice_item, parent, false)
            view.background = createSelectionBackground()
            holder = ViewHolder(view)
            view.tag = holder
        } else {
            view = convertView
            holder = view.tag as ViewHolder
        }

        val (link, uri) = items[position]
        val info = GhostScanner.describeExtractorLink(link, uri)
        val isDead = info.healthTier == SourceHealthTier.DEAD

        holder.title.text = info.title
        holder.title.alpha = if (isDead) 0.50f else 1.0f

        val badgeAlpha = if (isDead) 0.55f else 1.0f
        var visiblePillCount = 0

        val qualityTag = info.qualityTag
        if (qualityTag != null) {
            holder.qualityBadge.isVisible = true
            holder.qualityBadge.text = qualityTag
            holder.qualityBadge.alpha = badgeAlpha
            applyQualityPillStyle(holder.qualityBadge, isHighDefQuality(qualityTag))
            visiblePillCount++
        } else {
            holder.qualityBadge.isVisible = false
        }

        val protocolTag = info.protocolTag
        if (protocolTag != null) {
            holder.protocolBadge.isVisible = true
            holder.protocolBadge.text = protocolTag
            holder.protocolBadge.alpha = badgeAlpha
            applySubtlePillStyle(holder.protocolBadge)
            visiblePillCount++
        } else {
            holder.protocolBadge.isVisible = false
        }

        if (info.audioTrackCount > 0) {
            holder.audioBadge.isVisible = true
            holder.audioBadge.text =
                context.getString(R.string.source_audio_badge, info.audioTrackCount)
            holder.audioBadge.alpha = badgeAlpha
            applySubtlePillStyle(holder.audioBadge)
            visiblePillCount++
        } else {
            holder.audioBadge.isVisible = false
        }

        val healthLabel = info.healthLabel()
        val healthVisuals = resolveHealthVisuals(info.healthTier)
        if (healthLabel != null && healthVisuals != null) {
            holder.healthPill.isVisible = true
            holder.healthPill.alpha = 1.0f
            holder.healthPill.background = createPillDrawable(
                fillColor = healthVisuals.fillColor,
                strokeColor = healthVisuals.strokeColor,
                cornerRadiusDp = 999f,
            )
            holder.healthDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(healthVisuals.dotColor)
            }
            holder.healthText.text = healthLabel
            holder.healthText.setTextColor(healthVisuals.textColor)
            visiblePillCount++
        } else {
            holder.healthPill.isVisible = false
        }

        holder.metaRow.isVisible = visiblePillCount > 0
        return view
    }

    private fun dp(value: Float): Int = (value * density + 0.5f).toInt()

    private fun createPillDrawable(
        fillColor: Int,
        strokeColor: Int,
        cornerRadiusDp: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = cornerRadiusDp * density
        setColor(fillColor)
        setStroke(dp(1f).coerceAtLeast(1), strokeColor)
    }

    private fun createSelectionBackground(): StateListDrawable {
        val activeDrawable = createPillDrawable(
            fillColor = (if (isLight) "#E6FFFFFF" else "#1AFFFFFF").toColorInt(),
            strokeColor = (if (isLight) "#1F111318" else "#2EFFFFFF").toColorInt(),
            cornerRadiusDp = 14f,
        )
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_activated), activeDrawable)
            addState(intArrayOf(), Color.TRANSPARENT.toDrawable())
        }
    }

    private fun isHighDefQuality(quality: String): Boolean {
        val upper = quality.uppercase()
        return upper.contains("4K") ||
            upper.contains("2160") ||
            upper.contains("1440") ||
            upper.contains("1080")
    }

    private fun applyQualityPillStyle(view: TextView, isHighDef: Boolean) {
        if (isHighDef) {
            view.setTextColor((if (isLight) "#111318" else "#F4F6FA").toColorInt())
            view.background = createPillDrawable(
                fillColor = (if (isLight) "#18111318" else "#24FFFFFF").toColorInt(),
                strokeColor = (if (isLight) "#2E111318" else "#40FFFFFF").toColorInt(),
                cornerRadiusDp = 999f,
            )
        } else {
            applySubtlePillStyle(view)
        }
    }

    private fun applySubtlePillStyle(view: TextView) {
        view.setTextColor((if (isLight) "#3C404B" else "#D1D5DB").toColorInt())
        view.background = createPillDrawable(
            fillColor = (if (isLight) "#0D111318" else "#14FFFFFF").toColorInt(),
            strokeColor = (if (isLight) "#1A111318" else "#22FFFFFF").toColorInt(),
            cornerRadiusDp = 999f,
        )
    }

    private fun resolveHealthVisuals(tier: SourceHealthTier): HealthVisuals? = when (tier) {
        SourceHealthTier.FAST -> if (isLight) {
            HealthVisuals(
                dotColor = "#059669".toColorInt(),
                textColor = "#047857".toColorInt(),
                fillColor = "#18059669".toColorInt(),
                strokeColor = "#38059669".toColorInt(),
            )
        } else {
            HealthVisuals(
                dotColor = "#34D399".toColorInt(),
                textColor = "#6EE7B7".toColorInt(),
                fillColor = "#1E34D399".toColorInt(),
                strokeColor = "#4034D399".toColorInt(),
            )
        }

        SourceHealthTier.GOOD -> if (isLight) {
            HealthVisuals(
                dotColor = "#10B981".toColorInt(),
                textColor = "#065F46".toColorInt(),
                fillColor = "#1410B981".toColorInt(),
                strokeColor = "#3010B981".toColorInt(),
            )
        } else {
            HealthVisuals(
                dotColor = "#34D399".toColorInt(),
                textColor = "#A7F3D0".toColorInt(),
                fillColor = "#1634D399".toColorInt(),
                strokeColor = "#3034D399".toColorInt(),
            )
        }

        SourceHealthTier.FAIR -> if (isLight) {
            HealthVisuals(
                dotColor = "#D97706".toColorInt(),
                textColor = "#B45309".toColorInt(),
                fillColor = "#18D97706".toColorInt(),
                strokeColor = "#38D97706".toColorInt(),
            )
        } else {
            HealthVisuals(
                dotColor = "#FBBF24".toColorInt(),
                textColor = "#FDE68A".toColorInt(),
                fillColor = "#1CFBBF24".toColorInt(),
                strokeColor = "#40FBBF24".toColorInt(),
            )
        }

        SourceHealthTier.SLOW -> if (isLight) {
            HealthVisuals(
                dotColor = "#EA580C".toColorInt(),
                textColor = "#C2410C".toColorInt(),
                fillColor = "#18EA580C".toColorInt(),
                strokeColor = "#38EA580C".toColorInt(),
            )
        } else {
            HealthVisuals(
                dotColor = "#FB923C".toColorInt(),
                textColor = "#FDBA74".toColorInt(),
                fillColor = "#1CFB923C".toColorInt(),
                strokeColor = "#40FB923C".toColorInt(),
            )
        }

        SourceHealthTier.DEAD -> if (isLight) {
            HealthVisuals(
                dotColor = "#DC2626".toColorInt(),
                textColor = "#B91C1C".toColorInt(),
                fillColor = "#16DC2626".toColorInt(),
                strokeColor = "#38DC2626".toColorInt(),
            )
        } else {
            HealthVisuals(
                dotColor = "#F87171".toColorInt(),
                textColor = "#FCA5A5".toColorInt(),
                fillColor = "#1CF87171".toColorInt(),
                strokeColor = "#42F87171".toColorInt(),
            )
        }

        SourceHealthTier.PROBING -> if (isLight) {
            HealthVisuals(
                dotColor = "#6B7280".toColorInt(),
                textColor = "#4B5563".toColorInt(),
                fillColor = "#10111318".toColorInt(),
                strokeColor = "#20111318".toColorInt(),
            )
        } else {
            HealthVisuals(
                dotColor = "#9CA3AF".toColorInt(),
                textColor = "#9CA3AF".toColorInt(),
                fillColor = "#14FFFFFF".toColorInt(),
                strokeColor = "#24FFFFFF".toColorInt(),
            )
        }

        SourceHealthTier.UNKNOWN -> null
    }
}
