package net.nateshome.thermal

import net.nateshome.thermal.BuildConfig

/**
 * Single source of truth for runtime display identity.
 * Edit `brand/brand.properties` in the repo root to rename everywhere in one change.
 */
object AppBranding {
    val displayName: String get() = BuildConfig.APP_DISPLAY_NAME
    val slug: String get() = BuildConfig.APP_SLUG
    val tagline: String get() = BuildConfig.APP_TAGLINE
    val repo: String get() = BuildConfig.APP_REPO
    val applicationId: String get() = BuildConfig.APPLICATION_ID
    val versionName: String get() = BuildConfig.VERSION_NAME
    val versionCode: Int get() = BuildConfig.VERSION_CODE
    val githubReleasesUrl: String get() = "https://github.com/$repo"
}
