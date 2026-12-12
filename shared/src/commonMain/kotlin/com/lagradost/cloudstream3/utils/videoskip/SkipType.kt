package com.lagradost.cloudstream3.utils.videoskip

/**
 * What a skip window represents. Lives in `shared` so settings can store an enum set without
 * depending on the app module; the display string mapping is an app-side extension.
 */
enum class SkipType {
    Opening,
    Ending,
    Recap,
    MixedOpening,
    MixedEnding,
    Credits,
    Intro,
    Preview,
}
