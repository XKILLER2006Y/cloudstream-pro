package com.lagradost.cloudstream3.ui.player.source_priority

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import androidx.annotation.StyleRes
import androidx.appcompat.app.AlertDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.SourceProfileSettingsDialogBinding
import com.lagradost.cloudstream3.ui.player.TargetQualitySelector
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding

class SourceProfileSettingsDialog(
    val ctx: Context,
    @StyleRes themeRes: Int,
    val profile: Int
) : Dialog(ctx, themeRes) {
     override fun show() {
         val binding =
             SourceProfileSettingsDialogBinding.inflate(LayoutInflater.from(ctx), null, false)
         setContentView(binding.root)
         fixSystemBarsPadding(binding.root)

         binding.apply {
             var hideErrorSources = QualityDataHelper.getProfileSetting(profile, ProfileSettings.HideErrorSources)
             var hideNegativeSources = QualityDataHelper.getProfileSetting(profile, ProfileSettings.HideNegativeSources)
             var maxFileSizeMb = QualityDataHelper.getProfileSetting(profile, ProfileSettings.MaxFileSizeMb)
             var targetQuality = QualityDataHelper.getTargetQuality(profile)

             val sizeOptions = listOf(
                 0 to ctx.getString(R.string.profile_max_file_size_unlimited),
                 1024 to "1 GB",
                 2048 to "2 GB",
                 4096 to "4 GB",
                 8192 to "8 GB",
                 15360 to "15 GB",
                 30720 to "30 GB",
                 51200 to "50 GB"
             )

             fun updateSizeText() {
                 val label = sizeOptions.firstOrNull { it.first == maxFileSizeMb }?.second
                     ?: if (maxFileSizeMb > 0) "${maxFileSizeMb / 1024} GB" else ctx.getString(R.string.profile_max_file_size_unlimited)
                 profileMaxFileSize.text = ctx.getString(R.string.profile_max_file_size_format, label)
             }

             fun updateTargetQualityText() {
                 profileTargetQuality.text = ctx.getString(R.string.target_quality_format, TargetQualitySelector.optionLabel(ctx, targetQuality))
             }

             profileHideErrorSources.isChecked = hideErrorSources
             profileHideErrorSources.setOnCheckedChangeListener { _, bool ->
                 hideErrorSources = bool
             }

             profileHideNegativeSources.isChecked = hideNegativeSources
             profileHideNegativeSources.setOnCheckedChangeListener { _, bool ->
                 hideNegativeSources = bool
             }

             updateSizeText()
             updateTargetQualityText()

             profileMaxFileSize.setOnClickListener {
                 val items = sizeOptions.map { it.second }.toTypedArray()
                 val checkedIndex = sizeOptions.indexOfFirst { it.first == maxFileSizeMb }.coerceAtLeast(0)
                 AlertDialog.Builder(ctx, R.style.AlertDialogCustom)
                     .setTitle(R.string.profile_max_file_size)
                     .setSingleChoiceItems(items, checkedIndex) { dialog, which ->
                         maxFileSizeMb = sizeOptions[which].first
                         updateSizeText()
                         dialog.dismiss()
                     }
                     .setNegativeButton(R.string.sort_cancel, null)
                     .show()
             }

             profileTargetQuality.setOnClickListener {
                 val options = TargetQualitySelector.labels(ctx)
                 val items = options.map { it.second }.toTypedArray()
                 val normalizedTarget = QualityDataHelper.normalizeTargetQuality(targetQuality)
                 val checkedIndex = options.indexOfFirst { it.first == normalizedTarget }.coerceAtLeast(0)
                 AlertDialog.Builder(ctx, R.style.AlertDialogCustom)
                     .setTitle(R.string.target_quality_title)
                     .setSingleChoiceItems(items, checkedIndex) { dialog, which ->
                         targetQuality = options[which].first
                         updateTargetQualityText()
                         dialog.dismiss()
                     }
                     .setNegativeButton(R.string.sort_cancel, null)
                     .show()
             }

             applyBtt.setOnClickListener {
                 QualityDataHelper.setProfileSetting(profile, ProfileSettings.HideErrorSources, hideErrorSources)
                 QualityDataHelper.setProfileSetting(profile, ProfileSettings.HideNegativeSources, hideNegativeSources)
                 QualityDataHelper.setProfileSetting(profile, ProfileSettings.MaxFileSizeMb, maxFileSizeMb)
                 QualityDataHelper.setTargetQuality(profile, targetQuality)
                 dismissSafe()
             }

             cancelBtt.setOnClickListener {
                 dismissSafe()
             }
         }
         super.show()
     }
}