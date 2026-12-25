package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.util.AttributeSet
import android.widget.HorizontalScrollView

/**
 * HorizontalScrollView forces focusable=true in init, which steals D-pad focus from the
 * quality chips inside it. Keep the scroll container out of the focus order while leaving
 * its descendants focusable.
 */
class NonFocusableHorizontalScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.horizontalScrollViewStyle,
) : HorizontalScrollView(context, attrs, defStyleAttr) {

    init {
        isFocusable = false
        isFocusableInTouchMode = false
    }
}
