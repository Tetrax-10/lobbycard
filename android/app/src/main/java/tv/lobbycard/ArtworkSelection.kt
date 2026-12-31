package tv.lobbycard

import java.io.IOException

internal enum class ArtworkSelection(val label: String, val maximum: Int) {
    PRIMARY("1", 1), TWO("2", 2), THREE("3", 3), FIVE("5", 5), RANDOM("1 random", 1);

    companion object {
        fun saved(value: String?) = entries.firstOrNull { it.name == value } ?: PRIMARY
    }
}

/** Lazy so filtered titles and failed downloads leave room for later titles. */
internal fun artworkSelections(
    titles: List<TitleId>, selection: ArtworkSelection, limit: Int, previous: List<CachedCard>,
    stopped: () -> Boolean, selectPrimary: Boolean = false, load: (TitleId) -> List<String>
): Sequence<TitleId> = sequence {
    val target = (limit + selection.maximum - 1) / selection.maximum
    val seen = mutableSetOf<String>()
    var remaining = limit
    for ((index, title) in titles.distinctBy { it.path }.withIndex()) {
        if (stopped()) break
        if (selection == ArtworkSelection.PRIMARY && !selectPrimary) {
            yield(title)
            continue
        }
        val paths = try {
            load(title).distinct().filterNot { it in seen }
        } catch (_: IOException) {
            // The normal details call can still supply the primary image.
            yield(title)
            continue
        }
        if (paths.isEmpty()) continue
        val choices = if (selection == ArtworkSelection.RANDOM) {
            val last = previous.firstOrNull { it.titlePath == title.path }?.id
            val pool = paths.take(5)
            listOf(pool.filter { title.path + it != last }.ifEmpty { pool }.random())
        } else {
            val slots = (target - index).coerceAtLeast(1)
            val count = if (remaining > 0) (remaining + slots - 1) / slots else selection.maximum
            paths.take(minOf(count, selection.maximum))
        }
        remaining -= choices.size
        for (path in choices) {
            seen.add(path)
            yield(title.copy(backdrop = path))
        }
    }
}

/** Spread stills of each title through the rotation, retaining order for equal counts. */
internal fun <T> interleaveArtwork(items: List<T>, title: (T) -> String): List<T> {
    val groups = items.groupBy(title).mapValues { ArrayDeque(it.value) }.toMutableMap()
    if (groups.size == items.size) return items
    return buildList {
        var last: String? = null
        while (groups.isNotEmpty()) {
            val group = groups.entries.filter { it.key != last }.maxByOrNull { it.value.size }
                ?: groups.entries.first()
            add(group.value.removeFirst())
            last = group.key
            if (group.value.isEmpty()) groups.remove(group.key)
        }
    }
}
