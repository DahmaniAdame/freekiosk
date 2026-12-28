package com.freekiosk

import android.app.Activity
import android.os.Bundle
import android.util.Log

/** Opens `freekiosk://netflix/<title id>` for the micro-app on screen (Homeflix), then finishes. */
class NetflixLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent?.data?.lastPathSegment.orEmpty()
        if (!OverlayService.openNetflixTitle(this, id)) Log.w("NetflixLinkActivity", "Netflix link ignored")
        finish()
    }
}
