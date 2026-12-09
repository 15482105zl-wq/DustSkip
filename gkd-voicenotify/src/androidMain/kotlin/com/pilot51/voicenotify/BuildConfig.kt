package com.pilot51.voicenotify

/**
 * The two BuildConfig fields the author's code reads (PreferenceHelper,
 * PreferencesViewModel, SupportDialog, BackupDialog).
 *
 * This file is ours, not the author's: AGP does not generate BuildConfig for
 * a library module, and the multiplatform Android plugin exposes neither an
 * `android { }` block nor the AGP LibraryExtension, so buildConfigField
 * cannot be set from the module build file (both spellings fail CI
 * configuration). The values are exactly the ones the import plan
 * prescribes: APPLICATION_ID "com.dustan.skipread", VERSION_NAME "1.4.4".
 */
object BuildConfig {
    const val APPLICATION_ID: String = "com.dustan.skipread"
    const val VERSION_NAME: String = "1.4.4"
}
