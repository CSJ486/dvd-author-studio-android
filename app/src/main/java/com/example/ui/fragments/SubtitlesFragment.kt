package com.example.ui.fragments

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.MainActivity
import com.example.R
import com.example.data.SrtParser
import com.example.domain.Formatters
import com.example.domain.SubtitleCue
import com.example.domain.SubtitleTrack
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch

class SubtitlesFragment : Fragment() {

    private var selectedLang = "en"
    private var selectedMargin = 24

    private val importSrtLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        val raw = act.container.repository.readTextFromUri(uri)
        if (raw.isNullOrBlank()) {
            Toast.makeText(act, "Could not read SRT file.", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val cues = SrtParser.parse(raw)
        val info = act.container.repository.probeMediaUri(uri)
        val titleId = act.container.project.value.videoTitles.firstOrNull()?.id ?: ""
        act.container.updateProject { p ->
            p.copy(
                subtitles = p.subtitles + SubtitleTrack(
                    titleId = titleId,
                    fileName = info.displayName,
                    sourceUri = uri.toString(),
                    language = selectedLang,
                    cues = cues,
                    verticalOffsetPx = selectedMargin
                )
            )
        }
        Toast.makeText(act, "Imported ${cues.size} cue(s) from ${info.displayName}", Toast.LENGTH_SHORT).show()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_subtitles, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val spLang = view.findViewById<Spinner>(R.id.sp_sub_lang)
        val sbMargin = view.findViewById<SeekBar>(R.id.sb_sub_margin)
        val tvMargin = view.findViewById<TextView>(R.id.tv_sub_margin_label)
        val container = view.findViewById<LinearLayout>(R.id.subtitles_container)
        val empty = view.findViewById<TextView>(R.id.subtitles_empty)

        UiHelpers.bindSpinner(spLang, R.array.languages, 0)
        sbMargin.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                selectedMargin = progress
                tvMargin.text = "Bottom Margin: $progress px"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        view.findViewById<View>(R.id.btn_import_srt).setOnClickListener {
            selectedLang = spLang.selectedItem?.toString()?.substringBefore(" ") ?: "en"
            importSrtLauncher.launch(arrayOf("*/*"))
        }

        view.findViewById<View>(R.id.btn_add_sample_cue).setOnClickListener {
            val lang = spLang.selectedItem?.toString()?.substringBefore(" ") ?: "en"
            val input = EditText(act).apply { hint = "Subtitle line text" }
            AlertDialog.Builder(act)
                .setTitle("Add Subtitle Cue")
                .setView(input)
                .setPositiveButton("Add") { _, _ ->
                    val txt = input.text.toString().trim().ifEmpty { "Subtitle text" }
                    act.container.updateProject { p ->
                        val existing = p.subtitles.firstOrNull()
                        if (existing == null) {
                            val t = SubtitleTrack(
                                titleId = p.videoTitles.firstOrNull()?.id ?: "",
                                fileName = "manual_$lang.srt",
                                sourceUri = "",
                                language = lang,
                                cues = listOf(SubtitleCue(1, 0L, 4000L, txt)),
                                verticalOffsetPx = selectedMargin
                            )
                            p.copy(subtitles = listOf(t))
                        } else {
                            val nextIdx = existing.cues.size + 1
                            val start = (existing.cues.lastOrNull()?.endMs ?: 0L) + 500L
                            val updated = existing.copy(cues = existing.cues + SubtitleCue(nextIdx, start, start + 3500L, txt))
                            p.copy(subtitles = listOf(updated) + p.subtitles.drop(1))
                        }
                    }
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                act.container.project.collect { proj ->
                    container.removeAllViews()
                    if (proj.subtitles.isEmpty()) {
                        empty.visibility = View.VISIBLE
                    } else {
                        empty.visibility = View.GONE
                        val inflater = LayoutInflater.from(act)
                        proj.subtitles.forEach { sub ->
                            val row = inflater.inflate(R.layout.item_media_row, container, false)
                            row.findViewById<TextView>(R.id.item_title_text).text = "${sub.fileName} [${sub.language}]"
                            val preview = sub.cues.firstOrNull()?.let { "${Formatters.formatTimestamp(it.startMs)}: \"${it.text}\"" } ?: "Empty"
                            row.findViewById<TextView>(R.id.item_subtitle_text).text =
                                "${sub.cues.size} cues · Margin ${sub.verticalOffsetPx}px · $preview"
                            row.setOnClickListener {
                                val spu = SrtParser.toSpumuxXml(
                                    sub,
                                    proj.videoDefaults.standard.width,
                                    proj.videoDefaults.standard.height
                                )
                                AlertDialog.Builder(act)
                                    .setTitle("spumux XML (${sub.fileName})")
                                    .setMessage(spu)
                                    .setPositiveButton("Close", null)
                                    .show()
                            }
                            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                                act.container.updateProject { p -> p.copy(subtitles = p.subtitles.filterNot { it.id == sub.id }) }
                            }
                            container.addView(row)
                        }
                    }
                }
            }
        }
    }
}
