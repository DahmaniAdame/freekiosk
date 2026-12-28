package com.freekiosk

import android.content.Intent
import android.net.Uri

/** Disney+ as a player for titles opened from a micro-app page such as Homeflix. */
object DisneyTitles {
    const val PACKAGE = "com.disney.disneyplus"
    private val TITLE_ID = Regex("^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$")

    fun isTitle(id: String): Boolean = TITLE_ID.matches(id)

    fun launchIntent(id: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.disneyplus.com/play/$id")).setPackage(PACKAGE)
}

/**
 * Hides everything in Disney+ except the player, the profile picker and the profile PIN prompt.
 * Ids read from the live screens of Disney+ 26.13.0 (player, film end) and 26.23.1 (player,
 * picker, PIN prompt); upNextLiteButton, progressBar and the overlay only come from the layout files.
 */
object DisneyScreenRules {
    private val player = setOf("playbackRootView", "playbackRoot")
    private val playSuggestion = setOf("up_next_progress_image", "up_next_image", "upNextLiteButton")
    // shortcut: "You may also like" is matched in English, add the text for other languages.
    private val otherFilm = Regex("also like", RegexOption.IGNORE_CASE)
    // shortcut: the picker's tiles have no ids and are matched in English, add labels for other languages.
    private val profileTile = Regex("^Access .* profile$", RegexOption.IGNORE_CASE)
    private val addProfile = Regex("^Add Profile$", RegexOption.IGNORE_CASE)
    private val blockedButtons = setOf("actionButton", "enterPinForgotPinBtn")

    fun isSuggestionButton(id: String): Boolean = id in playSuggestion

    /** Name of the other film offered during the credits; null for the next episode of a series. */
    fun <T> suggestion(root: ScreenNode<T>): String? {
        val nodes = root.all().toList()
        if (nodes.none { it.id == "up_next_header_text" && otherFilm.containsMatchIn(it.label()) }) return null
        return nodes.firstOrNull { it.id == "up_next_title_text" }?.label()
    }

    fun <T> playerState(root: ScreenNode<T>): PlayerState<T> {
        val nodes = root.all().toList()
        return PlayerState(
            loading = nodes.any { it.id == "progressBar" },
            title = nodes.firstOrNull { it.id == "seekBarTitle" }?.label()?.ifEmpty { null },
            offersOther = suggestion(root) != null,
        )
    }

    /** True on the player and its credits, false on Disney+'s other pages, null when unknown. */
    fun <T> isPlayer(root: ScreenNode<T>): Boolean? {
        val ids = root.all().map { it.id }.toSet()
        return when {
            "mainActivityContent" in ids || "playbackEndedOverlay" in ids -> false
            ids.any { it in player } -> true
            else -> null
        }
    }

    fun <T> evaluatePlayerOnly(root: ScreenNode<T>, inPlayer: Boolean, screen: ScreenBox): PlayerOnlyVerdict<T> {
        val nodes = root.all().toList()
        val ids = nodes.map { it.id }.toSet()
        if (inPlayer) return PlayerOnlyVerdict(ScreenVerdict(emptyList()), true, null)
        val picker = "profilesContent" in ids && nodes.any { profileTile.matches(it.description) }
        if (picker || "enterPinRootView" in ids) {
            val covers = nodes.filter { it.id in blockedButtons || addProfile.matches(it.label()) }.map { it.bounds }.filterNot { it.isEmpty }.distinct()
            return PlayerOnlyVerdict(ScreenVerdict(covers), true, null)
        }
        return PlayerOnlyVerdict(ScreenVerdict(listOf(screen)), false, null)
    }
}
