package com.lagradost.cloudstream3.ui.result

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.discover.TmdbCatalog
import com.lagradost.cloudstream3.ui.discover.TmdbJson
import com.lagradost.cloudstream3.ui.discover.TmdbTitle
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

/** One TMDB credit, ready for filtering and display as a provider search card. */
internal data class FilmographyCredit(
    val card: SearchResponse,
    val popularity: Double,
    val year: Int?,
    val isTv: Boolean,
    val language: String?,
)

/**
 * Resolves a cast entry to a TMDB person, then loads that person's combined movie and TV credits.
 *
 * TMDB only supplies the catalogue. Tapping a credit starts an ordinary provider search, so TMDB
 * never serves streams.
 */
internal class ActorFilmographyRepository(
    private val request: suspend (String, Map<String, String>) -> String = TmdbCatalog::request,
) {
    @Serializable
    private data class PersonSearchResponse(
        @JsonProperty("results") @SerialName("results") val results: List<Person>? = null,
    )

    @Serializable
    private data class Person(
        @JsonProperty("id") @SerialName("id") val id: Int? = null,
        @JsonProperty("name") @SerialName("name") val name: String? = null,
        @JsonProperty("profile_path") @SerialName("profile_path") val profilePath: String? = null,
    )

    @Serializable
    private data class CombinedCredits(
        @JsonProperty("cast") @SerialName("cast") val cast: List<TmdbTitle>? = null,
    )

    suspend fun load(actor: Actor): List<FilmographyCredit> {
        val personId = resolvePersonId(actor) ?: return emptyList()
        val text = request(
            "/person/$personId/combined_credits",
            mapOf("language" to "en-US"),
        )
        val cast = TmdbJson.decodeFromString<CombinedCredits>(text).cast.orEmpty()

        return cast.asSequence()
            .filter { it.mediaType == "movie" || it.mediaType == "tv" }
            .filter { it.usable }
            .distinctBy { it.mediaType to it.id }
            .sortedWith(
                compareByDescending<TmdbTitle> { it.popularity ?: 0.0 }
                    .thenByDescending { it.year ?: 0 }
            )
            .mapNotNull { title -> title.toFilmographyCredit() }
            .toList()
    }

    private suspend fun resolvePersonId(actor: Actor): Int? {
        val actorName = actor.name.trim().takeIf { it.isNotEmpty() } ?: return null
        val people = TmdbJson.decodeFromString<PersonSearchResponse>(
            request(
                "/search/person",
                mapOf(
                    "query" to actorName,
                    "language" to "en-US",
                    "include_adult" to "false",
                ),
            )
        ).results.orEmpty().filter { (it.id ?: 0) > 0 }

        // Profile image filenames survive TMDB's size variants and disambiguate same-name actors.
        val imageFile = actor.image.imageFileName()
        val person = people.firstOrNull {
            imageFile != null && it.profilePath.imageFileName() == imageFile
        } ?: people.firstOrNull {
            it.name.equals(actorName, ignoreCase = true)
        } ?: people.firstOrNull()
        return person?.id
    }

    private fun TmdbTitle.toFilmographyCredit(): FilmographyCredit? {
        val card = toSearchResponse() ?: return null
        return FilmographyCredit(
            card = card,
            popularity = popularity ?: 0.0,
            year = year,
            isTv = isTv(),
            language = originalLanguage,
        )
    }

    private fun String?.imageFileName(): String? = this
        ?.substringBefore('?')
        ?.substringBefore('#')
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }
}
