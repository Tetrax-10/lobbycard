package tv.lobbycard

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.PreviewPrograms
import android.media.tv.TvContract.WatchNextPrograms
import android.os.Build
import androidx.annotation.RequiresApi

internal data class ChannelOptions(val selected: Set<String> = emptySet(), val limit: Int = 5) {
    companion object {
        val limits = listOf(3, 5, 10, 15)
        fun load(p: SharedPreferences) = ChannelOptions(
            p.getStringSet("focusChannels", null).orEmpty().toSet(),
            p.getInt("focusChannelLimit", 5).takeIf { it in limits } ?: 5)
    }

    fun save(edit: SharedPreferences.Editor) = edit.putStringSet("focusChannels", selected)
        .putInt("focusChannelLimit", limit)

    /** Prepare the first card of each row before moving deeper into any one row. */
    fun plan(rows: List<List<FocusedTitle>>): List<FocusedTitle> = (0 until limit)
        .flatMap { index -> rows.mapNotNull { it.getOrNull(index) } }
        .distinctBy { Triple(it.normalized, it.movie, it.year) }
}

internal data class FocusChannel(val key: String, val label: String, val id: Long? = null, val app: String = "")

/** Android's published preview rows; Projectivy can independently hide or reorder them. */
internal object FocusChannels {
    const val PERMISSION = "android.permission.READ_TV_LISTINGS"
    val watchNext = FocusChannel("watchNext", "Watch Next")

    /** Keep existing package/id selection keys, even when two publishers have the same display name. */
    fun byApp(channels: List<FocusChannel>) = channels.filter { it.id != null }
        .groupBy { it.key.substringBefore('/') }.values
        .map { group -> group.sortedBy { it.label.lowercase() } }
        .sortedBy { it.first().app.lowercase() }

    fun allowed(c: Context) = Build.VERSION.SDK_INT >= 26 &&
        c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun appName(c: Context, pkg: String) = try {
        c.packageManager.getApplicationInfo(pkg, 0).loadLabel(c.packageManager).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    fun discover(c: Context): List<FocusChannel> {
        if (Build.VERSION.SDK_INT < 26 || !allowed(c)) return emptyList()
        val rows = mutableListOf<FocusChannel>()
        val names = mutableMapOf<String, String>()
        // TvProvider disallows SQL selection for ordinary apps. Ignore live TV and locked rows.
        val columns = arrayOf("_id", Channels.COLUMN_PACKAGE_NAME, Channels.COLUMN_DISPLAY_NAME,
            Channels.COLUMN_TYPE, Channels.COLUMN_LOCKED)
        c.contentResolver.query(Channels.CONTENT_URI, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(3) != Channels.TYPE_PREVIEW || cursor.getInt(4) != 0) continue
                val id = cursor.getLong(0)
                val pkg = cursor.getString(1) ?: continue
                val name = cursor.getString(2)?.trim().orEmpty()
                val app = names.getOrPut(pkg) { appName(c, pkg) }
                rows.add(FocusChannel("$pkg/$id", name.ifBlank { app }, id, app))
            }
        } ?: error("TV channels unavailable")
        return listOf(watchNext) + rows
    }

    @RequiresApi(26)
    fun titles(c: Context, options: ChannelOptions): List<FocusedTitle> {
        if (!allowed(c) || options.selected.isEmpty()) return emptyList()
        val rows = discover(c).filter { it.key in options.selected }.map { channel ->
            val uri = channel.id?.let { TvContract.buildPreviewProgramsUriForChannel(it) }
                ?: WatchNextPrograms.CONTENT_URI
            val rank = if (channel.id == null) WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS
                else PreviewPrograms.COLUMN_WEIGHT
            val columns = arrayOf(PreviewPrograms.COLUMN_TITLE, PreviewPrograms.COLUMN_TYPE,
                PreviewPrograms.COLUMN_BROWSABLE)
            val titles = mutableListOf<FocusedTitle>()
            c.contentResolver.query(uri, columns, null, null, "$rank DESC, _id ASC")?.use { cursor ->
                while (titles.size < options.limit && cursor.moveToNext()) {
                    if (cursor.getInt(2) == 0) continue
                    val type = if (cursor.isNull(1)) null else cursor.getInt(1)
                    FocusedTitle.parse(cursor.getString(0), type)?.let { titles.add(it) }
                }
            }
            titles
        }
        return options.plan(rows)
    }
}
