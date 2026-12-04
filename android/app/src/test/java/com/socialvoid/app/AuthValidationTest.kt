package com.socialvoid.app

import com.socialvoid.app.feature.auth.AuthValidation
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AuthValidationTest {
    @Test fun emails() {
        assertNull(AuthValidation.email("a.b@example.com"))
        assertNotNull(AuthValidation.email("not-an-email"))
    }

    @Test fun usernames() {
        assertNull(AuthValidation.username("farhan_99"))
        assertNotNull(AuthValidation.username("ab"))
        assertNotNull(AuthValidation.username("Has Space"))
        assertNotNull(AuthValidation.username(".dot"))
        assertNotNull(AuthValidation.username("a..b"))
        assertNotNull(AuthValidation.username("x".repeat(31)))
    }

    @Test fun normalises() {
        assertEquals("farhan", AuthValidation.normalizeUsername("  @Farhan "))
    }

    private fun assertEquals(a: String, b: String) = org.junit.Assert.assertEquals(a, b)
}
