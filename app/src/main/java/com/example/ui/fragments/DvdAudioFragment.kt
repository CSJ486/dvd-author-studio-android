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
import com.example.data.DvdXmlGenerator
import com.example.domain.AudioTrack
import com.example.domain.Formatters
import com.example.domain.ValidationEngine
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch

class DvdAudioFragment : Fragment() {

    private var defaultRate = 96000
    private var defaultBits = 24
    private var defaultGroup = 1
    private var defaultChannels = 2
    private var defaultMlp = false

    private val pickAudioLauncher = registerForActivityResult(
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
            val ext = info.displayName.substringAfterLast('.', "WAV").uppercase()
            val album = act.container.project.value.albumTitle
            val artist = act.container.project.value.albumArtist
            act.container.updateProject { p ->
                val nextTrack = p.audioTracks.size + 1
                val track = AudioTrack(
                    groupNumber = defaultGroup.coerceIn(1, 9),
                    trackNumber = nextTrack,
                    fileName = info.displayName,
                    sourceUri = uri.toString(),
                    title = info.displayName.substringBeforeLast('.').ifEmpty { "Track $nextTrack" },
                    artist = artist,
                    album = album,
                    durationMs = info.durationMs,
                    sampleRateHz = defaultRate,
                    bitDepth = defaultBits,
                    channels = defaultChannels,
                    fileSizeBytes = info.sizeBytes,
                    format = ext,
                    mlpExperimental = defaultMlp
                )
                p.copy(audioTracks = p.audioTracks + track)
            }
        }
        Toast.makeText(act, "Added ${uris.size} audio track(s)", Toast.LENGTH_SHORT).show()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_dvd_audio, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val etAlbum = view.findViewById<EditText>(R.id.et_audio_album)
        val etArtist = view.findViewById<EditText>(R.id.et_audio_artist)
        val etGroup = view.findViewById<EditText>(R.id.et_daudio_group)
        val spRate = view.findViewById<Spinner>(R.id.sp_daudio_rate)
        val spBits = view.findViewById<Spinner>(R.id.sp_daudio_bits)
        val spChannels = view.findViewById<Spinner>(R.id.sp_daudio_channels)
        val cbMlp = view.findViewById<CheckBox>(R.id.cb_mlp_experimental)
        val capSummary = view.findViewById<TextView>(R.id.audio_capacity_summary)
        val container = view.findViewById<LinearLayout>(R.id.audio_tracks_container)
        val empty = view.findViewById<TextView>(R.id.audio_tracks_empty)

        UiHelpers.bindSpinner(spRate, R.array.dvd_audio_sample_rates, 3)
        UiHelpers.bindSpinner(spBits, R.array.dvd_audio_bit_depths, 1)
        UiHelpers.bindSpinner(spChannels, R.array.audio_channel_layouts, 0)

        etAlbum.setText(act.container.project.value.albumTitle)
        etArtist.setText(act.container.project.value.albumArtist)

        view.findViewById<View>(R.id.btn_add_audio_saf).setOnClickListener {
            defaultRate = when (spRate.selectedItemPosition) {
                0 -> 44100; 1 -> 48000; 2 -> 88200; 3 -> 96000; 4 -> 176400; else -> 192000
            }
            defaultBits = if (spBits.selectedItemPosition == 0) 16 else 24
            defaultGroup = etGroup.text.toString().toIntOrNull()?.coerceIn(1, 9) ?: 1
            defaultChannels = when (spChannels.selectedItemPosition) {
                1 -> 1; 2 -> 6; else -> 2
            }
            defaultMlp = cbMlp.isChecked
            act.container.updateProject {
                it.copy(
                    albumTitle = etAlbum.text.toString().trim(),
                    albumArtist = etArtist.text.toString().trim()
                )
            }
            if (defaultRate > 96000 && defaultChannels > 2) {
                Toast.makeText(act, "Warning: $defaultRate Hz allows max 2 channels in DVD-Audio", Toast.LENGTH_LONG).show()
            }
            pickAudioLauncher.launch(arrayOf("audio/*"))
        }

        view.findViewById<View>(R.id.btn_preview_dvda_cmd).setOnClickListener {
            val cmd = DvdXmlGenerator.generateDvdaAuthorCommand(
                act.container.project.value,
                act.container.repository.outputDir.absolutePath + "/AUDIO_TS"
            )
            AlertDialog.Builder(act)
                .setTitle("dvda-author CLI Specification")
                .setMessage(cmd)
                .setPositiveButton("Close", null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                act.container.project.collect { proj ->
                    val est = proj.audioTracks.sumOf { ValidationEngine.estimateAudioTrackBytes(it) }
                    capSummary.text = "${proj.audioTracks.size} track(s) · Estimated AUDIO_TS: ${Formatters.formatBytes(est)}"
                    container.removeAllViews()
                    if (proj.audioTracks.isEmpty()) {
                        empty.visibility = View.VISIBLE
                    } else {
                        empty.visibility = View.GONE
                        val inflater = LayoutInflater.from(act)
                        proj.audioTracks.forEachIndexed { idx, t ->
                            val row = inflater.inflate(R.layout.item_media_row, container, false)
                            val mlpTag = if (t.mlpExperimental) " · [MLP exp.]" else ""
                            row.findViewById<TextView>(R.id.item_title_text).text =
                                "G${t.groupNumber} T${t.trackNumber}: ${t.title}$mlpTag"
                            row.findViewById<TextView>(R.id.item_subtitle_text).text =
                                "${t.fileName} · ${t.sampleRateHz / 1000.0} kHz/${t.bitDepth}-bit/${t.channels}ch · ${Formatters.formatDurationShort(t.durationMs)}"
                            val btnUp = row.findViewById<ImageButton>(R.id.item_btn_up).apply { visibility = View.VISIBLE }
                            val btnDown = row.findViewById<ImageButton>(R.id.item_btn_down).apply { visibility = View.VISIBLE }
                            btnUp.setOnClickListener { if (idx > 0) moveTrack(act, idx, idx - 1) }
                            btnDown.setOnClickListener { if (idx < proj.audioTracks.lastIndex) moveTrack(act, idx, idx + 1) }
                            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                                act.container.updateProject { p ->
                                    p.copy(audioTracks = p.audioTracks.filterNot { it.id == t.id }.mapIndexed { i, item -> item.copy(trackNumber = i + 1) })
                                }
                            }
                            container.addView(row)
                        }
                    }
                }
            }
        }
    }

    private fun moveTrack(act: MainActivity, from: Int, to: Int) {
        act.container.updateProject { p ->
            val list = p.audioTracks.toMutableList()
            val item = list.removeAt(from)
            list.add(to, item)
            p.copy(audioTracks = list.mapIndexed { i, t -> t.copy(trackNumber = i + 1) })
        }
    }
}
