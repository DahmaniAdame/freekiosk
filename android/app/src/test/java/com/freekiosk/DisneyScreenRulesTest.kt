package com.freekiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shapes copied from Disney+ 26.23.1 and 26.13.0; the older one has no mainActivityRoot. */
class DisneyScreenRulesTest {
    private val screen = ScreenBox(0, 0, 2800, 1752)

    private fun node(id: String = "", desc: String = "", box: ScreenBox = screen, vararg children: ScreenNode<Unit>) =
        ScreenNode<Unit>(id, "", desc, box, children = children.toList())

    private fun verdict(root: ScreenNode<Unit>, inPlayer: Boolean = false) =
        DisneyScreenRules.evaluatePlayerOnly(root, inPlayer, screen)

    @Test
    fun pickerHidesOnlyProfileManagement() {
        val add = ScreenBox(1298, 595, 1502, 853)
        val edit = ScreenBox(2507, 0, 2791, 117)
        val picker = node("mainActivityContent", children = arrayOf(
            node("actionButton", box = edit),
            node("profilesContent", children = arrayOf(
                node(desc = "Access Eilaf's profile", box = ScreenBox(1447, 239, 1651, 561)),
                node(desc = "Add profile", box = add),
            )),
        ))
        assertEquals(false, DisneyScreenRules.isPlayer(picker))
        assertTrue(verdict(picker).allowed)
        assertEquals(listOf(edit, add), verdict(picker).screen.covers)
    }

    @Test
    fun otherPagesAreHidden() {
        val home = node("mainActivityContent", children = arrayOf(node("collectionRecyclerView")))
        assertEquals(false, DisneyScreenRules.isPlayer(home))
        assertFalse(verdict(home).allowed)
        assertEquals(listOf(screen), verdict(home).screen.covers)
    }

    @Test
    fun pinPromptHidesOnlyForgotPin() {
        val forgot = ScreenBox(51, 881, 2749, 929)
        val pin = node("mainActivityContent", children = arrayOf(node("profilesContent", children = arrayOf(
            node("enterPinRootView", children = arrayOf(node("enterPinForgotPinBtn", box = forgot))),
        ))))
        assertTrue(verdict(pin).allowed)
        assertEquals(listOf(forgot), verdict(pin).screen.covers)
    }

    @Test
    fun profilePagesThatAreNotThePickerAreHidden() {
        assertFalse(verdict(node("profilesContent", children = arrayOf(node("editProfileName")))).allowed)
        // Disney+'s account page lists the same tiles.
        assertFalse(verdict(node("optionsRoot", children = arrayOf(node(desc = "Access Eilaf's profile")))).allowed)
    }

    @Test
    fun creditsStayOpenAndNameTheSuggestedFilm() {
        val film = node("playbackRootView", children = arrayOf(node("videoView")))
        assertEquals(true, DisneyScreenRules.isPlayer(film))
        assertTrue(verdict(film, inPlayer = true).allowed)
        fun credits(header: String) = node("playbackRootView", children = arrayOf(
            node("up_next_header_text", desc = header), node("up_next_title_text", desc = "Coco"),
        ))
        assertEquals(true, DisneyScreenRules.isPlayer(credits("YOU MAY ALSO LIKE")))
        assertEquals("Coco", DisneyScreenRules.suggestion(credits("YOU MAY ALSO LIKE")))
        assertEquals(null, DisneyScreenRules.suggestion(credits("NEXT EPISODE")))
        assertEquals(false, DisneyScreenRules.isPlayer(node("playbackRootView", children = arrayOf(node("playbackEndedOverlay")))))
        assertTrue(DisneyScreenRules.playerState(node(children = arrayOf(node("progressBar")))).loading)
        assertEquals(null, DisneyScreenRules.isPlayer(node("content_title")))
    }

    @Test
    fun onlyTitleIdsAreAccepted() {
        assertTrue(DisneyTitles.isTitle("328b0ec7-6e50-4ead-aa7f-c8bb92e6f08a"))
        assertFalse(DisneyTitles.isTitle("../account"))
        assertFalse(DisneyTitles.isTitle("80100172"))
    }
}
