package com.lagradost.cloudstream3.ui.result

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.OvershootInterpolator
import android.view.animation.ScaleAnimation
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.ActorRole
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.CastItemBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage

private val actorOvershootInterpolator = OvershootInterpolator()

private class ActorViewHolder(val binding: CastItemBinding) : ViewHolderState<Any>(binding) {
    var boundItem: ActorData? = null
    var boundFocusCallback: ((View?) -> Unit)? = null
    var boundUpdateCallback: (() -> Unit)? = null
    var invertedMap: HashMap<ActorData, Boolean>? = null
    var boundActorImageUrl: String? = null
    var boundVoiceActorImageUrl: String? = null

    private val updateAnimation: Animation = ScaleAnimation(
        0.8f, 1f,
        0.8f, 1f,
        Animation.RELATIVE_TO_SELF, 0.5f,
        Animation.RELATIVE_TO_SELF, 0.5f
    ).apply {
        fillAfter = true
        duration = 200
        interpolator = actorOvershootInterpolator
    }

    val focusListener = View.OnFocusChangeListener { v, hasFocus ->
        if (hasFocus) {
            boundFocusCallback?.invoke(v)
        }
    }

    val clickListener = View.OnClickListener { v ->
        val item = boundItem ?: return@OnClickListener
        // Anime cast entries may describe a character; look up the real performer.
        ActorFilmographySheet.show(v.context, item.voiceActor ?: item.actor)
    }

    val longClickListener = View.OnLongClickListener {
        boundUpdateCallback?.invoke()
        true
    }

    fun playUpdateAnimation() {
        binding.voiceActorImageHolder2.startAnimation(updateAnimation)
    }

    fun clearBindings() {
        boundItem = null
        boundFocusCallback = null
        boundUpdateCallback = null
        invertedMap = null
        boundActorImageUrl = null
        boundVoiceActorImageUrl = null
    }
}

class ActorAdaptor(
    private var nextFocusUpId: Int? = null,
    private val focusCallback: (View?) -> Unit = {}
) : NoStateAdapter<ActorData>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
    a.actor.name == b.actor.name
})) {
    companion object {
        val sharedPool =
            newSharedPool { setMaxRecycledViews(CONTENT, 10) }
    }

    // Easier to store it here than to store it in the ActorData
    val inverted: HashMap<ActorData, Boolean> = hashMapOf()

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val binding = CastItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val holder = ActorViewHolder(binding)
        binding.root.apply {
            setOnFocusChangeListener(holder.focusListener)
            setOnClickListener(holder.clickListener)
            setOnLongClickListener(holder.longClickListener)
        }
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        when (val binding = holder.view) {
            is CastItemBinding -> {
                clearImage(binding.actorImage)
                clearImage(binding.voiceActorImage)
                binding.voiceActorImageHolder2.clearAnimation()
            }
        }
        (holder as? ActorViewHolder)?.clearBindings()
    }

    override fun onUpdateContent(holder: ViewHolderState<Any>, item: ActorData, position: Int) {
        (holder as? ActorViewHolder)?.playUpdateAnimation()
        super.onUpdateContent(holder, item, position)
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: ActorData, position: Int) {
        val actorHolder = holder as? ActorViewHolder ?: return
        actorHolder.boundItem = item
        actorHolder.boundFocusCallback = focusCallback
        actorHolder.invertedMap = inverted
        actorHolder.boundUpdateCallback = {
            val currentPos = holder.bindingAdapterPosition
            val currentItem = getItemOrNull(currentPos)
            if (currentItem != null) {
                inverted[currentItem] = !inverted.getOrDefault(currentItem, false)
                onUpdateContent(holder, currentItem, currentPos)
            }
        }
        when (val binding = holder.view) {
            is CastItemBinding -> {
                val itemView = binding.root
                val isInverted = inverted.getOrDefault(item, false)

                val swapImages = isInverted && !item.voiceActor?.image.isNullOrBlank()
                val mainImg = if (swapImages) item.voiceActor?.image else item.actor.image
                val vaImage = if (swapImages) item.actor.image else item.voiceActor?.image

                // Fix tv focus escaping the recyclerview
                itemView.nextFocusLeftId = if (position == 0) R.id.result_cast_items else View.NO_ID
                itemView.nextFocusRightId = if (position == itemCount - 1) R.id.result_cast_items else View.NO_ID
                nextFocusUpId?.let {
                    itemView.nextFocusUpId = it
                }

                binding.apply {
                    if (mainImg.isNullOrBlank()) {
                        actorHolder.boundActorImageUrl = null
                        clearImage(actorImage)
                    } else if (actorHolder.boundActorImageUrl != mainImg || actorImage.drawable == null) {
                        actorHolder.boundActorImageUrl = mainImg
                        actorImage.loadImage(mainImg)
                    }

                    actorName.text = item.actor.name
                    val roleRes = item.role?.let { role ->
                        when (role) {
                            ActorRole.Main -> R.string.actor_main
                            ActorRole.Supporting -> R.string.actor_supporting
                            ActorRole.Background -> R.string.actor_background
                        }
                    }
                    if (roleRes != null) {
                        actorExtra.isVisible = true
                        actorExtra.setText(roleRes)
                    } else {
                        val roleString = item.roleString
                        if (roleString != null) {
                            actorExtra.isVisible = true
                            actorExtra.text = roleString
                        } else {
                            actorExtra.isVisible = false
                        }
                    }

                    if (item.voiceActor == null) {
                        actorHolder.boundVoiceActorImageUrl = null
                        voiceActorImageHolder.isVisible = false
                        voiceActorName.isVisible = false
                    } else {
                        voiceActorName.text = item.voiceActor?.name
                        voiceActorName.isVisible = true
                        voiceActorImageHolder.isVisible = !vaImage.isNullOrEmpty()
                        if (!vaImage.isNullOrEmpty()) {
                            if (actorHolder.boundVoiceActorImageUrl != vaImage ||
                                voiceActorImage.drawable == null
                            ) {
                                actorHolder.boundVoiceActorImageUrl = vaImage
                                voiceActorImage.loadImage(vaImage)
                            }
                        } else {
                            actorHolder.boundVoiceActorImageUrl = null
                            clearImage(voiceActorImage)
                        }
                    }
                }
            }
        }
    }
}
