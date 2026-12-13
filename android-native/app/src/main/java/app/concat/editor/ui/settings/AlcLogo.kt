// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 ALC Music International (ALC Studio)

package app.concat.editor.ui.settings

import android.content.Context
import java.io.File

/**
 * ALC Studio: the turning ALC logo every export carries in its top right
 * corner (concat-export's alc_logo.rs), and the switch for it in Settings.
 *
 * The engine is told the logo's path once, through the environment, before
 * it starts; the switch only removes the file or puts it back, so nothing
 * in the environment changes while an export reads it. On by default.
 */
object AlcLogo {
    private const val ENV = "ALC_STUDIO_LOGO"
    private const val ASSET = "alc-logo.gif"
    private const val PREFS = "alc.logo"
    private const val ON = "on"

    private fun file(context: Context) = File(context.filesDir, ASSET)

    fun isOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, true)

    /** At launch, before the engine: names the file, then lays it down or takes it away. */
    fun install(context: Context) {
        runCatching {
            android.system.Os.setenv(ENV, file(context).absolutePath, true)
            apply(context)
        }.onFailure { android.util.Log.w("ALCStudio", "the ALC logo could not be installed", it) }
    }

    /** The switch in Settings. */
    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ON, on).apply()
        runCatching { apply(context) }
            .onFailure { android.util.Log.w("ALCStudio", "the ALC logo switch", it) }
    }

    private fun apply(context: Context) {
        val logo = file(context)
        if (!isOn(context)) {
            logo.delete()
            return
        }
        val bytes = context.assets.open(ASSET).use { it.readBytes() }
        if (!logo.exists() || logo.length() != bytes.size.toLong()) {
            // Written beside and moved in, so an export never reads half a file.
            val part = File(logo.path + ".part")
            part.writeBytes(bytes)
            part.renameTo(logo)
        }
    }
}
