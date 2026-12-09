package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkPermissionTest {
    @Test
    fun `required only on api 37 plus with target 37 plus`() {
        assertFalse(LocalNetworkPermission.isRequired(deviceSdk = 36, targetSdk = 36))
        assertFalse(LocalNetworkPermission.isRequired(deviceSdk = 37, targetSdk = 36))
        assertFalse(LocalNetworkPermission.isRequired(deviceSdk = 36, targetSdk = 37))
        assertTrue(LocalNetworkPermission.isRequired(deviceSdk = 37, targetSdk = 37))
    }
}
