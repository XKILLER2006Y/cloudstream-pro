package com.lagradost.cloudstream3.ui.discover

internal enum class DiscoverCatalogue(val path: String, val isTv: Boolean) {
    MOVIES("/discover/movie", false),
    SERIES("/discover/tv", true),
}

/**
 * TMDB's `/discover` sort fields differ per catalogue: movies use release and original-title
 * fields, series use air-date and name fields. Keeping the mapping here means the UI can show one
 * label list and the transport stays catalogue-agnostic.
 */
internal enum class DiscoverSort {
    POPULAR,
    TOP_RATED,
    NEWEST,
    OLDEST,
    TITLE_AZ;

    fun value(catalogue: DiscoverCatalogue): String = when (this) {
        POPULAR -> "popularity.desc"
        TOP_RATED -> "vote_average.desc"
        NEWEST -> if (catalogue.isTv) "first_air_date.desc" else "primary_release_date.desc"
        OLDEST -> if (catalogue.isTv) "first_air_date.asc" else "primary_release_date.asc"
        TITLE_AZ -> if (catalogue.isTv) "name.asc" else "original_title.asc"
    }
}

internal enum class DiscoverRating(val minimum: Int) {
    ANY(0),
    SIX(6),
    SEVEN(7),
    EIGHT(8),
}

internal enum class DiscoverYear(val from: Int?, val to: Int?) {
    ANY(null, null),
    Y2020S(2020, 2029),
    Y2010S(2010, 2019),
    Y2000S(2000, 2009),
    Y1990S(1990, 1999),
    CLASSIC(1900, 1989),
}

internal enum class DiscoverLanguage(val code: String?) {
    ANY(null),
    ENGLISH("en"),
    HINDI("hi"),
    JAPANESE("ja"),
    KOREAN("ko"),
    SPANISH("es"),
    FRENCH("fr"),
    GERMAN("de"),
}

internal data class DiscoverGenre(val id: Int, val name: String)

/** TMDB's own genre ids. Movies and series overlap but are not identical. */
internal object DiscoverGenres {
    private val MOVIES = listOf(
        DiscoverGenre(28, "Action"),
        DiscoverGenre(12, "Adventure"),
        DiscoverGenre(16, "Animation"),
        DiscoverGenre(35, "Comedy"),
        DiscoverGenre(80, "Crime"),
        DiscoverGenre(99, "Documentary"),
        DiscoverGenre(18, "Drama"),
        DiscoverGenre(10751, "Family"),
        DiscoverGenre(14, "Fantasy"),
        DiscoverGenre(36, "History"),
        DiscoverGenre(27, "Horror"),
        DiscoverGenre(10402, "Music"),
        DiscoverGenre(9648, "Mystery"),
        DiscoverGenre(10749, "Romance"),
        DiscoverGenre(878, "Science Fiction"),
        DiscoverGenre(10770, "TV Movie"),
        DiscoverGenre(53, "Thriller"),
        DiscoverGenre(10752, "War"),
        DiscoverGenre(37, "Western"),
    )

    private val SERIES = listOf(
        DiscoverGenre(10759, "Action & Adventure"),
        DiscoverGenre(16, "Animation"),
        DiscoverGenre(35, "Comedy"),
        DiscoverGenre(80, "Crime"),
        DiscoverGenre(99, "Documentary"),
        DiscoverGenre(18, "Drama"),
        DiscoverGenre(10751, "Family"),
        DiscoverGenre(10762, "Kids"),
        DiscoverGenre(9648, "Mystery"),
        DiscoverGenre(10763, "News"),
        DiscoverGenre(10764, "Reality"),
        DiscoverGenre(10765, "Sci-Fi & Fantasy"),
        DiscoverGenre(10766, "Soap"),
        DiscoverGenre(10767, "Talk"),
        DiscoverGenre(10768, "War & Politics"),
        DiscoverGenre(37, "Western"),
    )

    fun forCatalogue(catalogue: DiscoverCatalogue): List<DiscoverGenre> = when (catalogue) {
        DiscoverCatalogue.MOVIES -> MOVIES
        DiscoverCatalogue.SERIES -> SERIES
    }

    fun idsFor(catalogue: DiscoverCatalogue): Set<Int> =
        forCatalogue(catalogue).mapTo(HashSet()) { it.id }
}

internal data class DiscoverFilters(
    val catalogue: DiscoverCatalogue = DiscoverCatalogue.MOVIES,
    val sort: DiscoverSort = DiscoverSort.POPULAR,
    val rating: DiscoverRating = DiscoverRating.ANY,
    val year: DiscoverYear = DiscoverYear.ANY,
    val language: DiscoverLanguage = DiscoverLanguage.ANY,
    val genreIds: Set<Int> = emptySet(),
) {
    val isDefault: Boolean get() = this == DEFAULT

    /** Genre ids are catalogue-specific, so switching catalogue drops ids the new one lacks. */
    fun withCatalogue(catalogue: DiscoverCatalogue): DiscoverFilters {
        if (catalogue == this.catalogue) return this
        val allowed = DiscoverGenres.idsFor(catalogue)
        return copy(catalogue = catalogue, genreIds = genreIds intersect allowed)
    }

    fun buildParams(page: Int): Map<String, String> = buildMap {
        put("sort_by", sort.value(catalogue))
        put("include_adult", "false")
        put("language", "en-US")
        put("page", page.coerceIn(1, MAX_PAGE).toString())

        // Top-rated lists are junk without a vote floor; a minimum rating needs votes to mean
        // anything too.
        val minVotes = maxOf(
            if (sort == DiscoverSort.TOP_RATED) TOP_RATED_MIN_VOTES else 0,
            if (rating != DiscoverRating.ANY) RATED_MIN_VOTES else 0,
        )
        if (minVotes > 0) put("vote_count.gte", minVotes.toString())
        if (rating != DiscoverRating.ANY) put("vote_average.gte", rating.minimum.toString())

        val from = year.from
        val to = year.to
        if (from != null && to != null) {
            val field = if (catalogue.isTv) "first_air_date" else "primary_release_date"
            put("$field.gte", "$from-01-01")
            put("$field.lte", "$to-12-31")
        }

        language.code?.let { put("with_original_language", it) }
        if (genreIds.isNotEmpty()) put("with_genres", genreIds.sorted().joinToString(","))
    }

    companion object {
        const val MAX_PAGE = 500
        const val TOP_RATED_MIN_VOTES = 200
        const val RATED_MIN_VOTES = 50

        val DEFAULT = DiscoverFilters()
    }
}
