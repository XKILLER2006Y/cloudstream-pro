package com.lagradost.cloudstream3.utils

/**
 * Canonical genre catalog used by the genre filter.
 *
 * CloudStream providers only expose free-form homepage category names and optional
 * result tags, so matching is alias-based: a category such as "Action Movies",
 * "Sci-Fi & Fantasy" or "Comédie" resolves to the canonical genre below.
 */
object GenreCatalog {

    data class Genre(
        val id: String,
        val label: String,
        val aliases: List<String>,
    )

    private val STOP_WORDS = setOf(
        "movie", "movies", "film", "films", "series", "show", "shows", "tv",
        "web", "hindi", "english", "tamil", "telugu", "malayalam", "kannada",
        "dubbed", "dub", "sub", "subtitled", "dual", "audio", "and", "or",
        "the", "of", "all", "latest", "new", "popular", "trending", "top",
        "best", "more", "watch", "online", "free", "full",
    )

    val all: List<Genre> = listOf(
        Genre("action", "Action", listOf("action", "accion", "ação", "acao", "aksiyon", "akcja")),
        Genre("adventure", "Adventure", listOf("adventure", "aventura", "aventure", "abenteuer")),
        Genre("animation", "Animation", listOf("animation", "animated", "animación", "animacion", "animação", "animacao")),
        Genre("anime", "Anime", listOf("anime", "animé", "animes")),
        Genre("biography", "Biography", listOf("biography", "biopic", "biografía", "biografia")),
        Genre("comedy", "Comedy", listOf("comedy", "comédie", "comedie", "comedia", "komödie", "komodie", "komedi")),
        Genre("crime", "Crime", listOf("crime", "crimen", "krimi", "criminal")),
        Genre("documentary", "Documentary", listOf("documentary", "documental", "documentaire", "dokumentation", "doku")),
        Genre("drama", "Drama", listOf("drama", "drame", "dramma", "dramas")),
        Genre("family", "Family", listOf("family", "kids", "familia", "famille", "familie", "children")),
        Genre("fantasy", "Fantasy", listOf("fantasy", "fantasía", "fantasia", "fantastique", "fantasie")),
        Genre("history", "History", listOf("history", "historical", "historia", "histoire", "geschichte")),
        Genre("horror", "Horror", listOf("horror", "terror", "horreur", "horrore")),
        Genre("music", "Music", listOf("music", "musical", "música", "musica", "musique", "musik")),
        Genre("mystery", "Mystery", listOf("mystery", "misterio", "mystère", "mystere", "mysterium")),
        Genre("romance", "Romance", listOf("romance", "romantic", "romántico", "romantico", "romantique", "romantik")),
        Genre("scifi", "Sci-Fi", listOf("sci fi", "scifi", "science fiction", "ciencia ficción", "ciencia ficcion", "ficção científica", "ficcao cientifica")),
        Genre("sport", "Sport", listOf("sport", "sports", "deporte", "deportes", "sportif")),
        Genre("thriller", "Thriller", listOf("thriller", "suspense", "thriler")),
        Genre("war", "War", listOf("war", "guerra", "guerre", "krieg")),
        Genre("western", "Western", listOf("western", "vaquero", "wester")),
    )

    private val byIdMap = all.associateBy { it.id }

    private val aliasTokens: Map<String, List<List<String>>> = all.associate { genre ->
        genre.id to genre.aliases.map { tokenize(it) }.filter { it.isNotEmpty() }
    }

    fun byId(id: String): Genre? = byIdMap[id]

    private fun tokenize(raw: String): List<String> =
        raw.lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .split(' ')
            .filter { it.isNotBlank() }

    /** All canonical genres detected in a free-form category name or tag. */
    fun genreIdsIn(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        val tokens = tokenize(raw)
        if (tokens.isEmpty()) return emptySet()
        val core = tokens.filterNot { it in STOP_WORDS }.ifEmpty { tokens }

        val found = LinkedHashSet<String>()
        for (genre in all) {
            val aliases = aliasTokens[genre.id] ?: continue
            if (aliases.any { alias -> containsSequence(core, alias) || containsSequence(tokens, alias) }) {
                found.add(genre.id)
            }
        }
        return found
    }

    /** First canonical genre for a category name, used to map homepage rows. */
    fun matchCategory(raw: String?): Genre? =
        genreIdsIn(raw).firstOrNull()?.let { byId[it] }

    /** True when a result's tags mention the selected genre. */
    fun matchesTags(tags: List<String>?, genre: Genre): Boolean {
        if (tags.isNullOrEmpty()) return false
        return tags.any { genre.id in genreIdsIn(it) }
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
