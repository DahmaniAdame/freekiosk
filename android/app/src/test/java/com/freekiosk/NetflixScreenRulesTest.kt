package com.freekiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Node shapes copied from Netflix 9.96.1 on a Galaxy Tab S8+. */
class NetflixScreenRulesTest {
    private fun node(
        id: String = "", text: String = "", desc: String = "", top: Int = 0, bottom: Int = 2800,
        left: Int = 0, right: Int = 1752, click: Boolean = false, selected: Boolean = false,
        vararg children: ScreenNode<Unit>,
    ) = ScreenNode<Unit>(id, text, desc, ScreenBox(left, top, right, bottom), click, selected, children.toList())

    private fun check(vararg children: ScreenNode<Unit>) =
        NetflixScreenRules.evaluate(node(children = children), bottomReserve = 80)

    private fun title(text: String, top: Int) =
        node("PinotCarouselSection:PinotStandardSectionTreatment", top = top, bottom = top + 80,
            children = arrayOf(node(text = text, top = top, bottom = top + 80)))

    private fun row(entity: String, top: Int, bottom: Int) =
        node("PinotCarouselSection:PinotStandardSectionTreatment", top = top, bottom = bottom,
            children = arrayOf(node("PinotUIEntity:$entity", top = top, bottom = bottom, click = true)))

    @Test
    fun coversGameRowAndItsTitleButNotFilms() {
        val verdict = check(
            node("lolomo_scrollable_column", children = arrayOf(
                title("Animal Toons", 100), row("PinotStandardBoxshotEntityTreatment:Movie:Video:1", 200, 600),
                title("Fun for you", 700), row("PinotAppIconEntityTreatment:Game:Game:2", 800, 1200),
                title("Kids", 1300), row("PinotStandardBoxshotEntityTreatment:Show:Video:3", 1400, 1800),
            )),
        )
        assertFalse(verdict.leave)
        assertEquals(listOf(ScreenBox(0, 700, 1752, 780), ScreenBox(0, 800, 1752, 1200)), verdict.covers)
    }

    @Test
    fun searchResultsHideTheGameBannerWithoutLeaving() {
        val verdict = check(
            node("SearchResultsSuccess", top = 278, children = arrayOf(
                node(top = 330, bottom = 1148, children = arrayOf(
                    node("PinotTitleFocusedSubheadlineSectionTreatment", top = 330, bottom = 662,
                        children = arrayOf(node(click = true, children = arrayOf(node(text = "Get Game"))))),
                )),
                row("X:Movie:Video:1", 1200, 1700),
            )),
        )
        assertFalse(verdict.leave)
        assertEquals(listOf(ScreenBox(0, 330, 1752, 1148)), verdict.covers)
    }

    @Test
    fun coveredRowNeverHidesTabBar() {
        val verdict = check(
            node("lolomo_scrollable_column", children = arrayOf(row("X:Game:Game:2", 2000, 2800))),
            node("tab_bar_item_Home", top = 2500, bottom = 2600, click = true, selected = true),
        )
        assertEquals(listOf(ScreenBox(0, 2000, 1752, 2500)), verdict.covers)
    }

    @Test
    fun leavesGameClipsAndProfileFormPages() {
        assertTrue(check(node(text = "Get Game", click = true)).leave)
        assertTrue(check(
            node("tab_bar_item_Clips", selected = true), node("tab_bar_item_Home", click = true),
        ).exit != null)
        assertTrue(check(node(text = "Add Profile"), node(desc = "Cancel", click = true)).exit != null)
        assertTrue(check(node("promo_profile_gate_done_profile")).leave)
    }

    @Test
    fun coversTrailerRowAndPlayerClipButton() {
        val feed = check(node("lolomo_scrollable_column", children = arrayOf(
            title("Trailers You've Watched", 100), row("X:Movie:Video:1", 200, 600), title("Kids", 700),
        )))
        assertEquals(listOf(100, 200), feed.covers.map { it.top })
        val player = check(node("playButtonTestTag", desc = "Play", click = true), node(desc = "Moments", top = 2693, bottom = 2762))
        assertFalse(player.leave)
        assertEquals(listOf(ScreenBox(0, 2693, 1752, 2762)), player.covers)
    }

    @Test
    fun behindTheScenesTitleIsBlockedButNotASynopsis() {
        assertTrue(check(node(desc = "Play Our Planet: Behind the Scenes", click = true)).leave)
        val film = check(
            node(desc = "Play Moana", click = true),
            node(text = "A warm film about a family, with a long look behind the scenes of the island where they grew up together."),
        )
        assertFalse(film.leave)
        assertTrue(film.covers.isEmpty())
    }

    @Test
    fun profilePickerBlocksOnlyManagement() {
        val gate = check(
            node("promo_profile_gate_kids_profile", top = 1, bottom = 2, click = true),
            node("promo_profile_gate_add_profile", top = 3, bottom = 4, click = true),
            node("promo_profile_gate_edit_profile", top = 5, bottom = 6, click = true),
        )
        assertFalse(gate.leave)
        assertEquals(listOf(3, 5), gate.covers.map { it.top })

        val sheet = check(
            node("other_profile", desc = "Alae", top = 1, bottom = 2, click = true),
            node(desc = "Add", top = 3, bottom = 4),
        )
        assertFalse(sheet.leave)
        assertEquals(listOf(3), sheet.covers.map { it.top })
    }

    @Test
    fun coversTrailersTabAndItsContentWhenOpen() {
        val closed = check(node(desc = "Trailers & More", left = 900, top = 1200, bottom = 1300, click = true))
        assertEquals(listOf(ScreenBox(900, 1200, 1752, 1300)), closed.covers)
        val open = check(node(desc = "Trailers & More", left = 900, top = 1200, bottom = 1300, selected = true))
        assertTrue(ScreenBox(0, 1300, 1752, 2720) in open.covers)
        assertFalse(open.leave)
    }
}
