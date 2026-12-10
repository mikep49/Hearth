package dev.hearth.casaos.shortcuts

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.hearth.casaos.MainActivity
import dev.hearth.casaos.OpenPage
import dev.hearth.casaos.R

/**
 * The pages offered when the app icon is long-pressed: Terminal, Files and the Task manager.
 *
 * They're dynamic shortcuts, set when Hearth opens, rather than static ones from XML: Android starts a static
 * shortcut with a cleared task, which would close an open terminal session. These bring Hearth back as it was
 * and show the page there.
 */
object LauncherShortcuts {
    private const val ACTION_PREFIX = "dev.hearth.casaos.action.OPEN_"

    private data class Entry(val page: OpenPage, val id: String, val label: String, val icon: Int)

    private val entries = listOf(
        Entry(OpenPage.Terminal, "terminal", "Terminal", R.drawable.shortcut_terminal),
        Entry(OpenPage.Files, "files", "Files", R.drawable.shortcut_files),
        Entry(OpenPage.TaskManager, "task_manager", "Task manager", R.drawable.shortcut_tasks),
    )

    /** Opens Hearth on [page] of the server that's open, bringing back Hearth as it was rather than starting it afresh. */
    fun intent(context: Context, page: OpenPage): Intent = Intent(context, MainActivity::class.java)
        .setAction(ACTION_PREFIX + page.name)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** The page [intent] asks for, if it came from a shortcut or the Quick Settings tile. */
    fun pageOf(intent: Intent?): OpenPage? = pageOfAction(intent?.action)

    internal fun pageOfAction(action: String?): OpenPage? {
        val name = action?.takeIf { it.startsWith(ACTION_PREFIX) }?.removePrefix(ACTION_PREFIX) ?: return null
        return OpenPage.entries.firstOrNull { it.name == name }
    }

    /** Tells the launcher [page]'s shortcut was used, which some launchers use to order shortcuts and predictions. */
    fun reportUsed(context: Context, page: OpenPage) {
        val id = entries.firstOrNull { it.page == page }?.id ?: return
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, id) }
    }

    /** Sets the shortcuts, unless the launcher has them already. Called while Hearth is on screen, where Android doesn't limit it. */
    fun publish(context: Context) {
        runCatching {
            val current = ShortcutManagerCompat.getDynamicShortcuts(context).map { Triple(it.id, it.shortLabel.toString(), it.longLabel?.toString()) }
            if (current.toSet() == entries.map { Triple(it.id, it.label, null) }.toSet()) return
            ShortcutManagerCompat.setDynamicShortcuts(
                context,
                entries.mapIndexed { rank, e ->
                    ShortcutInfoCompat.Builder(context, e.id)
                        .setShortLabel(e.label)
                        .setIcon(IconCompat.createWithResource(context, e.icon))
                        .setIntent(intent(context, e.page))
                        .setRank(rank)
                        .build()
                },
            )
        }
    }
}
