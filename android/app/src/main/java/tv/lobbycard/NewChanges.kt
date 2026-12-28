package tv.lobbycard

/** Unseen release changes that can show a blue dot until the matching screen is opened. */
internal object NewChanges {
    /** Release notes shown for the current version. Update when the next release ships. */
    const val NOTES_VERSION = "1.3.0"

    /** Version that introduced the refined glass rating boxes in Appearance. */
    const val APPEARANCE_VERSION = "1.3.0"

    const val PREFS_WHATS_NEW_SEEN = "whatsNewSeen"
    const val PREFS_APPEARANCE_SEEN = "appearanceSeen"

    private val ARCHIVED_NOTES = setOf("1.2.1", "1.2.2")

    fun baseVersion(versionName: String = BuildConfig.VERSION_NAME) = versionName.substringBefore("-")

    fun notesVersion(versionName: String = BuildConfig.VERSION_NAME): String =
        baseVersion(versionName).takeIf { it in ARCHIVED_NOTES } ?: NOTES_VERSION

    fun unseenWhatsNew(seen: String?, versionName: String = BuildConfig.VERSION_NAME) =
        seen != notesVersion(versionName)

    fun appearanceHasNew(versionName: String = BuildConfig.VERSION_NAME) =
        baseVersion(versionName) == APPEARANCE_VERSION

    fun unseenAppearance(seen: String?, versionName: String = BuildConfig.VERSION_NAME) =
        appearanceHasNew(versionName) && seen != baseVersion(versionName)
}
