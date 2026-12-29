package io.github.achooluv.lumolinkapp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionTest {
    @Test fun editKeepsTransferIdentityOnlyForTheSameServerAndAccount() {
        val original = DavServer("original", "电脑", "http://example.test/", "alice", "password")
        val other = original.copy(id = "other", username = "bob")
        val profiles = listOf(original, other)
        assertEquals(original, profileForLogin(profiles, original, normalizeAddress("example.test")!!, "alice"))
        assertEquals(other, profileForLogin(profiles, original, original.baseUrl, "bob"))
        assertNull(profileForLogin(profiles, original, original.baseUrl, "charlie"))
        assertNull(profileForLogin(profiles, original, "http://different.test/", "alice"))
    }
}
