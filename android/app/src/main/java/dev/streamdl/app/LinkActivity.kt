package dev.streamdl.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dev.streamdl.app.ui.addons.AppLinks

/**
 * A `stremio://` link tapped in the browser. It has no screen of its own: it hands the link to the
 * shared UI, brings the app forward and is gone. The UI shows what the link is; only the user's
 * tap on Install installs anything.
 *
 * An activity of its own and not a filter on [MainActivity], which a browser would start a second
 * time, in its own task. The app is opened as its icon and its notifications do it: the main
 * activity comes forward, never a second one (CLEAR_TOP: also when the player is on top of it).
 *
 * The link is never logged: an addon's address can hold the user's keys.
 */
class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data
        if (savedInstanceState == null && link?.scheme.equals("stremio", ignoreCase = true)) {
            AppLinks.open(link.toString())
            packageManager.getLaunchIntentForPackage(packageName)?.let { app ->
                app.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                startActivity(app)
            }
        }
        finish() // before onResume: Theme.NoDisplay asks for it
    }
}
