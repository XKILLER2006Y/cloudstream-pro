package com.lagradost.cloudstream3.utils

import android.content.Context
import androidx.annotation.StringRes
import com.lagradost.cloudstream3.R
import java.text.Normalizer
import java.util.Locale

/**
 * Canonical genre catalog used by the genre filter.
 *
 * CloudStream providers only expose free-form homepage category names and optional
 * result tags, so matching is alias-based: a category such as "Action Movies",
 * "Sci-Fi & Fantasy" or "Comédie" resolves to the canonical genre below.
 */
object GenreCatalog {

    private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
    private val LIVE_ACTION_PHRASE = listOf("live", "action")

    data class Genre(
        val id: String,
        val label: String,
        @StringRes val labelRes: Int,
        val priorityRank: Int,
        val aliases: List<String>,
        val tmdbMovieGenreId: Int? = null,
        val tmdbTvGenreId: Int? = null,
        val tmdbOriginalLanguage: String? = null,
        val tmdbKeywordId: Int? = null,
    )

    private val STOP_WORDS = setOf(
        "movie", "movies", "film", "films", "series", "show", "shows", "tv",
        "web", "hindi", "english", "tamil", "telugu", "malayalam", "kannada",
        "dubbed", "dub", "sub", "subtitled", "dual", "audio", "and", "or",
        "the", "of", "all", "latest", "new", "popular", "trending", "top",
        "best", "more", "watch", "online", "free", "full",
    )

    val all: List<Genre> = listOf(
        Genre(
            id = "action",
            label = "Action",
            labelRes = R.string.genre_action,
            priorityRank = 1,
            aliases = listOf("action", "accion", "ação", "acao", "aksiyon", "akcja", "martial arts"),
            tmdbMovieGenreId = 28,
            tmdbTvGenreId = 10759,
        ),
        Genre(
            id = "adventure",
            label = "Adventure",
            labelRes = R.string.genre_adventure,
            priorityRank = 9,
            aliases = listOf("adventure", "aventura", "aventure", "abenteuer"),
            tmdbMovieGenreId = 12,
            tmdbTvGenreId = 10759,
        ),
        Genre(
            id = "animation",
            label = "Animation",
            labelRes = R.string.genre_animation,
            priorityRank = 13,
            aliases = listOf("animation", "animated", "animación", "animacion", "animação", "animacao"),
            tmdbMovieGenreId = 16,
            tmdbTvGenreId = 16,
        ),
        Genre(
            id = "anime",
            label = "Anime",
            labelRes = R.string.genre_anime,
            priorityRank = 8,
            aliases = listOf("anime", "animé", "animes"),
            tmdbMovieGenreId = 16,
            tmdbTvGenreId = 16,
            tmdbOriginalLanguage = "ja",
        ),
        Genre(
            id = "biography",
            label = "Biography",
            labelRes = R.string.genre_biography,
            priorityRank = 16,
            aliases = listOf("biography", "biopic", "biographical", "biografía", "biografia"),
            tmdbKeywordId = 9672,
        ),
        Genre(
            id = "comedy",
            label = "Comedy",
            labelRes = R.string.genre_comedy,
            priorityRank = 2,
            aliases = listOf("comedy", "comédie", "comedie", "comedia", "komödie", "komodie", "komedi", "rom com", "romcom", "sitcom"),
            tmdbMovieGenreId = 35,
            tmdbTvGenreId = 35,
        ),
        Genre(
            id = "crime",
            label = "Crime",
            labelRes = R.string.genre_crime,
            priorityRank = 11,
            aliases = listOf("crime", "crimen", "krimi", "criminal", "true crime"),
            tmdbMovieGenreId = 80,
            tmdbTvGenreId = 80,
        ),
        Genre(
            id = "documentary",
            label = "Documentary",
            labelRes = R.string.genre_documentary,
            priorityRank = 15,
            aliases = listOf("documentary", "documental", "documentaire", "dokumentation", "doku", "docuseries", "true crime"),
            tmdbMovieGenreId = 99,
            tmdbTvGenreId = 99,
        ),
        Genre(
            id = "drama",
            label = "Drama",
            labelRes = R.string.genre_drama,
            priorityRank = 3,
            aliases = listOf("drama", "drame", "dramma", "dramas", "k drama", "kdrama"),
            tmdbMovieGenreId = 18,
            tmdbTvGenreId = 18,
        ),
        Genre(
            id = "family",
            label = "Family",
            labelRes = R.string.genre_family,
            priorityRank = 14,
            aliases = listOf("family", "kids", "familia", "famille", "familie", "children"),
            tmdbMovieGenreId = 10751,
            tmdbTvGenreId = 10751,
        ),
        Genre(
            id = "fantasy",
            label = "Fantasy",
            labelRes = R.string.genre_fantasy,
            priorityRank = 10,
            aliases = listOf("fantasy", "fantasía", "fantasia", "fantastique", "fantasie"),
            tmdbMovieGenreId = 14,
            tmdbTvGenreId = 10765,
        ),
        Genre(
            id = "history",
            label = "History",
            labelRes = R.string.genre_history,
            priorityRank = 17,
            aliases = listOf("history", "historical", "historia", "histoire", "geschichte", "period"),
            tmdbMovieGenreId = 36,
        ),
        Genre(
            id = "horror",
            label = "Horror",
            labelRes = R.string.genre_horror,
            priorityRank = 5,
            aliases = listOf("horror", "terror", "horreur", "horrore", "slasher"),
            tmdbMovieGenreId = 27,
        ),
        Genre(
            id = "music",
            label = "Music",
            labelRes = R.string.genre_music,
            priorityRank = 19,
            aliases = listOf("music", "musical", "música", "musica", "musique", "musik"),
            tmdbMovieGenreId = 10402,
        ),
        Genre(
            id = "mystery",
            label = "Mystery",
            labelRes = R.string.genre_mystery,
            priorityRank = 12,
            aliases = listOf("mystery", "misterio", "mystère", "mystere", "mysterium"),
            tmdbMovieGenreId = 9648,
            tmdbTvGenreId = 9648,
        ),
        Genre(
            id = "romance",
            label = "Romance",
            labelRes = R.string.genre_romance,
            priorityRank = 7,
            aliases = listOf("romance", "romantic", "romántico", "romantico", "romantique", "romantik", "rom com", "romcom"),
            tmdbMovieGenreId = 10749,
        ),
        Genre(
            id = "scifi",
            label = "Sci-Fi",
            labelRes = R.string.genre_scifi,
            priorityRank = 6,
            aliases = listOf("sci fi", "scifi", "science fiction", "ciencia ficción", "ciencia ficcion", "ficção científica", "ficcao cientifica", "bilim kurgu"),
            tmdbMovieGenreId = 878,
            tmdbTvGenreId = 10765,
        ),
        Genre(
            id = "sport",
            label = "Sport",
            labelRes = R.string.genre_sport,
            priorityRank = 20,
            aliases = listOf("sport", "sports", "deporte", "deportes", "sportif"),
            tmdbKeywordId = 6075,
        ),
        Genre(
            id = "thriller",
            label = "Thriller",
            labelRes = R.string.genre_thriller,
            priorityRank = 4,
            aliases = listOf("thriller", "suspense", "thriler"),
            tmdbMovieGenreId = 53,
        ),
        Genre(
            id = "war",
            label = "War",
            labelRes = R.string.genre_war,
            priorityRank = 18,
            aliases = listOf("war", "guerra", "guerre", "krieg"),
            tmdbMovieGenreId = 10752,
            tmdbTvGenreId = 10768,
        ),
        Genre(
            id = "western",
            label = "Western",
            labelRes = R.string.genre_western,
            priorityRank = 21,
            aliases = listOf("western", "vaquero", "wester"),
            tmdbMovieGenreId = 37,
            tmdbTvGenreId = 37,
        ),
    )

    private val byIdMap = all.associateBy { it.id }

    private val aliasTokens: Map<String, List<List<String>>> = all.associate { genre ->
        genre.id to genre.aliases.map { tokenize(it) }.filter { it.isNotEmpty() }.distinct()
    }

    fun byId(id: String): Genre? = byIdMap[id]

    private fun tokenize(raw: String): List<String> =
        Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS_REGEX, "")
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
            .split(' ')
            .filter { it.isNotBlank() }

    /** All canonical genres detected in a free-form category name or tag. */
    fun genreIdsIn(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        val tokens = tokenize(raw)
        if (tokens.isEmpty()) return emptySet()
        val core = tokens.filterNot { it in STOP_WORDS }.ifEmpty { tokens }
        val actionTokens = stripSequence(tokens, LIVE_ACTION_PHRASE)
        val actionCore = stripSequence(core, LIVE_ACTION_PHRASE)

        val found = LinkedHashSet<String>()
        for (genre in all) {
            val aliases = aliasTokens[genre.id] ?: continue
            val candidateTokens = if (genre.id == "action") actionTokens else tokens
            val candidateCore = if (genre.id == "action") actionCore else core
            if (aliases.any { alias -> containsSequence(candidateCore, alias) || containsSequence(candidateTokens, alias) }) {
                found.add(genre.id)
            }
        }
        return found
    }

    /** First canonical genre for a category name, used to map homepage rows. */
    fun matchCategory(raw: String?): Genre? =
        genreIdsIn(raw).firstOrNull()?.let { byIdMap[it] }

    /** True when a category name mentions the target canonical genre (supports compound rows like "Sci-Fi & Fantasy"). */
    fun matchesCategory(raw: String?, genre: Genre): Boolean =
        genre.id in genreIdsIn(raw)

    /** True when a category name contains every genre in [genres]. */
    fun matchesAllCategories(raw: String?, genres: Collection<Genre>): Boolean {
        if (genres.isEmpty()) return false
        val detected = genreIdsIn(raw)
        return genres.all { it.id in detected }
    }

    /** True when a category name contains any genre in [genres]. */
    fun matchesAnyCategory(raw: String?, genres: Collection<Genre>): Boolean {
        if (genres.isEmpty()) return false
        val detected = genreIdsIn(raw)
        return genres.any { it.id in detected }
    }

    /** Returns canonical genre IDs detected across a provider's category names. */
    fun availableGenreIds(providerCategoryNames: Collection<String>): Set<String> {
        val available = LinkedHashSet<String>()
        for (name in providerCategoryNames) {
            available.addAll(genreIdsIn(name))
        }
        return available
    }

    /** Orders genres with provider-supported genres first, then by popularity priority rank. */
    fun orderedForProviders(providerCategoryNames: Collection<String>): List<Genre> {
        val available = availableGenreIds(providerCategoryNames)
        return all.sortedWith(
            compareBy<Genre> { if (it.id in available) 0 else 1 }
                .thenBy { it.priorityRank }
        )
    }

    /** Formats a localized display label for one or more selected genres (e.g. "Action + Sci-Fi"). */
    fun formatLabels(context: Context?, genres: List<Genre>): String =
        genres.joinToString(" + ") { genre ->
            context?.getString(genre.labelRes) ?: genre.label
        }

    /** True when a result's tags mention the selected genre. */
    fun matchesTags(tags: List<String>?, genre: Genre): Boolean {
        if (tags.isNullOrEmpty()) return false
        return tags.any { genre.id in genreIdsIn(it) }
    }

    private fun stripSequence(tokens: List<String>, phrase: List<String>): List<String> {
        if (phrase.isEmpty() || tokens.size < phrase.size) return tokens
        val out = ArrayList<String>(tokens.size)
        var i = 0
        while (i < tokens.size) {
            if (i + phrase.size <= tokens.size &&
                phrase.indices.all { j -> tokens[i + j] == phrase[j] }
            ) {
                i += phrase.size
            } else {
                out.add(tokens[i])
                i++
            }
        }
        return out
    }

    private fun containsSequence(haystack: List<String>, needle: List<String>): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        if (needle.size == 1) return haystack.contains(needle[0])
        var i = 0
        while (i + needle.size <= haystack.size) {
            var match = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return true
            i++
        }
        return false
    }
}
