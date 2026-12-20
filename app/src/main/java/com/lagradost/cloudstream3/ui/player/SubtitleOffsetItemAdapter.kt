package com.lagradost.cloudstream3.ui.player

import android.animation.ObjectAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.core.view.isInvisible
import com.lagradost.cloudstream3.databinding.SubtitleOffsetItemBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import kotlin.math.roundToInt

data class SubtitleCue(val startTimeMs: Long, val durationMs: Long, val text: List<String>) {
    val endTimeMs = startTimeMs + durationMs
}

class SubtitleOffsetItemAdapter(
    private var currentTimeMs: Long,
    val clickCallback: (SubtitleCue) -> Unit
) :
    NoStateAdapter<SubtitleCue>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
        a.startTimeMs == b.startTimeMs
    })) {

    companion object {
        private val subtitleInterpolator = DecelerateInterpolator()
    }

    private inner class SubtitleCueViewHolder(
        val binding: SubtitleOffsetItemBinding,
    ) : ViewHolderState<Any>(binding) {
        var boundCue: SubtitleCue? = null
        var alphaAnimator: ObjectAnimator? = null
        var progressAnimator: ObjectAnimator? = null

        val clickListener = View.OnClickListener {
            boundCue?.let { cue -> clickCallback.invoke(cue) }
        }
    }

    private var indexedList: List<SubtitleCue>? = null
    private var indexedSorted: Boolean = true
    private var indexedMaxDuration: Long = 0L

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)
        val binding = SubtitleOffsetItemBinding.inflate(inflater, parent, false)
        val holder = SubtitleCueViewHolder(binding)
        binding.root.setOnClickListener(holder.clickListener)
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        val holderState = holder as? SubtitleCueViewHolder ?: return
        holderState.boundCue = null
        holderState.alphaAnimator?.cancel()
        holderState.progressAnimator?.cancel()
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: SubtitleCue, position: Int) {
        val holderState = holder as? SubtitleCueViewHolder ?: return
        val binding = holderState.binding
        holderState.boundCue = item

        binding.subtitleText.text = item.text.joinToString("\n")

        val timeMs = currentTimeMs
        val startTime = item.startTimeMs
        val endTime = item.endTimeMs

        val newAlpha = if (timeMs >= startTime) 1f else 0.5f
        val currentAlpha = binding.subtitleText.alpha
        holderState.alphaAnimator?.cancel()
        if (currentAlpha != newAlpha) {
            val animator = holderState.alphaAnimator ?: ObjectAnimator.ofFloat(
                binding.subtitleText,
                "alpha",
                currentAlpha,
                newAlpha
            ).apply {
                interpolator = subtitleInterpolator
            }.also {
                holderState.alphaAnimator = it
            }
            animator.setFloatValues(currentAlpha, newAlpha)
            animator.start()
        } else {
            binding.subtitleText.alpha = newAlpha
        }

        val showProgress = timeMs in startTime..<endTime
        // Invisible to prevent layout changes
        binding.subtitleProgress.isInvisible = !showProgress

        val currentProgress = binding.subtitleProgress.progress
        holderState.progressAnimator?.cancel()
        if (showProgress) {
            // Set progress to currentTime/remainingTime
            // Multiply by 1000 since the max is 1000
            val progressValue = if (item.durationMs > 0L) {
                (((timeMs - startTime) * 1000f / item.durationMs).roundToInt()).coerceIn(0, 1000)
            } else {
                0
            }

            if (currentProgress != progressValue) {
                val animator = holderState.progressAnimator ?: ObjectAnimator.ofInt(
                    binding.subtitleProgress,
                    "progress",
                    currentProgress,
                    progressValue
                ).apply {
                    interpolator = subtitleInterpolator
                }.also {
                    holderState.progressAnimator = it
                }
                animator.setIntValues(currentProgress, progressValue)
                animator.start()
            } else {
                binding.subtitleProgress.progress = progressValue
            }
        } else {
            // Reset progress when not visible
            binding.subtitleProgress.progress = 0
        }
    }

    private fun ensureIndex(list: List<SubtitleCue>) {
        if (list === indexedList) return
        var sorted = true
        var maxDuration = 0L
        var previousStart = Long.MIN_VALUE
        for (index in list.indices) {
            val cue = list[index]
            if (index > 0 && cue.startTimeMs < previousStart) {
                sorted = false
            }
            previousStart = cue.startTimeMs
            if (cue.durationMs > maxDuration) {
                maxDuration = cue.durationMs
            }
        }
        indexedList = list
        indexedSorted = sorted
        indexedMaxDuration = maxDuration
    }

    private fun upperBoundByStart(list: List<SubtitleCue>, timeMs: Long): Int {
        var low = 0
        var high = list.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (list[mid].startTimeMs <= timeMs) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    fun getLatestActiveItem(position: Long): Int {
        val list = immutableCurrentList
        if (list.isEmpty()) return 0
        ensureIndex(list)
        if (!indexedSorted) {
            var result = 0
            for (index in list.indices) {
                if (position >= list[index].startTimeMs) {
                    result = index
                }
            }
            return result
        }
        var low = 0
        var high = list.size - 1
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (list[mid].startTimeMs <= position) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    fun updateTime(timeMs: Long) {
        val previousTime = currentTimeMs
        if (timeMs == previousTime) return
        currentTimeMs = timeMs

        val list = immutableCurrentList
        if (list.isEmpty()) return
        val earlyTime = minOf(previousTime, timeMs)
        val lateTime = maxOf(previousTime, timeMs)
        ensureIndex(list)

        val startIndex: Int
        val endIndex: Int
        if (indexedSorted) {
            startIndex = upperBoundByStart(list, earlyTime - indexedMaxDuration)
            endIndex = upperBoundByStart(list, lateTime)
        } else {
            startIndex = 0
            endIndex = list.size
        }

        var runStart = -1
        var runEnd = -1
        for (index in startIndex until endIndex) {
            val cue = list[index]
            val affected = cue.startTimeMs > earlyTime || cue.endTimeMs > earlyTime
            if (affected) {
                if (runStart == -1) runStart = index
                runEnd = index
            } else if (runStart != -1) {
                notifyItemRangeChanged(runStart, runEnd - runStart + 1)
                runStart = -1
            }
        }
        if (runStart != -1) {
            notifyItemRangeChanged(runStart, runEnd - runStart + 1)
        }
    }
}
