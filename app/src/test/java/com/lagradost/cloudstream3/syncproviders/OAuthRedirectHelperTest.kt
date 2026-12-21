package com.lagradost.cloudstream3.syncproviders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthRedirectHelperTest {

    private val identifier = "com.example.app"

    @Test
    fun acceptsOnlyTheAppSchemeAndExactAuthority() {
        assertTrue(OAuthRedirectHelper.isValidRedirectUrl("cloudstreamapp://$identifier", identifier))
        assertTrue(OAuthRedirectHelper.isValidRedirectUrl("cloudstreamapp://$identifier/", identifier))
        assertTrue(
            OAuthRedirectHelper.isValidRedirectUrl(
                "CLOUDSTREAMAPP://$identifier?code=abc",
                identifier,
            )
        )

        assertFalse(OAuthRedirectHelper.isValidRedirectUrl("https://$identifier", identifier))
        assertFalse(
            OAuthRedirectHelper.isValidRedirectUrl(
                "cloudstreamapp://user@$identifier",
                identifier,
            )
        )
        assertFalse(
            OAuthRedirectHelper.isValidRedirectUrl(
                "cloudstreamapp://$identifier:443",
                identifier,
            )
        )
        assertFalse(
            OAuthRedirectHelper.isValidRedirectUrl(
                "cloudstreamapp://$identifier.evil.test",
                identifier,
            )
        )
        assertFalse(
            OAuthRedirectHelper.isValidRedirectUrl(
                "cloudstreamapp://$identifier/callback",
                identifier,
            )
        )
        assertFalse(OAuthRedirectHelper.isValidRedirectUrl("cloudstreamapp://$identifier", null))
        assertFalse(OAuthRedirectHelper.isValidRedirectUrl("cloudstreamapp://$identifier", " "))
    }

    @Test
    fun parsesQueryAndFragmentParameters() {
        val query = OAuthRedirectHelper.parseParams(
            "cloudstreamapp://$identifier/callback?code=abc&state=state-1"
        )
        assertEquals("abc", query["code"])
        assertEquals("state-1", query["state"])

        val fragment = OAuthRedirectHelper.parseParams(
            "cloudstreamapp://$identifier/callback#access_token=token-1&token_type=Bearer&state=s1"
        )
        assertEquals("token-1", fragment["access_token"])
        assertEquals("Bearer", fragment["token_type"])
        assertEquals("s1", fragment["state"])

        val slashFragment = OAuthRedirectHelper.parseParams(
            "cloudstreamapp://$identifier/#/access_token=token-2&state=s2"
        )
        assertEquals("token-2", slashFragment["access_token"])
        assertEquals("s2", slashFragment["state"])

        assertTrue(OAuthRedirectHelper.parseParams("cloudstreamapp://$identifier").isEmpty())
        assertTrue(OAuthRedirectHelper.parseParams("not a uri").isEmpty())
    }

    @Test
    fun statesMustMatchExactly() {
        assertTrue(OAuthRedirectHelper.statesMatch("abc", "abc"))
        assertFalse(OAuthRedirectHelper.statesMatch("abc", "abd"))
        assertFalse(OAuthRedirectHelper.statesMatch("", ""))
        assertFalse(OAuthRedirectHelper.statesMatch(null, "abc"))
        assertFalse(OAuthRedirectHelper.statesMatch("abc", null))
    }
}
