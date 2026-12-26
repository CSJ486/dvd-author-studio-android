package com.example.ui.fragments

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.MainActivity
import com.example.R
import com.example.data.DvdXmlGenerator
import com.example.domain.*
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch

class DvdVideoFragment : Fragment() {

    private val pickVideosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        uris.forEach { uri ->
            runCatching {
                act.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val info = act.container.repository.probeMediaUri(uri)
            act.container.updateProject { proj ->
                val nextNum = proj.videoTitles.size + 1
                val newTitle = VideoTitle(
                    titleNumber = nextNum,
                    titleName = info.displayName.substringBeforeLast('.').ifEmpty { "Title $nextNum" },
                    fileName = info.displayName,
                    sourceUri = uri.toString(),
                    durationMs = info.durationMs,
                    fileSizeBytes = info.sizeBytes,
                    width = info.width,
                    height = info.height,
                    mimeType = info.mimeType,
                    settings = proj.videoDefaults
                )
                val initialChapter = ChapterEntry(
                    titleId = newTitle.id,
                    name = "Chapter 1",
                    timestampMs = 0L
                )
                proj.copy(
                    videoTitles = proj.videoTitles + newTitle,
                    chapters = proj.chapters + initialChapter
                )
            }
        }
        Toast.makeText(act, "Added ${uris.size} video title(s)", Toast.LENGTH_SHORT).show()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_dvd_video, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        setupTabs(view)

        val titlesContainer = view.findViewById<LinearLayout>(R.id.video_titles_container)
        val titlesEmpty = view.findViewById<TextView>(R.id.video_titles_empty)

        val spStandard = view.findViewById<Spinner>(R.id.sp_video_standard)
        val spPreset = view.findViewById<Spinner>(R.id.sp_video_preset)
        val spFps = view.findViewById<Spinner>(R.id.sp_frame_rate)
        val spScan = view.findViewById<Spinner>(R.id.sp_scan_mode)
        val spScaling = view.findViewById<Spinner>(R.id.sp_scaling_mode)
        val spProfile = view.findViewById<Spinner>(R.id.sp_mpeg_profile)
        val spAudioCodec = view.findViewById<Spinner>(R.id.sp_vaudio_codec)
        val spAudioCh = view.findViewById<Spinner>(R.id.sp_vaudio_channels)
        val spAudioBr = view.findViewById<Spinner>(R.id.sp_vaudio_bitrate)
        val spAudioLang = view.findViewById<Spinner>(R.id.sp_vaudio_lang)

        val defaults = act.container.project.value.videoDefaults
        UiHelpers.bindSpinner(spStandard, R.array.tv_standards, if (defaults.standard == TvStandard.PAL) 1 else 0)
        UiHelpers.bindSpinner(spPreset, R.array.video_presets, 1)
        UiHelpers.bindSpinner(spFps, R.array.frame_rates, if (defaults.standard == TvStandard.PAL) 2 else 0)
        UiHelpers.bindSpinner(spScan, R.array.scan_modes, 0)
        UiHelpers.bindSpinner(spScaling, R.array.scaling_modes, 0)
        UiHelpers.bindSpinner(spProfile, R.array.mpeg_profiles, 0)
        UiHelpers.bindSpinner(spAudioCodec, R.array.video_audio_codecs, 0)
        UiHelpers.bindSpinner(spAudioCh, R.array.audio_channel_layouts, 0)
        UiHelpers.bindSpinner(spAudioBr, R.array.video_audio_bitrates, 1)
        UiHelpers.bindSpinner(spAudioLang, R.array.languages, 0)

        val etBitrate = view.findViewById<EditText>(R.id.et_video_bitrate).apply { setText(defaults.videoBitrateKbps.toString()) }
        val etMaxBitrate = view.findViewById<EditText>(R.id.et_max_bitrate).apply { setText(defaults.maxBitrateKbps.toString()) }
        val etGop = view.findViewById<EditText>(R.id.et_gop_size).apply { setText(defaults.gopSize.toString()) }
        val rb169 = view.findViewById<RadioButton>(R.id.rb_aspect_16_9)
        val rb43 = view.findViewById<RadioButton>(R.id.rb_aspect_4_3)
        if (defaults.aspectRatio == "4:3") rb43.isChecked = true else rb169.isChecked = true
        val cbDeint = view.findViewById<CheckBox>(R.id.cb_deinterlace).apply { isChecked = defaults.deinterlace }
        val cbCrop = view.findViewById<CheckBox>(R.id.cb_crop).apply { isChecked = defaults.cropEnabled }
        val cbPad = view.findViewById<CheckBox>(R.id.cb_pad).apply { isChecked = defaults.padEnabled }
        val etDelay = view.findViewById<EditText>(R.id.et_vaudio_delay).apply { setText(defaults.audioDelayMs.toString()) }
        val cbNorm = view.findViewById<CheckBox>(R.id.cb_vaudio_normalize).apply { isChecked = defaults.audioNormalize }

        spPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                when (pos) {
                    0 -> { etBitrate.setText("6000"); etMaxBitrate.setText("9000") }
                    1 -> { etBitrate.setText("4500"); etMaxBitrate.setText("8500") }
                    2 -> { etBitrate.setText("3000"); etMaxBitrate.setText("7000") }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        view.findViewById<View>(R.id.btn_add_video_saf).setOnClickListener {
            pickVideosLauncher.launch(arrayOf("video/*"))
        }

        view.findViewById<View>(R.id.btn_preview_dvdauthor_xml).setOnClickListener {
            val xml = DvdXmlGenerator.generateDvdAuthorXml(act.container.project.value)
            val tv = TextView(act).apply {
                text = xml
                textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
                setPadding(32, 24, 32, 24)
                setTextIsSelectable(true)
            }
            AlertDialog.Builder(act)
                .setTitle("Generated dvdauthor.xml")
                .setView(ScrollView(act).apply { addView(tv) })
                .setPositiveButton("Close", null)
                .show()
        }

        fun collectSettings(): VideoConversionSettings {
            val std = if (spStandard.selectedItemPosition == 1) TvStandard.PAL else TvStandard.NTSC
            val audioBr = when (spAudioBr.selectedItemPosition) {
                0 -> 192; 1 -> 224; 2 -> 256; 3 -> 384; 4 -> 448; else -> 1536
            }
            val lang = spAudioLang.selectedItem?.toString()?.substringBefore(" ") ?: "en"
            return VideoConversionSettings(
                standard = std,
                aspectRatio = if (rb43.isChecked) "4:3" else "16:9",
                videoBitrateKbps = etBitrate.text.toString().toIntOrNull() ?: 4500,
                maxBitrateKbps = etMaxBitrate.text.toString().toIntOrNull() ?: 8500,
                gopSize = etGop.text.toString().toIntOrNull() ?: 15,
                profileLevel = if (spProfile.selectedItemPosition == 1) "SP@ML" else "MP@ML",
                pixelFormat = "yuv420p",
                frameRateLabel = spFps.selectedItem?.toString() ?: "29.97 fps (NTSC)",
                scanMode = spScan.selectedItem?.toString() ?: "Progressive",
                scalingMode = spScaling.selectedItem?.toString() ?: "Letterbox",
                deinterlace = cbDeint.isChecked,
                cropEnabled = cbCrop.isChecked,
                padEnabled = cbPad.isChecked,
                audioCodec = spAudioCodec.selectedItem?.toString() ?: "AC-3",
                audioChannelLayout = spAudioCh.selectedItem?.toString() ?: "Stereo (2.0)",
                audioBitrateKbps = audioBr,
                audioSampleRateHz = 48000,
                audioDelayMs = etDelay.text.toString().toIntOrNull() ?: 0,
                audioNormalize = cbNorm.isChecked,
                audioLanguage = lang
            )
        }

        view.findViewById<View>(R.id.btn_apply_video_settings).setOnClickListener {
            val s = collectSettings()
            val issues = ValidationEngine.validateVideoSettings("Defaults", s)
            act.container.updateProject { p ->
                p.copy(videoDefaults = s, videoTitles = p.videoTitles.map { it.copy(settings = s) })
            }
            val msg = if (issues.isEmpty()) "Valid DVD-Video settings applied." else issues.joinToString("\n") { "${it.severity}: ${it.message}" }
            AlertDialog.Builder(act).setTitle("DVD-Video Validation").setMessage(msg).setPositiveButton("OK", null).show()
        }

        view.findViewById<View>(R.id.btn_apply_vaudio_settings).setOnClickListener {
            val s = collectSettings()
            act.container.updateProject { p ->
                p.copy(videoDefaults = s, videoTitles = p.videoTitles.map { it.copy(settings = s) })
            }
            Toast.makeText(act, "Applied ${s.audioCodec} · ${s.audioBitrateKbps} kbps · 48 kHz", Toast.LENGTH_SHORT).show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                act.container.project.collect { proj ->
                    titlesContainer.removeAllViews()
                    if (proj.videoTitles.isEmpty()) {
                        titlesEmpty.visibility = View.VISIBLE
                    } else {
                        titlesEmpty.visibility = View.GONE
                        val inflater = LayoutInflater.from(act)
                        proj.videoTitles.forEachIndexed { idx, t ->
                            val row = inflater.inflate(R.layout.item_media_row, titlesContainer, false)
                            row.findViewById<TextView>(R.id.item_title_text).text = "Title ${t.titleNumber}: ${t.titleName}"
                            val res = if (t.width > 0) "${t.width}×${t.height}" else "Unprobed"
                            row.findViewById<TextView>(R.id.item_subtitle_text).text =
                                "${t.fileName} · ${Formatters.formatDurationShort(t.durationMs)} · $res · ${Formatters.formatBytes(t.fileSizeBytes)}"
                            val btnUp = row.findViewById<ImageButton>(R.id.item_btn_up).apply { visibility = View.VISIBLE }
                            val btnDown = row.findViewById<ImageButton>(R.id.item_btn_down).apply { visibility = View.VISIBLE }
                            btnUp.setOnClickListener {
                                if (idx > 0) moveTitle(act, idx, idx - 1)
                            }
                            btnDown.setOnClickListener {
                                if (idx < proj.videoTitles.lastIndex) moveTitle(act, idx, idx + 1)
                            }
                            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                                act.container.updateProject { p ->
                                    val filtered = p.videoTitles.filterNot { it.id == t.id }
                                        .mapIndexed { i, item -> item.copy(titleNumber = i + 1) }
                                    p.copy(
                                        videoTitles = filtered,
                                        chapters = p.chapters.filterNot { it.titleId == t.id }
                                    )
                                }
                            }
                            titlesContainer.addView(row)
                        }
                    }
                }
            }
        }
    }

    private fun moveTitle(act: MainActivity, from: Int, to: Int) {
        act.container.updateProject { p ->
            val list = p.videoTitles.toMutableList()
            val item = list.removeAt(from)
            list.add(to, item)
            p.copy(videoTitles = list.mapIndexed { i, t -> t.copy(titleNumber = i + 1) })
        }
    }

    private fun setupTabs(view: View) {
        val tabs = listOf(
            Triple(view.findViewById<View>(R.id.tab_video_titles), view.findViewById<TextView>(R.id.tab_video_titles_txt), view.findViewById<View>(R.id.tab_video_titles_ind)),
            Triple(view.findViewById<View>(R.id.tab_video_settings), view.findViewById<TextView>(R.id.tab_video_settings_txt), view.findViewById<View>(R.id.tab_video_settings_ind)),
            Triple(view.findViewById<View>(R.id.tab_video_audio), view.findViewById<TextView>(R.id.tab_video_audio_txt), view.findViewById<View>(R.id.tab_video_audio_ind))
        )
        val panels = listOf(
            view.findViewById<View>(R.id.panel_video_titles),
            view.findViewById<View>(R.id.panel_video_settings),
            view.findViewById<View>(R.id.panel_video_audio)
        )
        val white = ContextCompat.getColor(view.context, R.color.md_white)
        val dim = ContextCompat.getColor(view.context, R.color.md_white_70)
        val accent = ContextCompat.getColor(view.context, R.color.md_accent)

        tabs.forEachIndexed { idx, (tab, _, _) ->
            tab.setOnClickListener {
                tabs.forEachIndexed { j, (_, tv, ind) ->
                    tv.setTextColor(if (j == idx) white else dim)
                    ind.setBackgroundColor(if (j == idx) accent else android.graphics.Color.TRANSPARENT)
                    panels[j].visibility = if (j == idx) View.VISIBLE else View.GONE
                }
            }
        }
    }
}
