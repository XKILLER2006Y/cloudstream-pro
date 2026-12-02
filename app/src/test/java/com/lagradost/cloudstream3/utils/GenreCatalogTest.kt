package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenreCatalogTest {

    @Test
    fun `byId and matchCategory resolve canonical genres`() {
        val action = GenreCatalog.byId("action")
        assertNotNull(action)
        assertEquals("Action", action?.label)
        assertEquals("action", GenreCatalog.matchCategory("Action")?.id)
        assertNull(GenreCatalog.byId("nonexistent"))
    }

    @Test
    fun `diacritics normalize cleanly before tokenization`() {
        assertEquals("action", GenreCatalog.matchCategory("Ação")?.id)
        assertEquals("action", GenreCatalog.matchCategory("Acción")?.id)
        assertEquals("comedy", GenreCatalog.matchCategory("Comédie")?.id)
        assertEquals("comedy", GenreCatalog.matchCategory("Komödie")?.id)
        assertEquals("anime", GenreCatalog.matchCategory("Animé")?.id)
        assertEquals("scifi", GenreCatalog.matchCategory("Ficção Científica")?.id)
        assertEquals("scifi", GenreCatalog.matchCategory("Ciencia Ficción")?.id)
        assertEquals("scifi", GenreCatalog.matchCategory("Bilim Kurgu")?.id)
        assertEquals("music", GenreCatalog.matchCategory("Música")?.id)
        assertEquals("romance", GenreCatalog.matchCategory("Romántico")?.id)
        assertEquals("mystery", GenreCatalog.matchCategory("Mystère")?.id)
    }

    @Test
    fun `compound categories match all member genres`() {
        val scifi = GenreCatalog.byId("scifi")!!
        val fantasy = GenreCatalog.byId("fantasy")!!
        val action = GenreCatalog.byId("action")!!
        val comedy = GenreCatalog.byId("comedy")!!

        assertEquals(setOf("fantasy", "scifi"), GenreCatalog.genreIdsIn("Sci-Fi & Fantasy"))
        assertTrue(GenreCatalog.matchesCategory("Sci-Fi & Fantasy", scifi))
        assertTrue(GenreCatalog.matchesCategory("Sci-Fi & Fantasy", fantasy))
        assertFalse(GenreCatalog.matchesCategory("Sci-Fi & Fantasy", action))

        assertEquals(setOf("action", "comedy"), GenreCatalog.genreIdsIn("Action & Comedy"))
        assertTrue(GenreCatalog.matchesCategory("Action & Comedy", action))
        assertTrue(GenreCatalog.matchesCategory("Action & Comedy", comedy))
    }

    @Test
    fun `stop words are stripped without dropping genre match`() {
        assertEquals("action", GenreCatalog.matchCategory("Latest Action Movies HD")?.id)
        assertEquals("comedy", GenreCatalog.matchCategory("Top Hindi Comedy Series")?.id)
    }

    @Test
    fun `substring collisions do not trigger false positives`() {
        assertTrue(GenreCatalog.genreIdsIn("Award Winners").isEmpty())
        assertTrue(GenreCatalog.genreIdsIn("Sportswear").isEmpty())
        assertNull(GenreCatalog.matchCategory("Award Winners"))
        assertNull(GenreCatalog.matchCategory("Sportswear"))
    }

    @Test
    fun `matchesTags handles matching, non-matching, null, and empty tag lists`() {
        val scifi = GenreCatalog.byId("scifi")!!
        val comedy = GenreCatalog.byId("comedy")!!

        assertTrue(GenreCatalog.matchesTags(listOf("Drama", "Science Fiction"), scifi))
        assertFalse(GenreCatalog.matchesTags(listOf("Drama", "Thriller"), scifi))
        assertFalse(GenreCatalog.matchesTags(null, comedy))
        assertFalse(GenreCatalog.matchesTags(emptyList(), comedy))
    }

    @Test
    fun `live action phrase is excluded from action genre unless explicit action remains`() {
        assertFalse("action" in GenreCatalog.genreIdsIn("Live Action"))
        assertEquals(setOf("anime"), GenreCatalog.genreIdsIn("Live Action Anime"))
        assertEquals(setOf("action"), GenreCatalog.genreIdsIn("Action Movies"))
        assertTrue("action" in GenreCatalog.genreIdsIn("Live Action & Action"))
    }

    @Test
    fun `expanded aliases match rom-com, k-drama, docuseries, true crime, martial arts, slasher, and sitcom`() {
        assertEquals(setOf("comedy", "romance"), GenreCatalog.genreIdsIn("Rom-Com"))
        assertEquals(setOf("drama"), GenreCatalog.genreIdsIn("K-Drama"))
        assertEquals(setOf("documentary"), GenreCatalog.genreIdsIn("Docuseries"))
        assertEquals(setOf("crime", "documentary"), GenreCatalog.genreIdsIn("True Crime"))
        assertEquals(setOf("action"), GenreCatalog.genreIdsIn("Martial Arts"))
        assertEquals(setOf("horror"), GenreCatalog.genreIdsIn("Slasher"))
        assertEquals(setOf("comedy"), GenreCatalog.genreIdsIn("Sitcom"))
    }

    @Test
    fun `matchesAllCategories and matchesAnyCategory handle multi-genre sets`() {
        val action = GenreCatalog.byId("action")!!
        val scifi = GenreCatalog.byId("scifi")!!
        val combo = listOf(action, scifi)

        assertTrue(GenreCatalog.matchesAllCategories("Action & Sci-Fi", combo))
        assertFalse(GenreCatalog.matchesAllCategories("Action Movies", combo))
        assertFalse(GenreCatalog.matchesAllCategories("Action Movies", emptyList()))

        assertTrue(GenreCatalog.matchesAnyCategory("Action Movies", combo))
        assertTrue(GenreCatalog.matchesAnyCategory("Sci-Fi Hits", combo))
        assertFalse(GenreCatalog.matchesAnyCategory("Romantic Comedy", combo))
        assertFalse(GenreCatalog.matchesAnyCategory("Action Movies", emptyList()))
    }

    @Test
    fun `orderedForProviders puts supported genres first in priority order`() {
        val ordered = GenreCatalog.orderedForProviders(listOf("Western Classics", "Horror Nights"))
        assertEquals("horror", ordered[0].id)
        assertEquals("western", ordered[1].id)
        assertEquals("action", ordered[2].id)
        assertEquals("comedy", ordered[3].id)
        assertEquals(GenreCatalog.all.size, ordered.size)
    }

    @Test
    fun `every canonical genre has unique priorityRank and at least one TMDB identifier`() {
        val ranks = GenreCatalog.all.map { it.priorityRank }
        assertEquals(GenreCatalog.all.size, ranks.toSet().size)
        for (genre in GenreCatalog.all) {
            assertTrue(
                "Genre ${genre.id} missing TMDB mapping",
                genre.tmdbMovieGenreId != null || genre.tmdbTvGenreId != null || genre.tmdbKeywordId != null,
            )
        }
    }
}
