// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 ALC Music International (ALC Studio)

package app.concat.editor.ui.projects

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * ALC Studio: templates as single files, so one made on one phone reaches
 * every artist's.
 *
 * A template is a self-contained folder in the engine's library
 * (concat-host's templates.rs: template.json, template.concat, assets/,
 * poster.jpg), its media paths relative to the folder, so the folder zipped
 * is the template: shared through WhatsApp, imported on another phone, or
 * shipped in the APK (one zip each in assets/templates) and installed at
 * first launch.
 */
object TemplateFiles {
    private const val MANIFEST = "template.json"
    private const val BUILT_IN_ASSETS = "templates"
    private const val PREFS = "alc.templates"
    private const val INSTALLED = "builtInInstalled"

    /** The engine's library: its config folder (XDG_CONFIG_HOME/app.concat.editor) holds templates/. */
    fun libraryDir(context: Context): File = File(context.filesDir, "app.concat.editor/templates").apply { mkdirs() }

    /** [template] packed into one zip under the cache's exports/, which the share sheet may read. */
    fun pack(context: Context, template: File, name: String): File {
        val exports = File(context.cacheDir, "exports").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().ifEmpty { "Templat" }
        val out = File(exports, "$safe.zip")
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            template.walkTopDown().filter { it.isFile }.forEach { file ->
                val relative = file.relativeTo(template).invariantSeparatorsPath
                zip.putNextEntry(ZipEntry("${template.name}/$relative"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return out
    }

    /**
     * Unpacks a template zip into the library, beside any of the same name
     * rather than over it. Returns the new folder; refuses a zip that holds
     * no template, and any entry that would land outside the library.
     */
    fun unpack(context: Context, input: InputStream): File {
        val library = libraryDir(context)
        val staging = File(context.cacheDir, "template-import-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            ZipInputStream(input.buffered()).use { zip ->
                val root = staging.canonicalFile
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val target = File(staging, entry.name).canonicalFile
                    if (!target.path.startsWith(root.path + File.separator)) throw IOException("bad entry ${entry.name}")
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { zip.copyTo(it) }
                    }
                }
            }
            // The template folder: the one holding template.json, at the top
            // or one level down (a zip made of the folder's contents, or of
            // the folder itself).
            val found = sequenceOf(staging).plus(staging.listFiles().orEmpty().asSequence().filter { it.isDirectory })
                .firstOrNull { File(it, MANIFEST).isFile }
                ?: throw IOException("not a template")
            val base = if (found == staging) "Templat" else found.name
            var destination = File(library, base)
            var copy = 2
            while (destination.exists()) destination = File(library, "$base ${copy++}")
            if (!found.renameTo(destination)) {
                found.copyRecursively(destination, overwrite = false)
            }
            return destination
        } finally {
            staging.deleteRecursively()
        }
    }

    /**
     * The templates the APK ships (assets/templates/NAME.zip), each installed
     * once: a template an artist later removes is not put back on them.
     */
    fun installBuiltIns(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val done = prefs.getStringSet(INSTALLED, emptySet()).orEmpty()
        val shipped = runCatching { context.assets.list(BUILT_IN_ASSETS).orEmpty() }.getOrDefault(emptyArray())
            .filter { it.endsWith(".zip") && it !in done }
        if (shipped.isEmpty()) return
        val installed = done.toMutableSet()
        for (name in shipped) {
            runCatching {
                context.assets.open("$BUILT_IN_ASSETS/$name").use { unpack(context, it) }
                installed += name
            }.onFailure { android.util.Log.w("ALCStudio", "built-in template $name", it) }
        }
        prefs.edit().putStringSet(INSTALLED, installed).apply()
    }
}
