package com.freekiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Picker and PIN prompt copied from Disney+ 26.23.1 on a Galaxy Tab S8+; the other shapes come from its layout files. */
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
        val picker = node("mainActivityRoot", children = arrayOf(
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
        val home = node("mainActivityRoot", children = arrayOf(node("collectionRecyclerView")))
        assertEquals(false, DisneyScreenRules.isPlayer(home))
        assertFalse(verdict(home).allowed)
        assertEquals(listOf(screen), verdict(home).screen.covers)
    }

    @Test
    fun pinPromptHidesOnlyForgotPin() {
        val forgot = ScreenBox(51, 881, 2749, 929)
        val pin = node("mainActivityRoot", children = arrayOf(node("profilesContent", children = arrayOf(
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
    fun playerIsAllowedUntilTheSuggestions() {
        val film = node("playbackRootView", children = arrayOf(node("videoView")))
        assertEquals(true, DisneyScreenRules.isPlayer(film))
        assertTrue(verdict(film, inPlayer = true).allowed)
        for (id in listOf("upNextContainer", "up_next_title_text", "upNextLiteButton", "playbackEndedOverlay")) {
            assertEquals(id, false, DisneyScreenRules.isPlayer(node("playbackRootView", children = arrayOf(node(id)))))
        }
        assertEquals(null, DisneyScreenRules.isPlayer(node("content_title")))
    }

    @Test
    fun onlyTitleIdsAreAccepted() {
        assertTrue(DisneyTitles.isTitle("328b0ec7-6e50-4ead-aa7f-c8bb92e6f08a"))
        assertFalse(DisneyTitles.isTitle("../account"))
        assertFalse(DisneyTitles.isTitle("80100172"))
    }
}
