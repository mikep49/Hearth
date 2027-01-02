package dev.hearth.casaos.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.FileUriExposedException
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.core.net.toUri

/**
 * Opens [intent] in another app. False if no app on the phone can, the one that would doesn't let others open it,
 * or it's for a `file:` address, which Android doesn't let apps hand over. It throws for all three, which would
 * close Hearth.
 */
fun Context.tryStartActivity(intent: Intent): Boolean = opens { startActivity(intent) }

/** The same as [tryStartActivity], for a screen that hands back a result, such as the file picker. */
fun <I> ActivityResultLauncher<I>.tryLaunch(input: I): Boolean = opens { launch(input) }

/**
 * Opens [url] in the phone's browser, or says there's none. A toast says it, since a snackbar would be hidden
 * behind the app's sheet, which is a window of its own.
 */
fun Context.openInBrowser(url: String) {
    val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (!tryStartActivity(intent)) {
        Toast.makeText(this, "There's no browser on this phone. Install one or turn one on.", Toast.LENGTH_LONG).show()
    }
}

/**
 * Opens the page to sign in to Tailscale on over Hearth, as a tab of the phone's browser with the accounts that are
 * signed in there. Browsers that can't do that open it as usual. Not inside Hearth: some accounts, Google's for one,
 * don't let you sign in there, and no one should have to type their password into another app.
 */
fun Activity.openSignInPage(url: String) {
    // What makes it a Custom Tab is this extra, even without a session. https://developer.chrome.com/docs/android/custom-tabs
    val session = Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) }
    if (!tryStartActivity(Intent(Intent.ACTION_VIEW, url.toUri()).putExtras(session))) openInBrowser(url)
}

private inline fun opens(open: () -> Unit): Boolean = try {
    open()
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
} catch (_: FileUriExposedException) {
    false
}
