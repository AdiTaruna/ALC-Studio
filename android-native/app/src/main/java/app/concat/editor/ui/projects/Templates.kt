// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.projects

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.icons.ConcatIcons
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import android.widget.Toast
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.concat.editor.R
import app.concat.editor.api.TemplateCard
import app.concat.editor.concat
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class TemplatesUi(
    val loading: Boolean = true,
    val templates: List<TemplateCard> = emptyList(),
    /** The template a project is being made from. */
    val making: String? = null,
    val message: String? = null,
)

/**
 * The template library: the same templates the window's Templates tab
 * shows. Using one asks for a file per slot, in the slots' order, and makes
 * a new project from the template with them.
 */
class TemplatesViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.concat
    private val _ui = MutableStateFlow(TemplatesUi())
    val ui: StateFlow<TemplatesUi> = _ui

    fun load() {
        viewModelScope.launch {
            val templates = runCatching { app.api.templates() }
            _ui.update {
                it.copy(loading = false, templates = templates.getOrDefault(emptyList()), message = templates.exceptionOrNull()?.message)
            }
        }
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }

    /** ALC Studio: [template] as one zip for the share sheet, handed to [onReady]. */
    fun share(template: TemplateCard, onReady: (Intent) -> Unit) {
        val context = getApplication<Application>()
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { TemplateFiles.pack(context, File(template.path), template.name) } }
                .onSuccess { zip ->
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", zip)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    onReady(Intent.createChooser(send, context.getString(R.string.phoneTemplates_share)))
                }
                .onFailure { error -> _ui.update { it.copy(message = error.message) } }
        }
    }

    /** ALC Studio: a template zip someone shared, added to the library. */
    fun importTemplate(uri: Uri) {
        val context = getApplication<Application>()
        viewModelScope.launch {
            val added = runCatching {
                withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The provider would not open $uri")
                    input.use { TemplateFiles.unpack(context, it) }
                }
            }
            val templates = runCatching { app.api.templates() }.getOrDefault(_ui.value.templates)
            val message = added.fold(
                onSuccess = { folder ->
                    val name = templates.firstOrNull { File(it.path).canonicalPath == folder.canonicalPath }?.name ?: folder.name
                    context.getString(R.string.phoneTemplates_imported, name)
                },
                onFailure = { context.getString(R.string.phoneTemplates_notTemplate) },
            )
            _ui.update { it.copy(templates = templates, message = message) }
        }
    }

    /** [template] made into a new project with [picked] in its slots, in order; [onOpen] gets the project. */
    fun use(template: TemplateCard, picked: List<Uri>, onOpen: (String) -> Unit) {
        if (picked.isEmpty()) return
        val context = getApplication<Application>()
        if (picked.size != template.slots.size) {
            _ui.update { it.copy(message = context.getString(R.string.phoneTemplates_needsFiles, template.slots.size, picked.size)) }
            return
        }
        _ui.update { it.copy(making = template.path) }
        viewModelScope.launch {
            try {
                val files = withContext(Dispatchers.IO) { picked.map { copyIn(it) } }
                val path = app.api.useTemplate(
                    template.path, app.projectsDir.absolutePath, template.name,
                    template.slots.zip(files).map { (slot, file) -> slot.mediaId to file.absolutePath },
                )
                app.api.close(path, save = true)
                _ui.update { it.copy(making = null) }
                onOpen(path)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _ui.update { it.copy(making = null, message = error.message) }
            }
        }
    }

    private fun copyIn(uri: Uri): File {
        val resolver = getApplication<Application>().contentResolver
        var name = "picked-${System.currentTimeMillis()}"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        val target = File(app.mediaDir, "${System.currentTimeMillis()}-${name.replace('/', '_')}")
        val input = resolver.openInputStream(uri) ?: throw IOException("The provider would not open $uri")
        input.use { stream -> target.outputStream().use { stream.copyTo(it, 1 shl 20) } }
        return target
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplatesSheet(onDismiss: () -> Unit, onOpen: (String) -> Unit, model: TemplatesViewModel = viewModel()) {
    val ui by model.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.load() }
    // ALC Studio: a template's slots are filled one file at a time, each with
    // the picker for its own kind (a gallery for a picture or a video, the
    // files for a song), so an artist never has to pick several at once and
    // a song cannot land in the picture's slot.
    var filling by remember { mutableStateOf<TemplateCard?>(null) }
    val chosen = remember { mutableStateListOf<Uri>() }
    var step by remember { mutableIntStateOf(0) }
    var round by remember { mutableIntStateOf(0) }
    val onSlotPicked: (Uri?) -> Unit = { uri ->
        if (uri == null) {
            filling = null
        } else {
            chosen.add(uri)
            step += 1
        }
    }
    val pickSlotVisual = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), onSlotPicked)
    val pickSlotFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), onSlotPicked)
    // ALC Studio: a shared template's zip, from WhatsApp's downloads or anywhere else.
    val pickTemplate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { model.importTemplate(it) }
    }
    val context = LocalContext.current
    LaunchedEffect(round, step) {
        val template = filling ?: return@LaunchedEffect
        val slots = template.slots
        if (step >= slots.size) {
            filling = null
            model.use(template, chosen.toList(), onOpen)
            return@LaunchedEffect
        }
        val slot = slots[step]
        val ask = when (slot.kind) {
            "image" -> R.string.phoneTemplates_pickImage
            "video" -> R.string.phoneTemplates_pickVideo
            else -> R.string.phoneTemplates_pickSound
        }
        Toast.makeText(context, context.getString(ask, step + 1, slots.size), Toast.LENGTH_LONG).show()
        when (slot.kind) {
            "image" -> pickSlotVisual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            "video" -> pickSlotVisual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            else -> pickSlotFile.launch(arrayOf("audio/*"))
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = ConcatColors.launchPanel) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mediaPane_templates), style = ConcatType.title, color = ConcatColors.fg, modifier = Modifier.weight(1f))
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp)).background(ConcatColors.raised)
                        .clickable { pickTemplate.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConcatIcon(ConcatIcons.Import, tint = ConcatColors.accent, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.phoneTemplates_import), style = ConcatType.label, color = ConcatColors.fg)
                }
            }
            if (ui.making != null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = Spacing.sm), color = ConcatColors.accent)
            ui.message?.let {
                Text(it, style = ConcatType.body, color = ConcatColors.fgMuted, modifier = Modifier.padding(vertical = Spacing.sm).clickable { model.dismissMessage() })
            }
            when {
                ui.loading -> Text(stringResource(R.string.phoneCommon_loading), style = ConcatType.body, color = ConcatColors.fgMuted, modifier = Modifier.padding(vertical = Spacing.xl))
                ui.templates.isEmpty() -> Text(
                    stringResource(R.string.phoneTemplates_none),
                    style = ConcatType.body,
                    color = ConcatColors.fgMuted,
                    modifier = Modifier.padding(vertical = Spacing.xl),
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(vertical = Spacing.md),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    items(ui.templates, key = { it.path }) { template ->
                        TemplateTile(
                            template,
                            enabled = ui.making == null,
                            onShare = { model.share(template) { context.startActivity(it) } },
                        ) {
                            if (template.slots.isEmpty()) {
                                model.use(template, emptyList(), onOpen)
                            } else {
                                chosen.clear()
                                step = 0
                                filling = template
                                round += 1
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TemplateTile(template: TemplateCard, enabled: Boolean, onShare: () -> Unit, onUse: () -> Unit) {
    val poster = remember(template.poster) { template.poster?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onUse)) {
        val ratio = if (template.width > 0 && template.height > 0) template.width.toFloat() / template.height else 9f / 16f
        val frame = Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(0.5f, 1.8f)).clip(RoundedCornerShape(12.dp))
            .border(1.dp, ConcatColors.line, RoundedCornerShape(12.dp))
        if (poster != null) {
            Image(poster, contentDescription = null, modifier = frame, contentScale = ContentScale.Crop)
        } else {
            Box(frame.background(ConcatColors.launchRaised), contentAlignment = Alignment.Center) {}
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(template.name, style = ConcatType.label, color = ConcatColors.fg, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
                Text(
                    if (template.slots.size == 1) stringResource(R.string.phoneTemplates_oneSlot)
                    else stringResource(R.string.phoneTemplates_slots, template.slots.size),
                    style = ConcatType.caption,
                    color = ConcatColors.fgDim,
                )
            }
            IconAction(ConcatIcons.Share, stringResource(R.string.phoneTemplates_share), onShare, size = 18.dp)
        }
    }
}
