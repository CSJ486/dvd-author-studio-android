package com.example.ui.fragments

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.data.MenuAndSubtitleRenderer
import com.example.data.SrtAssParser
import com.example.domain.SubtitleCue
import com.example.domain.SubtitleStyle
import com.example.domain.SubtitleTrack
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch
import java.io.File

class SubtitlesFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var selectedTitleId: String? = null
    private val langCodes = listOf("en", "es", "fr", "de", "ja", "id", "pt", "it")

    private val importSubLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val tid = selectedTitleId ?: run {
                Toast.makeText(requireContext(), "Add a DVD-Video title first.", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val currentCount = app.project.value.subtitles.count { it.titleId == tid }
            if (currentCount >= 32) {
                Toast.makeText(requireContext(), "DVD-Video supports up to 32 subtitle streams per title.", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val name = app.storage.getDisplayName(uri, "subtitles.srt")
            val content = app.repository.readTextFromUri(uri).orEmpty()
            val cues = SrtAssParser.parseAuto(content, name)
            if (cues.isEmpty()) {
                Toast.makeText(requireContext(), "No valid SRT/ASS cues parsed.", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val spLang = view?.findViewById<Spinner>(R.id.sp_sub_lang)
            val margin = view?.findViewById<SeekBar>(R.id.sb_sub_margin)?.progress ?: 44
            val lang = langCodes.getOrElse(spLang?.selectedItemPosition ?: 0) { "en" }
            val track = SubtitleTrack(
                titleId = tid,
                fileName = name,
                sourceUri = uri.toString(),
                language = lang,
                cues = cues,
                verticalOffsetPx = margin,
                style = SubtitleStyle(bottomMarginPx = margin)
            )
            app.updateProject { p -> p.copy(subtitles = p.subtitles + track) }
            renderPreviewCue(cues.first(), margin)
            Toast.makeText(requireContext(), "Imported ${cues.size} cues from $name", Toast.LENGTH_SHORT).show()
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_subtitles, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val spTitle = view.findViewById<Spinner>(R.id.sp_sub_title)
        val spLang = view.findViewById<Spinner>(R.id.sp_sub_lang)
        val sbMargin = view.findViewById<SeekBar>(R.id.sb_sub_margin)
        val tvMargin = view.findViewById<TextView>(R.id.tv_sub_margin_label)

        UiHelpers.bindSpinner(spLang, R.array.languages, 0)

        spTitle.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                selectedTitleId = app.project.value.videoTitles.getOrNull(pos)?.id
                renderTracks(view)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        sbMargin.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvMargin.text = "Bottom Margin: $progress px"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val track = app.project.value.subtitles.firstOrNull { it.titleId == selectedTitleId }
                val sampleCue = track?.cues?.firstOrNull()
                    ?: SubtitleCue(1, 0L, 4000L, "Sample DVD Subtitle Preview\nSecond Line")
                renderPreviewCue(sampleCue, sbMargin.progress)
            }
        })

        view.findViewById<Button>(R.id.btn_import_srt).setOnClickListener {
            importSubLauncher.launch(arrayOf("*/*"))
        }

        view.findViewById<Button>(R.id.btn_add_sample_cue).setOnClickListener {
            val tid = selectedTitleId ?: run {
                Toast.makeText(requireContext(), "Add a DVD-Video title first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val input = EditText(requireContext()).apply { hint = "Enter subtitle line text" }
            AlertDialog.Builder(requireContext())
                .setTitle("Add Subtitle Cue (00:00:01 -> 00:00:05)")
                .setView(input)
                .setPositiveButton("Add") { _, _ ->
                    val txt = input.text.toString().trim().ifEmpty { "DVD Subtitle Line" }
                    val lang = langCodes.getOrElse(spLang.selectedItemPosition) { "en" }
                    val margin = sbMargin.progress
                    val existing = app.project.value.subtitles.firstOrNull { it.titleId == tid }
                    val updatedTrack = if (existing != null) {
                        val nextStart = (existing.cues.maxOfOrNull { it.endMs } ?: 0L) + 1000L
                        existing.copy(cues = existing.cues + SubtitleCue(existing.cues.size + 1, nextStart, nextStart + 4000L, txt))
                    } else {
                        SubtitleTrack(
                            titleId = tid,
                            fileName = "manual_$lang.srt",
                            sourceUri = "",
                            language = lang,
                            cues = listOf(SubtitleCue(1, 1000L, 5000L, txt)),
                            verticalOffsetPx = margin,
                            style = SubtitleStyle(bottomMarginPx = margin)
                        )
                    }
                    app.updateProject { p ->
                        p.copy(subtitles = p.subtitles.filterNot { it.id == updatedTrack.id } + updatedTrack)
                    }
                    renderPreviewCue(updatedTrack.cues.last(), margin)
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                val titles = proj.videoTitles
                if (titles.isEmpty()) {
                    selectedTitleId = null
                    UiHelpers.bindStringListSpinner(spTitle, listOf("No DVD-Video titles"))
                } else {
                    val idx = titles.indexOfFirst { it.id == selectedTitleId }.coerceAtLeast(0)
                    selectedTitleId = titles[idx].id
                    UiHelpers.bindStringListSpinner(
                        spTitle,
                        titles.map { "Title ${it.titleNumber}: ${it.titleName}" },
                        idx
                    )
                }
                renderTracks(view)
            }
        }
    }

    private fun renderPreviewCue(cue: SubtitleCue, marginPx: Int) {
        val iv = view?.findViewById<ImageView>(R.id.iv_sub_preview) ?: return
        val previewDir = File(app.repository.tempDir, "sub_preview").apply { mkdirs() }
        val std = app.project.value.videoDefaults.standard
        val frames = MenuAndSubtitleRenderer.renderSubtitlePngs(
            listOf(cue),
            std,
            SubtitleStyle(bottomMarginPx = marginPx),
            previewDir
        )
        val firstPng = frames.firstOrNull()?.pngPath?.let { File(it) }
        if (firstPng != null && firstPng.exists()) {
            iv.setImageBitmap(BitmapFactory.decodeFile(firstPng.absolutePath))
        }
    }

    private fun renderTracks(root: View) {
        val container = root.findViewById<LinearLayout>(R.id.subtitles_container)
        val empty = root.findViewById<TextView>(R.id.subtitles_empty)
        container.removeAllViews()
        val tid = selectedTitleId
        val list = if (tid == null) emptyList() else app.project.value.subtitles.filter { it.titleId == tid }
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE

        list.forEach { track ->
            val row = layoutInflater.inflate(R.layout.item_media_row, container, false)
            row.findViewById<TextView>(R.id.item_title_text).text = "${track.fileName} (${track.language})"
            row.findViewById<TextView>(R.id.item_subtitle_text).text =
                "${track.cues.size} cues · Canvas -> spumux PNG ready"
            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                app.updateProject { p -> p.copy(subtitles = p.subtitles.filterNot { it.id == track.id }) }
            }
            row.setOnClickListener {
                track.cues.firstOrNull()?.let { cue -> renderPreviewCue(cue, track.verticalOffsetPx) }
            }
            container.addView(row)
        }
    }
}
