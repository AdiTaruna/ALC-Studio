// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor

import android.app.Application
import android.content.Context
import app.concat.editor.api.ConcatApi
import app.concat.editor.engine.EngineBridge
import app.concat.editor.engine.EngineFactory
import app.concat.editor.export.ExportManager
import app.concat.editor.media.MediaCache
import app.concat.editor.models.ModelStore
import app.concat.editor.ui.settings.AppLanguage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** One editor per process: the API, and the export that outlives any screen. */
class ConcatApplication : Application() {
    override fun attachBaseContext(base: Context) {
        AppLanguage.defaultToMalayEarly(base)
        super.attachBaseContext(AppLanguage.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        AppLanguage.defaultToMalay(this)
        installAlcLogo()
        // ALC Studio: the ALC templates the APK ships, into the library once.
        Thread({ app.concat.editor.ui.projects.TemplateFiles.installBuiltIns(this) }, "alc-templates").start()
    }

    /**
     * ALC Studio: the turning ALC logo every export carries in its top right
     * corner. The engine reads it from a file, named in the environment
     * (concat-export's alc_logo.rs), so it is copied out of the APK once -
     * again only when an update brings a different one.
     */
    private fun installAlcLogo() {
        runCatching {
            val logo = File(filesDir, "alc-logo.gif")
            val bytes = assets.open("alc-logo.gif").use { it.readBytes() }
            if (!logo.exists() || logo.length() != bytes.size.toLong()) logo.writeBytes(bytes)
            android.system.Os.setenv("ALC_STUDIO_LOGO", logo.absolutePath, true)
        }.onFailure { android.util.Log.w("ALCStudio", "the ALC logo could not be installed", it) }
    }

    /** Work that belongs to the process, not to a screen: an export, a save on the way out. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val engine: Result<EngineBridge> by lazy { runCatching { EngineFactory.create(this) } }

    /** Why the engine could not start, or null. A release build shows this and nothing else. */
    val engineFailure: Throwable? get() = engine.exceptionOrNull()

    val api: ConcatApi by lazy { ConcatApi(engine.getOrThrow()) }
    val exports: ExportManager by lazy { ExportManager(this, api, scope) }
    val models: ModelStore by lazy { ModelStore(this, api, scope) }
    /** The timeline's filmstrips and waveforms, cached in memory. */
    val media: MediaCache by lazy { MediaCache(api, scope) }

    /**
     * Where new projects are made: "Concat" in the app's folder on shared
     * storage, which the phone's file manager shows, as the Slint app made
     * them; the private files folder on a phone without one.
     */
    val projectsDir: File get() = File(getExternalFilesDir(null) ?: filesDir, "Concat").apply { mkdirs() }

    /** Where picked files are copied: the engine reads paths, not content URIs. */
    val mediaDir: File get() = File(filesDir, "media").apply { mkdirs() }
}

val Context.concat: ConcatApplication get() = applicationContext as ConcatApplication
