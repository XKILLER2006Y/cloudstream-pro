package com.lagradost.cloudstream3.ui.player.source_priority

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import androidx.annotation.StyleRes
import androidx.appcompat.app.AlertDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.PlayerSelectSourcePriorityBinding
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import java.text.NumberFormat

class SourcePriorityDialog(
    val ctx: Context,
    @StyleRes val themeRes: Int,
    val links: List<LinkSource>,
    private val profile: QualityDataHelper.QualityProfile,
    /**
     * Notify that the profile overview should be updated, for example if the name has been updated
     * Should not be called excessively.
     **/
    private val updatedCallback: () -> Unit
) : Dialog(ctx, themeRes) {
    override fun show() {
        val binding =
            PlayerSelectSourcePriorityBinding.inflate(LayoutInflater.from(ctx), null, false)
        setContentView(binding.root)
        fixSystemBarsPadding(binding.root)

        val ctx = binding.root.context
        val regexInput = com.google.android.material.textfield.TextInputEditText(ctx).apply {
            hint = ctx.getString(R.string.source_regex_hint)
            setText(QualityDataHelper.getProfileSetting(profile.id, ProfileSettings.SourceRegex))
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            textSize = 14f
            maxLines = 1
            isSingleLine = true
            isFocusable = true
        }
        var priorityValue =
            QualityDataHelper.getProfileSetting(profile.id, ProfileSettings.SourceRegexPriority)
        val numberFormat = NumberFormat.getIntegerInstance()
        val priorityText = android.widget.TextView(ctx).apply {
            text = numberFormat.format(priorityValue)
            gravity = android.view.Gravity.CENTER
            minWidth = (36 * ctx.resources.displayMetrics.density).toInt()
            textSize = 14f
            setTextColor(ctx.getColor(R.color.white))
        }
        val renderPriority = {
            priorityText.text = numberFormat.format(priorityValue)
        }
        val minusBtn = android.widget.ImageView(ctx).apply {
            setImageResource(com.lagradost.cloudstream3.R.drawable.ic_baseline_remove_24)
            val ta = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
            background = try { ta.getDrawable(0) } finally { ta.recycle() }
            setPadding(8, 8, 8, 8)
            isFocusable = true
            setOnClickListener {
                priorityValue = (priorityValue - 1).coerceAtLeast(0)
                renderPriority()
            }
        }
        val plusBtn = android.widget.ImageView(ctx).apply {
            setImageResource(com.lagradost.cloudstream3.R.drawable.ic_baseline_add_24)
            val ta = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
            background = try { ta.getDrawable(0) } finally { ta.recycle() }
            setPadding(8, 8, 8, 8)
            isFocusable = true
            setOnClickListener {
                priorityValue += 1
                renderPriority()
            }
        }
        val regexRow = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(
                (12 * ctx.resources.displayMetrics.density).toInt(),
                (8 * ctx.resources.displayMetrics.density).toInt(),
                (12 * ctx.resources.displayMetrics.density).toInt(),
                (4 * ctx.resources.displayMetrics.density).toInt()
            )
            addView(regexInput)
            addView(minusBtn)
            addView(priorityText)
            addView(plusBtn)
        }
        binding.sortSourcesHolder.addView(regexRow, 1)

        binding.apply {
            profileTextEditable.setText(
                QualityDataHelper.getProfileName(profile.id).asString(context)
            )
            profileTextEditable.hint = txt(R.string.profile_number, profile.id).asString(context)

            sortSources.adapter = PriorityAdapter<Nothing?>(
            ).apply {
                val sortedLinks = links.map { link ->
                    SourcePriority(
                        null,
                        link.source,
                        QualityDataHelper.getSourcePriority(profile.id, link.source)
                    )
                }.distinctBy { it.name }.sortedBy { -it.priority }

                submitList(sortedLinks)
            }

            sortQualities.adapter = PriorityAdapter<Qualities>(
            ).apply {
                submitList(Qualities.entries.mapNotNull {
                    SourcePriority(
                        it,
                        Qualities.getStringByIntFull(it.value).ifBlank { return@mapNotNull null },
                        QualityDataHelper.getQualityPriority(profile.id, it)
                    )
                }.sortedBy { -it.priority })
            }

            @Suppress("UNCHECKED_CAST") // We know the types
            saveBtt.setOnClickListener {
                val qualityAdapter = sortQualities.adapter as? PriorityAdapter<Qualities>
                val sourcesAdapter = sortSources.adapter as? PriorityAdapter<Nothing?>

                val qualities = qualityAdapter?.immutableCurrentList ?: emptyList()
                val sources = sourcesAdapter?.immutableCurrentList ?: emptyList()

                qualities.forEach {
                    QualityDataHelper.setQualityPriority(profile.id, it.data, it.priority)
                }

                sources.forEach {
                    QualityDataHelper.setSourcePriority(profile.id, it.name, it.priority)
                }

                qualityAdapter?.submitList(qualities.sortedBy { -it.priority })
                sourcesAdapter?.submitList(sources.sortedBy { -it.priority })

                val pattern = regexInput.text.toString().trim()
                if (pattern.isNotEmpty()) {
                    val joined = pattern.split(",").map { it.trim() }.filter { it.isNotEmpty() }.joinToString("|")
                    if (runCatching { Regex(joined, RegexOption.IGNORE_CASE) }.isFailure) {
                        android.widget.Toast.makeText(ctx, ctx.getString(R.string.source_regex_invalid), android.widget.Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                }
                QualityDataHelper.setProfileSetting(profile.id, ProfileSettings.SourceRegex, pattern)
                QualityDataHelper.setProfileSetting(profile.id, ProfileSettings.SourceRegexPriority, priorityValue)

                val savedProfileName = profileTextEditable.text.toString()
                if (savedProfileName.isBlank()) {
                    QualityDataHelper.setProfileName(profile.id, null)
                } else {
                    QualityDataHelper.setProfileName(profile.id, savedProfileName)
                }
                updatedCallback.invoke()
            }

            closeBtt.setOnClickListener {
                dismissSafe()
            }

            helpBtt.setOnClickListener {
                AlertDialog.Builder(context, R.style.AlertDialogCustom).apply {
                    setMessage(R.string.quality_profile_help)
                }.show()
            }

            settingsBtt.setOnClickListener {
                SourceProfileSettingsDialog(ctx, themeRes, profile.id).show()
            }
        }
        super.show()
    }
}