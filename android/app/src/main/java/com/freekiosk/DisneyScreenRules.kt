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
 * picker, PIN prompt); the upNextLite and overlay ids only come from the layout files.
 */
object DisneyScreenRules {
    private val player = setOf("playbackRootView", "playbackRoot")
    private val endScreen = setOf(
        "upNextContainer", "upNextLiteButton", "upNextLiteAdvanced", "upNextLiteMetadata",
        "postPlayPivotTrayCta", "playbackEndedOverlay",
    )
    // shortcut: the picker's tiles have no ids and are matched in English, add labels for other languages.
    private val profileTile = Regex("^Access .* profile$", RegexOption.IGNORE_CASE)
    private val addProfile = Regex("^Add Profile$", RegexOption.IGNORE_CASE)
    private val blockedButtons = setOf("actionButton", "enterPinForgotPinBtn")

    /** shortcut: the next episode counts as an end screen too, tell them apart once a series was seen live. */
    private fun isEndScreen(id: String) = id in endScreen || id.startsWith("up_next_")

    /** True on the player, false on Disney+'s other pages and the suggestions after a film, null when unknown. */
    fun <T> isPlayer(root: ScreenNode<T>): Boolean? {
        val ids = root.all().map { it.id }.toSet()
        return when {
            "mainActivityContent" in ids || ids.any(::isEndScreen) -> false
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
