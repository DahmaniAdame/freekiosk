package com.freekiosk

import android.app.Activity
import android.os.Bundle
import android.util.Log

/** Opens `freekiosk://netflix/<title id>` or `freekiosk://disney/<title id>` for the micro-app on screen (Homeflix), then finishes. */
class NetflixLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent?.data?.lastPathSegment.orEmpty()
        val allowed = intent?.data?.takeIf { it.isHierarchical }?.getQueryParameters("allowed").orEmpty()
        val opened = when (intent?.data?.host) {
            "netflix" -> OverlayService.openNetflixTitle(this, id, allowed)
            "disney" -> OverlayService.openDisneyTitle(this, id, allowed)
            else -> false
        }
        if (!opened) Log.w("NetflixLinkActivity", "Title link ignored")
        finish()
    }
}
