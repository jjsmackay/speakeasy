package io.github.jjsmackay.speakeasy.settings

import io.github.jjsmackay.speakeasy.settings.ServerUrlCheck.Invalid
import io.github.jjsmackay.speakeasy.settings.ServerUrlCheck.NotHttps
import io.github.jjsmackay.speakeasy.settings.ServerUrlCheck.Valid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlTest {
    @Test
    fun trailingSlashIsStripped() {
        assertEquals(Valid("https://speakr.example.com"), checkServerUrl("https://speakr.example.com/"))
    }

    @Test
    fun bareHostIsKept() {
        assertEquals(Valid("https://speakr.example.com"), checkServerUrl("https://speakr.example.com"))
    }

    @Test
    fun surroundingSpaceIsIgnored() {
        assertEquals(Valid("https://speakr.example.com"), checkServerUrl("  https://speakr.example.com/ "))
    }

    @Test
    fun pathPrefixIsKept() {
        assertEquals(Valid("https://speakr.example.com/speakr"), checkServerUrl("https://speakr.example.com/speakr/"))
    }

    @Test
    fun portIsKept() {
        assertEquals(Valid("https://speakr.example.com:8443"), checkServerUrl("https://speakr.example.com:8443/"))
    }

    @Test
    fun plainHttpIsRefused() {
        assertEquals(NotHttps, checkServerUrl("http://speakr.example.com"))
    }

    @Test
    fun missingSchemeIsRefused() {
        assertEquals(NotHttps, checkServerUrl("speakr.example.com"))
    }

    @Test
    fun garbageIsRefused() {
        assertEquals(NotHttps, checkServerUrl("not a url"))
        assertEquals(NotHttps, checkServerUrl(""))
        assertEquals(Invalid, checkServerUrl("https://"))
        assertEquals(Invalid, checkServerUrl("https://bad host"))
    }

    @Test
    fun credentialsQueryAndFragmentAreRefused() {
        assertEquals(Invalid, checkServerUrl("https://alex:secret@speakr.example.com"))
        assertEquals(Invalid, checkServerUrl("https://speakr.example.com/?a=b"))
        assertEquals(Invalid, checkServerUrl("https://speakr.example.com/#top"))
    }

    @Test
    fun sameServerComparesSchemeHostAndPort() {
        assertTrue(sameServer("https://speakr.example.com", "https://speakr.example.com/speakr"))
        assertTrue(sameServer("https://speakr.example.com", "https://SPEAKR.example.com:443"))
        assertFalse(sameServer("https://speakr.example.com", "https://other.example.com"))
        assertFalse(sameServer("https://speakr.example.com", "https://speakr.example.com:8443"))
        assertFalse(sameServer("https://speakr.example.com", "http://speakr.example.com"))
    }
}
