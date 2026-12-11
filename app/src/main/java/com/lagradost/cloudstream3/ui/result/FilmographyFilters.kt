package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.Score

internal enum class FilmographyType { ALL, MOVIES, SERIES }

internal enum class FilmographyRating(val minimum: Int) {
    ANY(0),
    SIX(6),
    SEVEN(7),
    EIGHT(8);

    fun matches(score: Score?): Boolean =
        this == ANY || (score?.toDouble()?.let { it >= minimum } == true)
}

internal enum class FilmographySort { POPULAR, TOP_RATED, NEWEST, OLDEST, TITLE_AZ }

internal data class FilmographyFilters(
    val type: FilmographyType = FilmographyType.ALL,
    val rating: FilmographyRating = FilmographyRating.ANY,
    val sort: FilmographySort = FilmographySort.POPULAR,
) {
    val isDefault: Boolean get() = this == DEFAULT

    companion object {
        val DEFAULT = FilmographyFilters()
    }
}

/**
 * Applies the sheet's filters and ordering. [FilmographyCredit] order from the repository is
 * popularity descending, so POPULAR needs no re-sort.
 */
internal fun List<FilmographyCredit>.applyFilmographyFilters(
    filters: FilmographyFilters,
): List<FilmographyCredit> {
    val filtered = filter { credit ->
        val typeMatches = when (filters.type) {
            FilmographyType.ALL -> true
            FilmographyType.MOVIES -> !credit.isTv
            FilmographyType.SERIES -> credit.isTv
        }
        typeMatches && filters.rating.matches(credit.card.score)
    }

    return when (filters.sort) {
        FilmographySort.POPULAR -> filtered
        FilmographySort.TOP_RATED -> filtered.sortedWith(
            compareByDescending<FilmographyCredit> { it.card.score?.toDouble() ?: -1.0 }
                .thenBy { it.card.name.lowercase() }
        )

        FilmographySort.NEWEST -> filtered.sortedWith(
            compareByDescending<FilmographyCredit> { it.year ?: 0 }
                .thenBy { it.card.name.lowercase() }
        )

        FilmographySort.OLDEST -> filtered.sortedWith(
            compareBy<FilmographyCredit> { it.year ?: Int.MAX_VALUE }
                .thenBy { it.card.name.lowercase() }
        )

        FilmographySort.TITLE_AZ -> filtered.sortedBy { it.card.name.lowercase() }
    }
}
