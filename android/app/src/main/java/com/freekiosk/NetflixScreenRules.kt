package com.freekiosk

data class ScreenBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val isEmpty get() = right <= left || bottom <= top
}

/** One visible node of Netflix's screen; [source] is the live node, absent in tests. */
class ScreenNode<T>(
    val id: String,
    val text: String,
    val description: String,
    val bounds: ScreenBox,
    val clickable: Boolean = false,
    val selected: Boolean = false,
    val children: List<ScreenNode<T>> = emptyList(),
    val source: T? = null,
    val password: Boolean = false,
) {
    fun all(): Sequence<ScreenNode<T>> = sequence {
        yield(this@ScreenNode)
        children.forEach { yieldAll(it.all()) }
    }

    fun label(): String = text.ifBlank { description }.trim()
}

/** [covers] are hidden and untouchable. [leave] means the page itself is blocked: click [exit], else Back. */
class ScreenVerdict<T>(
    val covers: List<ScreenBox>,
    val leave: Boolean = false,
    val exit: ScreenNode<T>? = null,
    val scroller: ScreenNode<T>? = null,
)

/** [allowed]: something the child may use is showing. [next]: button leading to the profile sheet. */
class PlayerOnlyVerdict<T>(
    val screen: ScreenVerdict<T>,
    val allowed: Boolean,
    val next: ScreenNode<T>?,
    val sheet: Boolean = false,
)

/**
 * What the player shows. [title]: the film's name, only while the controls are up.
 * [credits]: button that lets the credits run instead of the next video. [offersOther]: another film is offered.
 */
class PlayerState<T>(
    val loading: Boolean,
    val title: String?,
    val offersOther: Boolean,
    val credits: ScreenNode<T>? = null,
)

/**
 * Decides which parts of Netflix a child must not reach: clips, games, trailers/behind the scenes,
 * and profile management. Choosing another profile stays possible.
 *
 * Netflix's Compose test tags are matched first because they do not depend on the language.
 * shortcut: labels without a tag are matched in English only, add translations if a profile uses another language.
 */
object NetflixScreenRules {
    private val gameEntity = Regex(":Game(:|$)")
    private val blockedNavigation =
        Regex("^(tab_bar_item|content_bar_chip|content_bar_item)_(Games?|Clips?)$", RegexOption.IGNORE_CASE)
    private val clipsTab = Regex("^tab_bar_item_Clips?$", RegexOption.IGNORE_CASE)
    private val profileManagement =
        Regex("^(promo_profile_gate_(add|edit|done)_profile|(add|edit|manage)_profiles?)$")
    private val gameAction = Regex("^(Get|Play|Install|Open) Game$", RegexOption.IGNORE_CASE)
    private val extrasTab = Regex("^(Trailers|Trailers & More|Trailers & Extras|Games)$", RegexOption.IGNORE_CASE)
    private val behindTheScenes =
        Regex("behind[ -]the[ -]scenes|\\bthe making of\\b", RegexOption.IGNORE_CASE)
    private val blockedRowTitle =
        Regex("behind[ -]the[ -]scenes|^trailers\\b|mobile games|^games\\b|\\bclips\\b", RegexOption.IGNORE_CASE)
    private val editProfileTitle = Regex("^(Add|Edit|Manage) Profiles?$", RegexOption.IGNORE_CASE)
    private val addProfileTile = Regex("^Add( Profile)?$", RegexOption.IGNORE_CASE)
    private val behindTheScenesPlayer = Regex("^(Play|Resume) .*(behind[ -]the[ -]scenes|the making of)", RegexOption.IGNORE_CASE)
    // The player's clip maker: "Moments" is the button's description, "Clip" its visible label.
    private val clipButton = Regex("^(Moments|Clip)$", RegexOption.IGNORE_CASE)
    // A title, not a synopsis that happens to mention filming.
    private const val MAX_TITLE_LENGTH = 80
    private val headerButton = Regex("^View and manage (downloads|notifications)")
    private val leaveButton = Regex("^(Navigate up|Cancel)$", RegexOption.IGNORE_CASE)

    /** Previews of other films, which start by themselves after the credits. The countdown during the credits is not one. */
    private fun isEndScreen(id: String) =
        id.startsWith("PostPlay") && "Episod" !in id && id != "PostPlaySeasonRenewal"

    fun <T> playerState(root: ScreenNode<T>): PlayerState<T> {
        val nodes = root.all().toList()
        val countdown = nodes.any { it.id == "PostPlaySeasonRenewal" }
        return PlayerState(
            loading = nodes.any { it.id == "loadingIndicatorTestTag" },
            title = nodes.firstOrNull { it.id == "playerTopBarTitleTestTag" }
                ?.all()?.map { it.label() }?.firstOrNull { it.isNotEmpty() },
            offersOther = countdown,
            // Without the button, a tap on the picture is what brings the credits back.
            credits = if (!countdown) null else
                nodes.firstOrNull { it.id == "WatchCreditsButtonTestTag" }?.all()?.firstOrNull { it.clickable }
                    ?: nodes.firstOrNull { it.id == "playerTappableContainerTestTag" && it.clickable },
        )
    }

    /** True on the player, false on a page to browse or the suggestions after a film, null when it shows neither (loading, or a menu over the player). */
    fun <T> isPlayer(root: ScreenNode<T>): Boolean? {
        val nodes = root.all().toList()
        return when {
            nodes.any { isEndScreen(it.id) } -> false
            // The credits screen has buttons such as My List, like the pages below.
            nodes.any { it.id == "PostPlaySeasonRenewal" } -> true
            nodes.any { it.id.startsWith("tab_bar_item_") || it.id.startsWith("Pinot") ||
                it.id == "lolomo_scrollable_column" || it.description == "My List" || it.description == "More Like This" } -> false
            nodes.any { it.id == "playerTappableContainerTestTag" || it.id == "playPauseButtonTestTag" || it.description == "Video Player" } -> true
            else -> null
        }
    }

    /** Leaves the bottom-right [size] square free for FreeKiosk's own close button. */
    fun keepCloseButton(covers: List<ScreenBox>, screen: ScreenBox, size: Int): List<ScreenBox> =
        covers.flatMap { box ->
            val left = screen.right - size
            val top = screen.bottom - size
            if (box.right <= left || box.bottom <= top) listOf(box)
            else listOf(box.copy(bottom = top), box.copy(top = maxOf(box.top, top), right = left)).filterNot { it.isEmpty }
        }

    /**
     * Player-only mode: hides the whole screen except the player, the profile picker, the
     * profile sheet (only when it was asked for) and the profile PIN prompt.
     */
    fun <T> evaluatePlayerOnly(
        root: ScreenNode<T>,
        inPlayer: Boolean,
        switching: Boolean,
        screen: ScreenBox,
        bottomReserve: Int,
    ): PlayerOnlyVerdict<T> {
        val nodes = root.all().toList()
        val pin = nodes.any { it.password }
        val gate = nodes.any { it.id.startsWith("promo_profile_gate_") }
        val regular = evaluate(root, bottomReserve)
        if (inPlayer || pin || gate) return PlayerOnlyVerdict(regular, true, null)
        val profiles = nodes.filter { it.id == "current_profile" || it.id == "other_profile" }.map { it.bounds }
        if (switching && profiles.isNotEmpty()) {
            val left = profiles.minOf { it.left }
            val top = profiles.minOf { it.top }
            val right = profiles.maxOf { it.right }
            val bottom = profiles.maxOf { it.bottom }
            val around = listOf(
                ScreenBox(screen.left, screen.top, screen.right, top),
                ScreenBox(screen.left, bottom, screen.right, screen.bottom),
                ScreenBox(screen.left, top, left, bottom),
                ScreenBox(right, top, screen.right, bottom),
            ).filter { it.right > it.left && it.bottom > it.top }
            return PlayerOnlyVerdict(ScreenVerdict(around + regular.covers, regular.leave, regular.exit, null), true, null, sheet = true)
        }
        // shortcut: the profile button is found by its English label, add labels for other languages.
        val next = if (!switching) null else
            nodes.firstOrNull { it.clickable && it.description.startsWith("Change or manage the profile") }
                ?: nodes.firstOrNull { it.id == "tab_bar_item_MyNetflix" && !it.selected }
        return PlayerOnlyVerdict(ScreenVerdict(listOf(screen), false, null, null), false, next)
    }

    fun <T> evaluate(root: ScreenNode<T>, bottomReserve: Int): ScreenVerdict<T> {
        val nodes = root.all().toList()
        // Home and My Netflix tag their list; search results are recognised by the rows inside.
        val feed = nodes.firstOrNull { it.id == "lolomo_scrollable_column" }
            ?: nodes.firstOrNull { node -> node.children.any { it.id.startsWith("PinotCarouselSection") } }

        if (nodes.any { clipsTab.matches(it.id) && it.selected }) {
            return ScreenVerdict(
                listOf(root.bounds), true, nodes.firstOrNull { it.id == "tab_bar_item_Home" && it.clickable },
            )
        }
        if (feed == null && isBlockedPage(nodes)) {
            return ScreenVerdict(
                listOf(root.bounds), true,
                nodes.firstOrNull { it.clickable && leaveButton.matches(it.description.trim()) },
            )
        }

        // The menu, tab bar and FreeKiosk's own close button must stay usable above a covered row.
        val tabBarTop = nodes.filter { it.id.startsWith("tab_bar_item_") }.minOfOrNull { it.bounds.top }
        val floor = minOf(tabBarTop ?: Int.MAX_VALUE, root.bounds.bottom - bottomReserve)
        val ceiling = nodes.filter { it.id == "content_bar_lazy_row" || headerButton.containsMatchIn(it.description) }
            .maxOfOrNull { it.bounds.bottom } ?: root.bounds.top
        fun clip(box: ScreenBox) =
            box.copy(top = maxOf(box.top, ceiling), bottom = minOf(box.bottom, floor))

        val covers = mutableListOf<ScreenBox>()
        nodes.filter { blockedNavigation.matches(it.id) || profileManagement.matches(it.id) }
            .mapTo(covers) { it.bounds }

        // The in-app profile sheet has no tag on its Add tile.
        if (nodes.any { it.id == "current_profile" || it.id == "other_profile" }) {
            nodes.filter { addProfileTile.matches(it.label()) }.mapTo(covers) { it.bounds }
        }
        nodes.filter { it.clickable && editProfileTitle.matches(it.label()) }.mapTo(covers) { it.bounds }

        val rows = feed?.children.orEmpty()
        val blockedRows = rows.map(::isBlockedRow).toMutableList()
        rows.forEachIndexed { index, row ->
            if (blockedRows[index] || !isRowTitle(row)) return@forEachIndexed
            val titleBlocked = row.all().any { blockedRowTitle.containsMatchIn(it.text) }
            if (titleBlocked && index + 1 < rows.size) blockedRows[index + 1] = true
            blockedRows[index] = titleBlocked || blockedRows.getOrElse(index + 1) { false }
        }
        rows.filterIndexed { index, _ -> blockedRows[index] }.mapTo(covers) { clip(it.bounds) }

        // Search results, grids and collections list tiles outside the home feed.
        val rowNodes = rows.filterIndexed { index, _ -> blockedRows[index] }.flatMap { it.all() }.toSet()
        nodes.filter {
            it !in rowNodes &&
                (gameEntity.containsMatchIn(it.id) ||
                    (it.label().length <= MAX_TITLE_LENGTH && behindTheScenes.containsMatchIn(it.label())))
        }.mapTo(covers) { clip(it.bounds) }
        nodes.filter { clipButton.matches(it.label()) }.mapTo(covers) { it.bounds }

        nodes.filter { extrasTab.matches(it.description.trim()) && (it.clickable || it.selected) }.forEach { tab ->
            covers += clip(tab.bounds)
            if (tab.selected) {
                covers += clip(
                    ScreenBox(root.bounds.left, tab.bounds.bottom, root.bounds.right, root.bounds.bottom),
                )
            }
        }
        return ScreenVerdict(covers.filterNot { it.isEmpty }.distinct(), scroller = feed)
    }

    private fun <T> isBlockedPage(nodes: List<ScreenNode<T>>): Boolean =
        nodes.any {
            it.id == "promo_profile_gate_done_profile" ||
                it.description.startsWith("Featured game ") ||
                (it.clickable && behindTheScenesPlayer.containsMatchIn(it.description)) ||
                (it.clickable && gameAction.matches(it.label()))
        } ||
            // Netflix's profile form: its toolbar title plus a Cancel or Back button.
            (nodes.any { !it.clickable && editProfileTitle.matches(it.text.trim()) } &&
                nodes.any { it.clickable && leaveButton.matches(it.description.trim()) } &&
                nodes.none { it.id.startsWith("promo_profile_gate") || it.id == "other_profile" })

    private fun <T> isRowTitle(row: ScreenNode<T>): Boolean =
        row.all().none { it.id.startsWith("PinotUIEntity") } && row.all().any { it.text.isNotBlank() }

    private fun <T> isBlockedRow(row: ScreenNode<T>): Boolean = row.all().any {
        gameEntity.containsMatchIn(it.id) ||
            it.id.contains("TrailersSection") ||
            it.id.contains("MobileFeed") ||
            gameAction.matches(it.text.trim())
    }
}
