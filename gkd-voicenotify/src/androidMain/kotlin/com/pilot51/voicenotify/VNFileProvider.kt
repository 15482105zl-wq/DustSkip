package com.pilot51.voicenotify

import androidx.core.content.FileProvider

/**
 * Our own FileProvider subclass, declared in the library manifest with the
 * "${applicationId}.fileprovider" authority the author's code addresses
 * (PreferencesViewModel.sendEmail builds it from context.packageName).
 *
 * This file is ours, not the author's: the manifest merger keys <provider>
 * elements by class name, so declaring androidx.core.content.FileProvider a
 * second time (GKD already declares it as "${applicationId}.provider")
 * conflicts on android:authorities and on FILE_PROVIDER_PATHS. A subclass
 * merges as a separate provider and behaves identically at runtime, since
 * FileProvider.getUriForFile only ever resolves by authority string.
 */
class VNFileProvider : FileProvider()
