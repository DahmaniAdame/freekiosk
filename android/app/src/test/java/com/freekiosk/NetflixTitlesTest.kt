package com.freekiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetflixTitlesTest {
    @Test
    fun acceptsOnlyNetflixTitleIdsAndTheProfileTile() {
        assertTrue(NetflixTitles.isTile("com.netflix.mediaclient", "70126574"))
        assertTrue(NetflixTitles.isTile("com.netflix.mediaclient", "profiles"))
        assertFalse(NetflixTitles.isTile("com.netflix.mediaclient", "70126574/../browse"))
        assertFalse(NetflixTitles.isTile("local.microstation", "70126574"))
    }

    @Test
    fun readsNameAndPosterFromTheTitlePage() {
        val page = """<meta data-rh="true" property="og:title" content="Watch Our Planet | Netflix Official Site"/>
            <meta data-rh="true" property="og:image" content="https://occ-0.1.nflxso.net/a.jpg?r=1&amp;b=2"/>"""
        assertEquals(NetflixTitles.Info("Our Planet", "https://occ-0.1.nflxso.net/a.jpg?r=1&b=2"), NetflixTitles.parseInfo(page))
        assertNull(NetflixTitles.parseInfo(page.replace("nflxso.net/", "nflxso.net.evil.com/"))!!.posterUrl)
        assertNull(NetflixTitles.parseInfo("<html></html>"))
    }

    @Test
    fun onlyTheStreamingAppsHaveAPage() {
        assertEquals("netflix", NetflixTitles.pageFor(NetflixChildFilter.PACKAGE))
        assertEquals("disney", NetflixTitles.pageFor(DisneyTitles.PACKAGE))
        assertEquals(null, NetflixTitles.pageFor("com.example.game"))
    }
}
