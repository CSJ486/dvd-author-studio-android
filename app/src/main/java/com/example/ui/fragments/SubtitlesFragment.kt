package com.example.ui.fragments

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.data.FontImportResult
import com.example.data.ImportedFontRecord
import com.example.data.MenuAndSubtitleRenderer
import com.example.data.SrtAssParser
import com.example.data.SubtitleFontManager
import com.example.domain.DvdLanguages
import com.example.domain.Formatters
import com.example.domain.SubtitleAlign
import com.example.domain.SubtitleCue
import com.example.domain.SubtitlePosition
import com.example.domain.SubtitleStyle
import com.example.domain.SubtitleTrack
import com.example.ui.UiHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.Locale

class SubtitlesFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var selectedTitleId: String? = null
    private var activeTrackId: String? = null
    private var pendingImportTitleId: String? = null
    private var customLangCode: String? = null
    private var importedFonts: List<ImportedFontRecord> = emptyList()
    private var lastTitleLabels: List<String> = emptyList()
    private var lastTitleIds: List<String> = emptyList()
    private var lastFontLabels: List<String> = emptyList()
    private var lastFontIds: List<String> = emptyList()
    private var activeStyle: SubtitleStyle = SubtitleStyle()
    private var isUpdatingUi = false
    private var previewJob: Job? = null
    private var lastPreviewBitmap: Bitmap? = null

    private companion object {
        const val KEY_SELECTED_TITLE_ID = "sub_selected_title_id"
        const val KEY_ACTIVE_TRACK_ID = "sub_active_track_id"
        const val KEY_PENDING_IMPORT_TITLE_ID = "sub_pending_import_title_id"
    }

    private val textColorValues = intArrayOf(
        0xFFFFFFFF.toInt(),
        0xFFFFEB3B.toInt(),
        0xFF00E5FF.toInt(),
        0xFFE0E0E0.toInt(),
        0xFFAEEA00.toInt()
    )
    private val outlineColorValues = intArrayOf(
        0xFF000000.toInt(),
        0xFF263238.toInt(),
        0xFF0D1B2A.toInt()
    )

    private var pendingExportSrtTrackId: String? = null

    private val importSubLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val capturedTitleId = pendingImportTitleId
            pendingImportTitleId = null
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            val titles = app.project.value.videoTitles
            val tid = listOfNotNull(capturedTitleId, selectedTitleId)
                .firstOrNull { id -> titles.any { it.id == id } }
                ?: run {
                    Toast.makeText(requireContext(), "Add a DVD-Video title first.", Toast.LENGTH_SHORT).show()
                    return@registerForActivityResult
                }
            selectedTitleId = tid
            val targetTitle = titles.firstOrNull { it.id == tid }
            val titleFps = targetTitle?.fps ?: 25.0
            val titleLabel = targetTitle?.let { "Title ${it.titleNumber}" } ?: "Title"
            val existingForTitle = app.project.value.subtitles.count { it.titleId == tid }
            if (existingForTitle >= 32) {
                Toast.makeText(requireContext(), "DVD-Video supports up to 32 subtitle streams per title.", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val lang = selectedLanguageCode()
            val styleSnapshot = activeStyle
            val remainingSlots = (32 - existingForTitle).coerceAtLeast(0)
            val resolver = requireContext().applicationContext.contentResolver

            viewLifecycleOwner.lifecycleScope.launch {
                val imported = mutableListOf<SubtitleTrack>()
                val formatSummary = mutableListOf<String>()
                val warnings = mutableListOf<String>()
                val errors = mutableListOf<String>()

                withContext(Dispatchers.IO) {
                    uris.forEachIndexed { idx, uri ->
                        if (idx >= remainingSlots) {
                            val name = runCatching { app.storage.getDisplayName(uri, "subtitle") }.getOrDefault("subtitle")
                            errors.add("$name: Skipped (DVD-Video limit of 32 subtitle tracks per title reached).")
                            return@forEachIndexed
                        }
                        runCatching {
                            resolver.takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        val name = runCatching { app.storage.getDisplayName(uri, "subtitles.srt") }
                            .getOrDefault("subtitles.srt")
                        when (val readRes = app.repository.readSubtitleTextFromUri(uri, name)) {
                            is com.example.data.ProjectRepository.SubtitleReadResult.Error -> {
                                errors.add("$name: ${readRes.reason}")
                            }
                            is com.example.data.ProjectRepository.SubtitleReadResult.Text -> {
                                val parsed = SrtAssParser.parseAutoDetailed(readRes.content, name, defaultFps = titleFps)
                                if (!parsed.isSuccess) {
                                    errors.add("$name: ${parsed.error}")
                                } else {
                                    if (parsed.warning.isNotBlank()) {
                                        warnings.add("$name: ${parsed.warning}")
                                    }
                                    val track = SubtitleTrack(
                                        titleId = tid,
                                        trackName = name.substringBeforeLast('.').ifBlank { name },
                                        fileName = name,
                                        sourceUri = uri.toString(),
                                        language = lang,
                                        isDefault = (existingForTitle == 0 && imported.isEmpty()),
                                        cues = parsed.cues,
                                        verticalOffsetPx = styleSnapshot.bottomMarginPx,
                                        style = styleSnapshot
                                    )
                                    imported.add(track)
                                    formatSummary.add("${parsed.format} (${parsed.cues.size} cues)")
                                }
                            }
                        }
                    }
                }

                if (!isAdded) return@launch
                if (imported.isNotEmpty()) {
                    activeTrackId = imported.last().id
                    app.updateProject { p -> p.copy(subtitles = p.subtitles + imported) }
                    schedulePreview()
                    val msg = if (imported.size == 1) {
                        "Imported ${imported[0].fileName} to $titleLabel · ${formatSummary[0]}"
                    } else {
                        "Imported ${imported.size} subtitle tracks to $titleLabel (${imported.sumOf { it.cues.size }} total cues)"
                    }
                    Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
                }
                if (errors.isNotEmpty() || warnings.isNotEmpty()) {
                    val dialogTitle = when {
                        errors.isNotEmpty() && imported.isEmpty() -> "Could Not Import Subtitle(s)"
                        errors.isNotEmpty() -> "Subtitle Import Notices"
                        else -> "Subtitle Timing Note"
                    }
                    val body = buildString {
                        if (errors.isNotEmpty()) {
                            appendLine("Errors (${errors.size}):")
                            errors.forEach { appendLine("• $it") }
                        }
                        if (warnings.isNotEmpty()) {
                            if (isNotEmpty()) appendLine()
                            appendLine("Warnings (${warnings.size}):")
                            warnings.forEach { appendLine("• $it") }
                        }
                    }.trim()
                    UiHelpers.showErrorDialog(requireContext(), dialogTitle, body)
                }
            }
        }

    private val exportSrtLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { uri ->
            val trackId = pendingExportSrtTrackId
            pendingExportSrtTrackId = null
            if (uri == null || trackId == null) return@registerForActivityResult
            val track = app.project.value.subtitles.firstOrNull { it.id == trackId } ?: return@registerForActivityResult
            val resolver = requireContext().applicationContext.contentResolver
            viewLifecycleOwner.lifecycleScope.launch {
                val err = withContext(Dispatchers.IO) {
                    try {
                        val shifted = SrtAssParser.applySyncOffset(track.cues, track.syncOffsetMs)
                        val srtText = SrtAssParser.toSrt(shifted)
                        resolver.openOutputStream(uri)?.use { out ->
                            out.write(srtText.toByteArray(Charsets.UTF_8))
                        } ?: error("Output stream unavailable")
                        null
                    } catch (t: Throwable) {
                        com.example.service.BuildDiagnostics.formatThrowable("Export SRT", t)
                    }
                }
                if (!isAdded) return@launch
                if (err == null) {
                    Toast.makeText(requireContext(), "Exported ${track.cues.size} cues as SRT", Toast.LENGTH_SHORT).show()
                } else {
                    UiHelpers.showErrorDialog(requireContext(), "Could Not Export SRT", err)
                }
            }
        }

    private val importFontLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            viewLifecycleOwner.lifecycleScope.launch {
                val res = SubtitleFontManager.importFontFromUri(requireContext(), uri)
                when (res) {
                    is FontImportResult.Success -> {
                        val rec = res.record
                        refreshFontSpinner(selectFontId = rec.id)
                        updateActiveStyle {
                            it.copy(
                                customFontId = rec.id,
                                customFontPath = rec.filePath,
                                customFontName = rec.familyName
                            )
                        }
                        Toast.makeText(requireContext(), "Imported font: ${rec.familyName}", Toast.LENGTH_SHORT).show()
                    }
                    is FontImportResult.Failure -> {
                        UiHelpers.showErrorDialog(
                            requireContext(),
                            "Could Not Import Font",
                            "Cause: ${res.reason}\nFix: Choose a valid .TTF or .OTF font file accessible on your device."
                        )
                    }
                }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_subtitles, container, false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        selectedTitleId?.let { outState.putString(KEY_SELECTED_TITLE_ID, it) }
        activeTrackId?.let { outState.putString(KEY_ACTIVE_TRACK_ID, it) }
        pendingImportTitleId?.let { outState.putString(KEY_PENDING_IMPORT_TITLE_ID, it) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (savedInstanceState != null) {
            selectedTitleId = savedInstanceState.getString(KEY_SELECTED_TITLE_ID) ?: selectedTitleId
            activeTrackId = savedInstanceState.getString(KEY_ACTIVE_TRACK_ID) ?: activeTrackId
            pendingImportTitleId = savedInstanceState.getString(KEY_PENDING_IMPORT_TITLE_ID) ?: pendingImportTitleId
        }
        val spTitle = view.findViewById<Spinner>(R.id.sp_sub_title)
        val spLang = view.findViewById<Spinner>(R.id.sp_sub_lang)
        val btnCustomLang = view.findViewById<Button>(R.id.btn_sub_custom_lang)
        val spFont = view.findViewById<Spinner>(R.id.sp_sub_font)
        val btnImportFont = view.findViewById<Button>(R.id.btn_sub_import_font)
        val btnRemoveFont = view.findViewById<Button>(R.id.btn_sub_remove_font)
        val btnResetFont = view.findViewById<Button>(R.id.btn_sub_reset_font)

        val cbAutoWrap = view.findViewById<CheckBox>(R.id.cb_sub_autowrap)
        val cbBold = view.findViewById<CheckBox>(R.id.cb_sub_bold)
        val cbItalic = view.findViewById<CheckBox>(R.id.cb_sub_italic)
        val spAlign = view.findViewById<Spinner>(R.id.sp_sub_align)
        val spPos = view.findViewById<Spinner>(R.id.sp_sub_position)
        val spTextColor = view.findViewById<Spinner>(R.id.sp_sub_text_color)
        val spOutlineColor = view.findViewById<Spinner>(R.id.sp_sub_outline_color)

        val sbFontSize = view.findViewById<SeekBar>(R.id.sb_sub_font_size)
        val tvFontSize = view.findViewById<TextView>(R.id.tv_sub_font_size_label)
        val sbMaxLines = view.findViewById<SeekBar>(R.id.sb_sub_max_lines)
        val tvMaxLines = view.findViewById<TextView>(R.id.tv_sub_max_lines_label)
        val sbHMargin = view.findViewById<SeekBar>(R.id.sb_sub_hmargin)
        val tvHMargin = view.findViewById<TextView>(R.id.tv_sub_hmargin_label)
        val sbMargin = view.findViewById<SeekBar>(R.id.sb_sub_margin)
        val tvMargin = view.findViewById<TextView>(R.id.tv_sub_margin_label)
        val sbSpacing = view.findViewById<SeekBar>(R.id.sb_sub_spacing)
        val tvSpacing = view.findViewById<TextView>(R.id.tv_sub_spacing_label)
        val sbOutline = view.findViewById<SeekBar>(R.id.sb_sub_outline)
        val tvOutline = view.findViewById<TextView>(R.id.tv_sub_outline_label)
        val sbShadow = view.findViewById<SeekBar>(R.id.sb_sub_shadow)
        val tvShadow = view.findViewById<TextView>(R.id.tv_sub_shadow_label)
        val sbBg = view.findViewById<SeekBar>(R.id.sb_sub_bg)
        val tvBg = view.findViewById<TextView>(R.id.tv_sub_bg_label)

        UiHelpers.bindStringListSpinner(spLang, DvdLanguages.labelsForSpinner(), 0)
        UiHelpers.bindSpinner(spAlign, R.array.subtitle_alignments, 1)
        UiHelpers.bindSpinner(spPos, R.array.subtitle_positions, 0)
        UiHelpers.bindSpinner(spTextColor, R.array.subtitle_color_presets, 0)
        UiHelpers.bindSpinner(spOutlineColor, R.array.subtitle_outline_colors, 0)
        refreshFontSpinner(selectFontId = activeStyle.customFontId)

        spTitle.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                val titles = app.project.value.videoTitles
                val picked = titles.getOrNull(pos) ?: return
                if (picked.id == selectedTitleId) return
                selectedTitleId = picked.id
                val firstTrack = app.project.value.subtitles.firstOrNull { it.titleId == selectedTitleId }
                activeTrackId = firstTrack?.id
                if (firstTrack != null) {
                    activeStyle = firstTrack.style
                    applyStyleToControls(view, activeStyle)
                }
                renderTracks(view)
                schedulePreview()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spLang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                customLangCode = null
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnCustomLang.setOnClickListener {
            val input = EditText(requireContext()).apply {
                hint = "2-letter ISO 639-1 code (e.g. pl, tr, sv)"
                setText(customLangCode.orEmpty())
            }
            AlertDialog.Builder(requireContext())
                .setTitle("Custom Subtitle Language Code")
                .setView(input)
                .setPositiveButton("Use") { _, _ ->
                    val code = input.text.toString().trim().lowercase(Locale.US)
                    if (!DvdLanguages.isValidCode(code)) {
                        Toast.makeText(requireContext(), "Enter 2 lowercase letters or leave empty for None.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    customLangCode = code
                    Toast.makeText(requireContext(), "Next import/cue uses lang='${code.ifEmpty { "none" }}'", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }

        spFont.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                if (pos == 0) {
                    if (activeStyle.customFontId.isEmpty() && activeStyle.customFontPath.isEmpty()) return
                    updateFontInfoLabel(null)
                    updateActiveStyle { it.copy(customFontId = "", customFontPath = "", customFontName = "") }
                } else {
                    val rec = importedFonts.getOrNull(pos - 1) ?: return
                    if (rec.id == activeStyle.customFontId && rec.filePath == activeStyle.customFontPath) return
                    updateFontInfoLabel(rec)
                    updateActiveStyle {
                        it.copy(customFontId = rec.id, customFontPath = rec.filePath, customFontName = rec.familyName)
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnImportFont.setOnClickListener {
            importFontLauncher.launch(arrayOf("*/*"))
        }

        btnRemoveFont.setOnClickListener {
            val pos = spFont.selectedItemPosition
            if (pos <= 0) {
                Toast.makeText(requireContext(), "Select an imported font to remove.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val rec = importedFonts.getOrNull(pos - 1) ?: return@setOnClickListener
            SubtitleFontManager.removeImportedFont(requireContext(), rec.id)
            refreshFontSpinner(selectFontId = "")
            updateActiveStyle { it.copy(customFontId = "", customFontPath = "", customFontName = "") }
            Toast.makeText(requireContext(), "Removed font '${rec.familyName}'", Toast.LENGTH_SHORT).show()
        }

        btnResetFont.setOnClickListener {
            refreshFontSpinner(selectFontId = "")
            updateActiveStyle { it.copy(customFontId = "", customFontPath = "", customFontName = "") }
            Toast.makeText(requireContext(), "Reset to built-in Sans-Serif font", Toast.LENGTH_SHORT).show()
        }

        cbAutoWrap.setOnCheckedChangeListener { _, checked ->
            if (!isUpdatingUi && checked != activeStyle.autoWrap) updateActiveStyle { it.copy(autoWrap = checked) }
        }
        cbBold.setOnCheckedChangeListener { _, checked ->
            if (!isUpdatingUi && checked != activeStyle.bold) updateActiveStyle { it.copy(bold = checked) }
        }
        cbItalic.setOnCheckedChangeListener { _, checked ->
            if (!isUpdatingUi && checked != activeStyle.italic) updateActiveStyle { it.copy(italic = checked) }
        }

        spAlign.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                val a = SubtitleAlign.values().getOrElse(pos) { SubtitleAlign.CENTER }
                if (a == activeStyle.alignment) return
                updateActiveStyle { it.copy(alignment = a) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spPos.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                val p = SubtitlePosition.values().getOrElse(pos) { SubtitlePosition.BOTTOM }
                if (p == activeStyle.position) return
                updateActiveStyle { it.copy(position = p) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spTextColor.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                val col = textColorValues.getOrElse(pos) { 0xFFFFFFFF.toInt() }
                if (col == activeStyle.textColorArgb) return
                updateActiveStyle { it.copy(textColorArgb = col) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spOutlineColor.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                val col = outlineColorValues.getOrElse(pos) { 0xFF000000.toInt() }
                if (col == activeStyle.outlineColorArgb) return
                updateActiveStyle { it.copy(outlineColorArgb = col) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        fun bindSeek(sb: SeekBar, onChanged: (Int, Boolean) -> Unit) {
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    onChanged(progress, false)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    onChanged(seekBar?.progress ?: 0, true)
                }
            })
        }

        bindSeek(sbFontSize) { p, commit ->
            val sp = (14 + p).toFloat()
            tvFontSize.text = "Font Size: ${sp.toInt()} sp"
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(fontSizeSp = sp) }
        }
        bindSeek(sbMaxLines) { p, commit ->
            val lines = 1 + p
            tvMaxLines.text = "Max Lines: $lines"
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(maxLines = lines) }
        }
        bindSeek(sbHMargin) { p, commit ->
            tvHMargin.text = "Horizontal Margin: $p px"
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(horizontalMarginPx = p) }
        }
        bindSeek(sbMargin) { p, commit ->
            tvMargin.text = "Vertical Margin: $p px"
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(bottomMarginPx = p) }
        }
        bindSeek(sbSpacing) { p, commit ->
            val mult = 1.0f + (p / 100f)
            tvSpacing.text = String.format(Locale.US, "Line Spacing: %.2fx", mult)
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(lineSpacingMultiplier = mult) }
        }
        bindSeek(sbOutline) { p, commit ->
            val thick = p / 2f
            tvOutline.text = String.format(Locale.US, "Outline Thickness: %.1f px", thick)
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(outlineThicknessPx = thick) }
        }
        bindSeek(sbShadow) { p, commit ->
            tvShadow.text = "Shadow Offset: $p px"
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(shadowIntensity = p) }
        }
        bindSeek(sbBg) { p, commit ->
            tvBg.text = "Background Box Opacity: $p%"
            if (!isUpdatingUi && commit) updateActiveStyle { it.copy(backgroundOpacity = p) }
        }

        view.findViewById<Button>(R.id.btn_import_srt).setOnClickListener {
            val titles = app.project.value.videoTitles
            val tid = selectedTitleId?.takeIf { id -> titles.any { it.id == id } }
                ?: titles.firstOrNull()?.id
            if (tid == null) {
                Toast.makeText(requireContext(), "Add a DVD-Video title in the Titles tab first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            selectedTitleId = tid
            pendingImportTitleId = tid
            importSubLauncher.launch(arrayOf("*/*"))
        }

        view.findViewById<Button>(R.id.btn_add_sample_cue).setOnClickListener {
            val titles = app.project.value.videoTitles
            val targetTitle = titles.firstOrNull { it.id == selectedTitleId } ?: run {
                Toast.makeText(requireContext(), "Add a DVD-Video title first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val tid = targetTitle.id
            val input = EditText(requireContext()).apply {
                hint = "Enter subtitle line text (long lines wrap automatically)"
                setText("This is a very long subtitle that should automatically continue onto another line instead of being cut off at the screen edges.")
            }
            AlertDialog.Builder(requireContext())
                .setTitle("Add Subtitle Cue — Title ${targetTitle.titleNumber}")
                .setView(input)
                .setPositiveButton("Add") { _, _ ->
                    val txt = input.text.toString().trim().ifEmpty { "DVD Subtitle Line" }
                    val lang = selectedLanguageCode()
                    val existing = app.project.value.subtitles.firstOrNull { it.id == activeTrackId && it.titleId == tid }
                        ?: app.project.value.subtitles.firstOrNull { it.titleId == tid }
                    val updatedTrack = if (existing != null) {
                        val nextStart = (existing.cues.maxOfOrNull { it.endMs } ?: 0L) + 1000L
                        existing.copy(
                            cues = existing.cues + SubtitleCue(existing.cues.size + 1, nextStart, nextStart + 4000L, txt),
                            verticalOffsetPx = activeStyle.bottomMarginPx,
                            style = activeStyle
                        )
                    } else {
                        SubtitleTrack(
                            titleId = tid,
                            trackName = "Manual ($lang)",
                            fileName = "manual_${lang.ifEmpty { "und" }}.srt",
                            sourceUri = "",
                            language = lang,
                            isDefault = true,
                            cues = listOf(SubtitleCue(1, 1000L, 5000L, txt)),
                            verticalOffsetPx = activeStyle.bottomMarginPx,
                            style = activeStyle
                        )
                    }
                    activeTrackId = updatedTrack.id
                    app.updateProject { p ->
                        val exists = p.subtitles.any { it.id == updatedTrack.id }
                        val next = if (exists) p.subtitles.map { if (it.id == updatedTrack.id) updatedTrack else it }
                        else p.subtitles + updatedTrack
                        p.copy(subtitles = next)
                    }
                    schedulePreview()
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }

        applyStyleToControls(view, activeStyle)

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                val titles = proj.videoTitles
                val newLabels = if (titles.isEmpty()) {
                    listOf("No DVD-Video titles")
                } else {
                    titles.map { t ->
                        val count = proj.subtitles.count { it.titleId == t.id }
                        if (count > 0) "Title ${t.titleNumber}: ${t.titleName} ($count sub)"
                        else "Title ${t.titleNumber}: ${t.titleName}"
                    }
                }
                val newIds = titles.map { it.id }

                val chosenIdx = if (titles.isEmpty()) {
                    selectedTitleId = null
                    0
                } else {
                    val idx = titles.indexOfFirst { it.id == selectedTitleId }.coerceAtLeast(0)
                    selectedTitleId = titles[idx].id
                    idx
                }

                // Only rebind spinner when title list/labels actually changed so selection never resets.
                if (newLabels != lastTitleLabels || newIds != lastTitleIds) {
                    lastTitleLabels = newLabels
                    lastTitleIds = newIds
                    isUpdatingUi = true
                    try {
                        UiHelpers.bindStringListSpinner(spTitle, newLabels, chosenIdx)
                    } finally {
                        isUpdatingUi = false
                    }
                } else if (titles.isNotEmpty() && spTitle.selectedItemPosition != chosenIdx) {
                    isUpdatingUi = true
                    try {
                        spTitle.setSelection(chosenIdx, false)
                    } finally {
                        isUpdatingUi = false
                    }
                }

                val activeTrack = proj.subtitles.firstOrNull { it.id == activeTrackId && it.titleId == selectedTitleId }
                    ?: proj.subtitles.firstOrNull { it.titleId == selectedTitleId }
                if (activeTrack != null && activeTrack.id != activeTrackId) {
                    activeTrackId = activeTrack.id
                    activeStyle = activeTrack.style
                    applyStyleToControls(view, activeStyle)
                } else if (activeTrack == null) {
                    activeTrackId = null
                }
                renderTracks(view)
                schedulePreview()
            }
        }
    }

    override fun onDestroyView() {
        previewJob?.cancel()
        lastPreviewBitmap?.recycle()
        lastPreviewBitmap = null
        lastTitleLabels = emptyList()
        lastTitleIds = emptyList()
        lastFontLabels = emptyList()
        lastFontIds = emptyList()
        super.onDestroyView()
    }

    private fun selectedLanguageCode(): String {
        customLangCode?.let { return it }
        val spLang = view?.findViewById<Spinner>(R.id.sp_sub_lang)
        val pos = spLang?.selectedItemPosition ?: 0
        return DvdLanguages.COMMON_LANGUAGES.getOrElse(pos) { DvdLanguages.COMMON_LANGUAGES.first() }.code
    }

    private fun refreshFontSpinner(selectFontId: String) {
        val spFont = view?.findViewById<Spinner>(R.id.sp_sub_font) ?: return
        importedFonts = SubtitleFontManager.listImportedFonts(requireContext())
        val labels = mutableListOf("Built-in Sans-Serif (Default)")
        val ids = mutableListOf("")
        importedFonts.forEach {
            labels.add("${it.familyName} (${it.formatLabel})")
            ids.add(it.id)
        }
        val selPos = if (selectFontId.isBlank()) 0 else {
            val idx = importedFonts.indexOfFirst { it.id == selectFontId }
            if (idx >= 0) idx + 1 else 0
        }
        if (labels != lastFontLabels || ids != lastFontIds) {
            lastFontLabels = labels
            lastFontIds = ids
            isUpdatingUi = true
            try {
                UiHelpers.bindStringListSpinner(spFont, labels, selPos)
            } finally {
                isUpdatingUi = false
            }
        } else if (spFont.selectedItemPosition != selPos) {
            isUpdatingUi = true
            try {
                spFont.setSelection(selPos, false)
            } finally {
                isUpdatingUi = false
            }
        }
        updateFontInfoLabel(if (selPos > 0) importedFonts.getOrNull(selPos - 1) else null)
    }

    private fun updateFontInfoLabel(record: ImportedFontRecord?) {
        val tv = view?.findViewById<TextView>(R.id.tv_sub_font_info) ?: return
        tv.text = if (record == null) {
            "Using built-in Sans-Serif font (rendered to <=4-color PNG for spumux)"
        } else {
            "${record.familyName} · ${record.formatLabel} · ${Formatters.formatBytes(record.fileSizeBytes)} · ${record.fileName}"
        }
    }

    private fun applyStyleToControls(root: View, style: SubtitleStyle) {
        isUpdatingUi = true
        try {
            root.findViewById<CheckBox>(R.id.cb_sub_autowrap).isChecked = style.autoWrap
            root.findViewById<CheckBox>(R.id.cb_sub_bold).isChecked = style.bold
            root.findViewById<CheckBox>(R.id.cb_sub_italic).isChecked = style.italic
            root.findViewById<Spinner>(R.id.sp_sub_align).setSelection(style.alignment.ordinal)
            root.findViewById<Spinner>(R.id.sp_sub_position).setSelection(style.position.ordinal)
            val txtIdx = textColorValues.indexOf(style.textColorArgb).coerceAtLeast(0)
            root.findViewById<Spinner>(R.id.sp_sub_text_color).setSelection(txtIdx)
            val outIdx = outlineColorValues.indexOf(style.outlineColorArgb).coerceAtLeast(0)
            root.findViewById<Spinner>(R.id.sp_sub_outline_color).setSelection(outIdx)

            val fs = (style.fontSizeSp.toInt() - 14).coerceIn(0, 34)
            root.findViewById<SeekBar>(R.id.sb_sub_font_size).progress = fs
            root.findViewById<TextView>(R.id.tv_sub_font_size_label).text = "Font Size: ${style.fontSizeSp.toInt()} sp"

            val ml = (style.maxLines - 1).coerceIn(0, 5)
            root.findViewById<SeekBar>(R.id.sb_sub_max_lines).progress = ml
            root.findViewById<TextView>(R.id.tv_sub_max_lines_label).text = "Max Lines: ${style.maxLines}"

            val hm = style.horizontalMarginPx.coerceIn(0, 120)
            root.findViewById<SeekBar>(R.id.sb_sub_hmargin).progress = hm
            root.findViewById<TextView>(R.id.tv_sub_hmargin_label).text = "Horizontal Margin: $hm px"

            val vm = style.bottomMarginPx.coerceIn(0, 120)
            root.findViewById<SeekBar>(R.id.sb_sub_margin).progress = vm
            root.findViewById<TextView>(R.id.tv_sub_margin_label).text = "Vertical Margin: $vm px"

            val sp = ((style.lineSpacingMultiplier - 1.0f) * 100f).toInt().coerceIn(0, 100)
            root.findViewById<SeekBar>(R.id.sb_sub_spacing).progress = sp
            root.findViewById<TextView>(R.id.tv_sub_spacing_label).text =
                String.format(Locale.US, "Line Spacing: %.2fx", style.lineSpacingMultiplier)

            val ot = (style.outlineThicknessPx * 2f).toInt().coerceIn(0, 12)
            root.findViewById<SeekBar>(R.id.sb_sub_outline).progress = ot
            root.findViewById<TextView>(R.id.tv_sub_outline_label).text =
                String.format(Locale.US, "Outline Thickness: %.1f px", style.outlineThicknessPx)

            val sh = style.shadowIntensity.coerceIn(0, 4)
            root.findViewById<SeekBar>(R.id.sb_sub_shadow).progress = sh
            root.findViewById<TextView>(R.id.tv_sub_shadow_label).text = "Shadow Offset: $sh px"

            val bg = style.backgroundOpacity.coerceIn(0, 100)
            root.findViewById<SeekBar>(R.id.sb_sub_bg).progress = bg
            root.findViewById<TextView>(R.id.tv_sub_bg_label).text = "Background Box Opacity: $bg%"

            refreshFontSpinner(style.customFontId)
        } finally {
            isUpdatingUi = false
        }
    }

    private fun updateActiveStyle(transform: (SubtitleStyle) -> SubtitleStyle) {
        val next = transform(activeStyle)
        if (next == activeStyle) return
        activeStyle = next
        val tid = activeTrackId
        if (tid != null) {
            app.updateProject { p ->
                p.copy(subtitles = p.subtitles.map { tr ->
                    if (tr.id == tid) tr.copy(verticalOffsetPx = activeStyle.bottomMarginPx, style = activeStyle)
                    else tr
                })
            }
        }
        schedulePreview()
    }

    private fun schedulePreview() {
        val v = view ?: return
        val iv = v.findViewById<ImageView>(R.id.iv_sub_preview) ?: return
        val tvStatus = v.findViewById<TextView>(R.id.tv_sub_preview_status) ?: return
        val proj = app.project.value
        val activeTrack = proj.subtitles.firstOrNull { it.id == activeTrackId && it.titleId == selectedTitleId }
            ?: proj.subtitles.firstOrNull { it.titleId == selectedTitleId }
        val previewText = activeTrack?.cues?.firstOrNull()?.text
            ?: "This is a very long subtitle that should automatically continue onto another line instead of being cut off at the screen edges."
        val std = proj.videoDefaults.standard
        val aspect = proj.videoTitles.firstOrNull { it.id == selectedTitleId }?.settings?.aspectRatio
            ?: proj.videoDefaults.aspectRatio
        val styleSnapshot = activeStyle

        previewJob?.cancel()
        previewJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(80L)
            val result = withContext(Dispatchers.Default) {
                MenuAndSubtitleRenderer.renderSubtitlePreviewBitmap(
                    text = previewText,
                    standard = std,
                    style = styleSnapshot,
                    aspectRatio = aspect,
                    showSafeArea = true
                )
            }
            if (!isAdded) {
                result.bitmap.recycle()
                return@launch
            }
            val old = lastPreviewBitmap
            lastPreviewBitmap = result.bitmap
            iv.setImageBitmap(result.bitmap)
            if (old != null && old !== result.bitmap && !old.isRecycled) old.recycle()

            val warn = if (result.overflowedMaxLines || result.overflowedWidth) {
                " · WARN: text clipped/truncated"
            } else ""
            val fontLabel = styleSnapshot.customFontName.ifBlank { "Sans-Serif" }
            tvStatus.text = "DAR $aspect (${std.name}) · ${result.lines.size} line(s) · SPU colors: ${result.uniqueColors}/4 · $fontLabel$warn"
        }
    }

    private fun renderTracks(root: View) {
        val container = root.findViewById<LinearLayout>(R.id.subtitles_container)
        val empty = root.findViewById<TextView>(R.id.subtitles_empty)
        val tvTargetInfo = root.findViewById<TextView>(R.id.tv_sub_target_info)
        val tvTracksHeader = root.findViewById<TextView>(R.id.tv_sub_tracks_header)
        container.removeAllViews()

        val proj = app.project.value
        val tid = selectedTitleId
        val targetTitle = if (tid == null) null else proj.videoTitles.firstOrNull { it.id == tid }
        val list = if (tid == null) emptyList() else proj.subtitles.filter { it.titleId == tid }
        val totalSubs = proj.subtitles.size
        val titlesWithSubs = proj.subtitles.map { it.titleId }.distinct().size

        if (targetTitle == null) {
            tvTargetInfo?.text = "No DVD-Video titles added yet. Add a video in the Titles tab first."
            tvTracksHeader?.text = "Subtitle Tracks (up to 32 per title)"
            empty.text = "No DVD-Video titles yet. Add videos in the Titles tab, then import subtitles here."
        } else {
            val totalNote = if (totalSubs > 0) " · Project total: $totalSubs track(s) across $titlesWithSubs title(s)" else ""
            tvTargetInfo?.text = "Adding to Title ${targetTitle.titleNumber}: ${targetTitle.titleName} (${list.size}/32)$totalNote"
            tvTracksHeader?.text = "Subtitle Tracks — Title ${targetTitle.titleNumber} (${list.size}/32)"
            empty.text = "No subtitle tracks for Title ${targetTitle.titleNumber}: ${targetTitle.titleName} yet. Tap Import Subtitles to add .srt, text .sub, .ssa, .ass, .txt, .aqt, or .jss/.js files."
        }
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE

        list.forEachIndexed { idx, track ->
            val card = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (12 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
                setBackgroundResource(R.drawable.bg_card)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = (8 * resources.displayMetrics.density).toInt()
                layoutParams = lp
            }
            val activeTag = if (track.id == activeTrackId) " [EDITING]" else ""
            val defTag = if (track.isDefault) " [DEFAULT]" else ""
            val forcedTag = if (track.isForced) " [FORCED]" else ""
            val displayTitle = track.trackName.ifBlank { track.fileName }
            val tvTitle = TextView(requireContext()).apply {
                textSize = 14f
                text = "#${idx + 1} $displayTitle (${DvdLanguages.displayNameFor(track.language)})$defTag$forcedTag$activeTag"
            }
            val offsetLabel = if (track.syncOffsetMs != 0L) " · offset ${track.syncOffsetMs} ms" else ""
            val fontLabel = track.style.customFontName.ifBlank { "Sans-Serif" }
            val extBadge = track.fileName.substringAfterLast('.', "").uppercase(Locale.US)
                .takeIf { it.isNotBlank() && it.length <= 4 }?.let { "[$it] " }.orEmpty()
            val tvSub = TextView(requireContext()).apply {
                textSize = 12f
                text = "$extBadge${track.cues.size} cues$offsetLabel · $fontLabel · max ${track.style.maxLines} lines · ${track.style.alignment.label}"
            }
            card.addView(tvTitle)
            card.addView(tvSub)

            val btnScroll = HorizontalScrollView(requireContext()).apply {
                isHorizontalScrollBarEnabled = false
            }
            val btnRow = LinearLayout(requireContext()).apply { orientation = LinearLayout.HORIZONTAL }
            btnRow.addView(Button(requireContext(), null, android.R.attr.borderlessButtonStyle).apply {
                text = "Select"
                setOnClickListener {
                    activeTrackId = track.id
                    activeStyle = track.style
                    view?.let { applyStyleToControls(it, activeStyle) }
                    renderTracks(root)
                    schedulePreview()
                }
            })
            btnRow.addView(Button(requireContext(), null, android.R.attr.borderlessButtonStyle).apply {
                text = "Edit"
                setOnClickListener { showEditTrackDialog(track) }
            })
            btnRow.addView(Button(requireContext(), null, android.R.attr.borderlessButtonStyle).apply {
                text = "Cues"
                setOnClickListener { showCueEditorDialog(track.id) }
            })
            btnRow.addView(Button(requireContext(), null, android.R.attr.borderlessButtonStyle).apply {
                text = "Export SRT"
                isEnabled = track.cues.isNotEmpty()
                setOnClickListener {
                    pendingExportSrtTrackId = track.id
                    val baseName = track.trackName.ifBlank { track.fileName.substringBeforeLast('.') }
                        .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
                        .ifBlank { "subtitles" }
                    exportSrtLauncher.launch("$baseName.srt")
                }
            })
            btnRow.addView(Button(requireContext(), null, android.R.attr.borderlessButtonStyle).apply {
                text = "↑"
                isEnabled = idx > 0
                setOnClickListener { reorderTrack(tid!!, idx, idx - 1) }
            })
            btnRow.addView(Button(requireContext(), null, android.R.attr.borderlessButtonStyle).apply {
                text = "↓"
                isEnabled = idx < list.lastIndex
                setOnClickListener { reorderTrack(tid!!, idx, idx + 1) }
            })
            btnRow.addView(Button(requireContext(), null, android.R.attr.borderlessButtonStyle).apply {
                text = "Del"
                setOnClickListener {
                    app.updateProject { p ->
                        val remaining = p.subtitles.filterNot { it.id == track.id }
                        // Promote first remaining track for this title if the deleted track was default.
                        val promoted = if (track.isDefault) {
                            val firstIdx = remaining.indexOfFirst { it.titleId == track.titleId }
                            if (firstIdx >= 0 && remaining.none { it.titleId == track.titleId && it.isDefault }) {
                                remaining.mapIndexed { i, tr -> if (i == firstIdx) tr.copy(isDefault = true) else tr }
                            } else remaining
                        } else remaining
                        p.copy(subtitles = promoted)
                    }
                    if (activeTrackId == track.id) activeTrackId = null
                }
            })
            btnScroll.addView(btnRow)
            card.addView(btnScroll)
            container.addView(card)
        }
    }

    private fun reorderTrack(titleId: String, fromIdx: Int, toIdx: Int) {
        app.updateProject { p ->
            val others = p.subtitles.filterNot { it.titleId == titleId }
            val forTitle = p.subtitles.filter { it.titleId == titleId }.toMutableList()
            if (fromIdx in forTitle.indices && toIdx in forTitle.indices) {
                Collections.swap(forTitle, fromIdx, toIdx)
            }
            p.copy(subtitles = others + forTitle)
        }
    }

    private fun showEditTrackDialog(track: SubtitleTrack) {
        val ctx = requireContext()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val titles = app.project.value.videoTitles
        val spTargetTitle = Spinner(ctx)
        val currentTitleIdx = titles.indexOfFirst { it.id == track.titleId }.coerceAtLeast(0)
        UiHelpers.bindStringListSpinner(
            spTargetTitle,
            if (titles.isEmpty()) listOf("Current title") else titles.map { "Title ${it.titleNumber}: ${it.titleName}" },
            currentTitleIdx
        )
        val etName = EditText(ctx).apply {
            hint = "Track Name"
            setText(track.trackName.ifBlank { track.fileName.substringBeforeLast('.') })
        }
        val spLang = Spinner(ctx)
        val langIdx = DvdLanguages.indexOfCode(track.language)
        UiHelpers.bindStringListSpinner(spLang, DvdLanguages.labelsForSpinner(), if (langIdx >= 0) langIdx else 0)
        val etCustomLang = EditText(ctx).apply {
            hint = "Optional custom ISO 639-1 code"
            if (langIdx < 0 && track.language.isNotBlank()) setText(track.language)
        }
        val etOffset = EditText(ctx).apply {
            hint = "Sync offset ms (e.g. -500 or 1200)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(track.syncOffsetMs.toString())
        }
        val cbDefault = CheckBox(ctx).apply { text = "Default track"; isChecked = track.isDefault }
        val cbForced = CheckBox(ctx).apply { text = "Forced subtitle display (spu force=\"yes\")"; isChecked = track.isForced }

        layout.addView(TextView(ctx).apply { text = "Video Title" })
        layout.addView(spTargetTitle)
        layout.addView(TextView(ctx).apply { text = "Track Name" })
        layout.addView(etName)
        layout.addView(TextView(ctx).apply { text = "Language" })
        layout.addView(spLang)
        layout.addView(etCustomLang)
        layout.addView(TextView(ctx).apply { text = "Timing Offset (ms)" })
        layout.addView(etOffset)
        layout.addView(cbDefault)
        layout.addView(cbForced)

        AlertDialog.Builder(ctx)
            .setTitle("Edit Subtitle Track")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val customRaw = etCustomLang.text.toString().trim().lowercase(Locale.US)
                val chosenLang = if (customRaw.isNotEmpty()) {
                    if (!DvdLanguages.isValidCode(customRaw)) {
                        Toast.makeText(ctx, "Invalid ISO 639-1 code '$customRaw'", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    customRaw
                } else {
                    DvdLanguages.COMMON_LANGUAGES.getOrElse(spLang.selectedItemPosition) { DvdLanguages.COMMON_LANGUAGES.first() }.code
                }
                val newName = etName.text.toString().trim()
                val rawOffset = etOffset.text.toString().trim()
                val parsedOffset = if (rawOffset.isEmpty()) 0L else rawOffset.toLongOrNull()
                if (parsedOffset == null) {
                    Toast.makeText(ctx, "Timing offset must be a number in milliseconds (e.g. -500 or 1200).", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val chosenTitle = titles.getOrNull(spTargetTitle.selectedItemPosition)
                val targetTitleId = chosenTitle?.id ?: track.titleId
                val movingTitle = targetTitleId != track.titleId
                if (movingTitle && app.project.value.subtitles.count { it.titleId == targetTitleId } >= 32) {
                    Toast.makeText(ctx, "Target title already has the maximum of 32 subtitle tracks.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val newOffset = parsedOffset.coerceIn(-60_000L, 60_000L)
                val destHadNone = movingTitle && app.project.value.subtitles.none { it.titleId == targetTitleId }
                val effectiveDefault = cbDefault.isChecked || destHadNone
                app.updateProject { p ->
                    val updated = p.subtitles.map { tr ->
                        when {
                            tr.id == track.id -> tr.copy(
                                titleId = targetTitleId,
                                trackName = newName,
                                language = chosenLang,
                                syncOffsetMs = newOffset,
                                isDefault = effectiveDefault,
                                isForced = cbForced.isChecked
                            )
                            effectiveDefault && tr.titleId == targetTitleId -> tr.copy(isDefault = false)
                            else -> tr
                        }
                    }
                    val promoted = if (movingTitle && track.isDefault) {
                        val firstOldIdx = updated.indexOfFirst { it.titleId == track.titleId }
                        if (firstOldIdx >= 0 && updated.none { it.titleId == track.titleId && it.isDefault }) {
                            updated.mapIndexed { i, tr -> if (i == firstOldIdx) tr.copy(isDefault = true) else tr }
                        } else updated
                    } else updated
                    p.copy(subtitles = promoted)
                }
                if (movingTitle) {
                    selectedTitleId = targetTitleId
                    activeTrackId = track.id
                    Toast.makeText(ctx, "Moved subtitle to Title ${chosenTitle?.titleNumber ?: ""}".trim(), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showCueEditorDialog(trackId: String) {
        val track = app.project.value.subtitles.firstOrNull { it.id == trackId } ?: return
        val ctx = requireContext()
        val pad = (12 * resources.displayMetrics.density).toInt()
        val scroll = ScrollView(ctx)
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(container)

        fun rebuild() {
            container.removeAllViews()
            val cur = app.project.value.subtitles.firstOrNull { it.id == trackId } ?: return
            cur.cues.take(80).forEachIndexed { idx, cue ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_card)
                    setPadding(pad, pad / 2, pad, pad / 2)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.bottomMargin = pad / 2
                    layoutParams = lp
                }
                row.addView(TextView(ctx).apply {
                    textSize = 11f
                    text = "#${idx + 1} · ${Formatters.formatDurationShort(cue.startMs)} -> ${Formatters.formatDurationShort(cue.endMs)}"
                })
                row.addView(TextView(ctx).apply {
                    textSize = 13f
                    text = cue.text
                })
                row.setOnClickListener {
                    showEditSingleCueDialog(trackId, idx, cue) { rebuild() }
                }
                container.addView(row)
            }
            if (cur.cues.size > 80) {
                container.addView(TextView(ctx).apply {
                    text = "Showing first 80 of ${cur.cues.size} cues."
                    textSize = 12f
                })
            }
        }

        rebuild()
        AlertDialog.Builder(ctx)
            .setTitle("Edit Cues — ${track.trackName.ifBlank { track.fileName }}")
            .setView(scroll)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showEditSingleCueDialog(trackId: String, cueIndex: Int, cue: SubtitleCue, onUpdated: () -> Unit) {
        val ctx = requireContext()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etStart = EditText(ctx).apply {
            hint = "Start HH:MM:SS.mmm"
            setText(com.example.nativebridge.DvdCore.formatChapterTimestamp(cue.startMs))
        }
        val etEnd = EditText(ctx).apply {
            hint = "End HH:MM:SS.mmm"
            setText(com.example.nativebridge.DvdCore.formatChapterTimestamp(cue.endMs))
        }
        val etText = EditText(ctx).apply {
            hint = "Subtitle text"
            minLines = 2
            setText(cue.text)
        }
        layout.addView(TextView(ctx).apply { text = "Start Time" })
        layout.addView(etStart)
        layout.addView(TextView(ctx).apply { text = "End Time" })
        layout.addView(etEnd)
        layout.addView(TextView(ctx).apply { text = "Text" })
        layout.addView(etText)

        AlertDialog.Builder(ctx)
            .setTitle("Edit Cue #${cueIndex + 1}")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val sMs = Formatters.parseTimestamp(etStart.text.toString())
                val eMs = Formatters.parseTimestamp(etEnd.text.toString())
                if (sMs == null || eMs == null) {
                    Toast.makeText(ctx, "Invalid timestamp format. Use HH:MM:SS.mmm (e.g. 00:01:23.450).", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                if (eMs <= sMs) {
                    Toast.makeText(ctx, "End time must be after start time.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val txt = etText.text.toString()
                app.updateProject { p ->
                    p.copy(subtitles = p.subtitles.map { tr ->
                        if (tr.id == trackId) {
                            val updatedCues = tr.cues.mapIndexed { i, c ->
                                if (i == cueIndex) c.copy(startMs = sMs, endMs = eMs, text = txt) else c
                            }.sortedBy { it.startMs }
                            tr.copy(cues = updatedCues)
                        } else tr
                    })
                }
                schedulePreview()
                onUpdated()
            }
            .setNeutralButton("Delete Cue") { _, _ ->
                app.updateProject { p ->
                    p.copy(subtitles = p.subtitles.map { tr ->
                        if (tr.id == trackId) tr.copy(cues = tr.cues.filterIndexed { i, _ -> i != cueIndex })
                        else tr
                    })
                }
                schedulePreview()
                onUpdated()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }
}
