package com.example.ui.fragments

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.AudioTrack
import com.example.domain.Formatters
import com.example.domain.ProjectMode
import com.example.nativebridge.DvdCore
import com.example.ui.UiHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class DvdAudioFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private val sampleRates = listOf(44100, 48000, 88200, 96000, 176400, 192000)
    private val channelCounts = listOf(2, 1, 6)

    private lateinit var spRate: Spinner
    private lateinit var spBits: Spinner
    private lateinit var spCh: Spinner
    private lateinit var etGroup: EditText
    private lateinit var tvRateStatus: TextView
    private lateinit var btnDownsample: Button

    private val pickOutputFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) return@registerForActivityResult
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { requireContext().contentResolver.takePersistableUriPermission(treeUri, flags) }
            app.updateProject { it.copy(outputFolderUri = treeUri.toString()) }
            Toast.makeText(requireContext(), "Output folder set (SAF)", Toast.LENGTH_SHORT).show()
        }

    private val pickAudioLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            val groupNum = (etGroup.text.toString().toIntOrNull() ?: 1).coerceIn(1, 9)
            val rate = sampleRates.getOrElse(spRate.selectedItemPosition) { 96000 }
            val bits = if (spBits.selectedItemPosition == 0) 16 else 24
            val ch = channelCounts.getOrElse(spCh.selectedItemPosition) { 2 }

            viewLifecycleOwner.lifecycleScope.launch {
                val cur = app.project.value
                val inGroupCount = cur.audioTracks.count { it.groupNumber == groupNum }
                val slots = (99 - inGroupCount).coerceAtLeast(0)
                if (slots == 0) {
                    Toast.makeText(requireContext(), "Group $groupNum already has 99 tracks (DVD-Audio max).", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val probeDir = File(app.repository.tempDir, "probed_audio").apply { mkdirs() }
                val added = mutableListOf<AudioTrack>()
                withContext(Dispatchers.IO) {
                    uris.take(slots).forEachIndexed { idx, uri ->
                        runCatching {
                            requireContext().contentResolver.takePersistableUriPermission(
                                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        val name = app.storage.getDisplayName(uri, "track_${inGroupCount + idx + 1}.wav")
                        val staged = app.storage.resolveOrCopyToWorkFile(uri.toString(), probeDir, name)
                        val probe = app.toolRunner.probeMediaFile(staged)
                        added.add(
                            AudioTrack(
                                groupNumber = groupNum,
                                trackNumber = inGroupCount + idx + 1,
                                fileName = name,
                                sourceUri = uri.toString(),
                                localCachedPath = staged.absolutePath,
                                title = name.substringBeforeLast('.').ifBlank { "Track ${inGroupCount + idx + 1}" },
                                durationMs = probe.durationMs,
                                sampleRateHz = rate,
                                bitDepth = bits,
                                channels = ch,
                                fileSizeBytes = staged.length(),
                                format = name.substringAfterLast('.', "WAV").uppercase(Locale.US)
                            )
                        )
                    }
                }
                app.updateProject { proj ->
                    val nextMode = if (proj.mode == ProjectMode.DVD_VIDEO && !proj.hybridVideoTs) {
                        ProjectMode.DVD_AUDIO
                    } else proj.mode
                    proj.copy(mode = nextMode, audioTracks = proj.audioTracks + added)
                }
                Toast.makeText(requireContext(), "Added ${added.size} audio track(s) to Group $groupNum", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_dvd_audio, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val etAlbum = view.findViewById<EditText>(R.id.et_audio_album)
        val etArtist = view.findViewById<EditText>(R.id.et_audio_artist)
        val cbHybrid = view.findViewById<CheckBox>(R.id.cb_daudio_hybrid)
        spRate = view.findViewById(R.id.sp_daudio_rate)
        spBits = view.findViewById(R.id.sp_daudio_bits)
        spCh = view.findViewById(R.id.sp_daudio_channels)
        etGroup = view.findViewById(R.id.et_daudio_group)
        tvRateStatus = view.findViewById(R.id.tv_daudio_rate_status)
        btnDownsample = view.findViewById(R.id.btn_daudio_downsample)

        UiHelpers.bindSpinner(spRate, R.array.dvd_audio_sample_rates, 3) // default 96 kHz
        UiHelpers.bindSpinner(spBits, R.array.dvd_audio_bit_depths, 1)   // default 24-bit
        UiHelpers.bindSpinner(spCh, R.array.audio_channel_layouts, 0)    // default Stereo

        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updateRateCheck()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        spRate.onItemSelectedListener = listener
        spBits.onItemSelectedListener = listener
        spCh.onItemSelectedListener = listener

        btnDownsample.setOnClickListener {
            spRate.setSelection(3) // 96000 Hz
            spBits.setSelection(1) // 24-bit
            spCh.setSelection(0)   // Stereo (2.0)
            app.updateProject { p ->
                p.copy(audioTracks = p.audioTracks.map { t ->
                    val rate = if (t.channels > 2 && t.sampleRateHz > 96000) 96000 else t.sampleRateHz
                    val ch = if (rate > 96000) 2 else t.channels
                    val bits = if (rate.toLong() * t.bitDepth * ch > 9_600_000L) 16 else t.bitDepth
                    t.copy(sampleRateHz = rate, channels = ch, bitDepth = bits)
                })
            }
            updateRateCheck()
            Toast.makeText(requireContext(), "Adjusted format inside 9.6 Mbps LPCM ceiling", Toast.LENGTH_SHORT).show()
        }

        cbHybrid.setOnCheckedChangeListener { _, checked ->
            app.updateProject { p ->
                p.copy(
                    hybridVideoTs = checked,
                    mode = if (checked) ProjectMode.HYBRID else if (p.videoTitles.isEmpty()) ProjectMode.DVD_AUDIO else p.mode
                )
            }
        }

        val tvSafFolder = view.findViewById<TextView>(R.id.tv_daudio_saf_folder)
        val btnClearSaf = view.findViewById<Button>(R.id.btn_daudio_clear_saf_folder)

        view.findViewById<Button>(R.id.btn_daudio_pick_saf_folder).setOnClickListener {
            val initial = app.project.value.outputFolderUri
                .takeIf { it.startsWith("content://") }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            pickOutputFolderLauncher.launch(initial)
        }
        btnClearSaf.setOnClickListener {
            val oldUriStr = app.project.value.outputFolderUri
            if (oldUriStr.startsWith("content://")) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching {
                    requireContext().contentResolver.releasePersistableUriPermission(Uri.parse(oldUriStr), flags)
                }
            }
            app.updateProject { it.copy(outputFolderUri = "") }
            Toast.makeText(requireContext(), "Using default internal storage", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btn_add_audio_saf).setOnClickListener {
            pickAudioLauncher.launch(arrayOf("audio/*", "*/*"))
        }

        view.findViewById<Button>(R.id.btn_build_dvda).setOnClickListener {
            app.updateProject { p ->
                p.copy(
                    albumTitle = etAlbum.text.toString().trim(),
                    albumArtist = etArtist.text.toString().trim(),
                    mode = if (p.hybridVideoTs) ProjectMode.HYBRID else ProjectMode.DVD_AUDIO
                )
            }
            val tracks = app.project.value.audioTracks
            if (tracks.isEmpty()) {
                Toast.makeText(requireContext(), "Add at least 1 audio track first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val rep = updateRateCheck()
            if (rep.hardBlocked || !rep.valid) {
                Toast.makeText(requireContext(), rep.errors.firstOrNull() ?: "Format blocked (>9.6 Mbps)", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            app.startBuildJob(resumeFromCheckpoint = false)
            Toast.makeText(requireContext(), "Started DVD-Audio build in foreground service", Toast.LENGTH_SHORT).show()
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                if (!etAlbum.hasFocus() && etAlbum.text.toString() != proj.albumTitle) {
                    etAlbum.setText(proj.albumTitle)
                }
                if (!etArtist.hasFocus() && etArtist.text.toString() != proj.albumArtist) {
                    etArtist.setText(proj.albumArtist)
                }
                cbHybrid.isChecked = proj.hybridVideoTs
                if (proj.outputFolderUri.isBlank()) {
                    tvSafFolder.text = getString(R.string.saf_output_default)
                    btnClearSaf.visibility = View.GONE
                } else {
                    val hasPerm = app.storage.hasTreeUriWritePermission(proj.outputFolderUri)
                    val label = app.storage.describeTreeUri(proj.outputFolderUri)
                    tvSafFolder.text = if (hasPerm) "SAF: $label" else "SAF: $label\n${getString(R.string.saf_output_permission_lost)}"
                    btnClearSaf.visibility = View.VISIBLE
                }
                renderTracks(view, proj.audioTracks)
            }
        }
        updateRateCheck()
    }

    private fun updateRateCheck(): com.example.nativebridge.ComplianceCheckResult {
        val rate = sampleRates.getOrElse(spRate.selectedItemPosition) { 96000 }
        val bits = if (spBits.selectedItemPosition == 0) 16 else 24
        val ch = channelCounts.getOrElse(spCh.selectedItemPosition) { 2 }
        val groupNum = (etGroup.text.toString().toIntOrNull() ?: 1).coerceIn(1, 9)
        val rep = DvdCore.checkAudioCompliance(groupNum, 1, rate, bits, ch)
        val mbps = String.format(Locale.US, "%.2f Mbps", rep.bitrateBps / 1_000_000.0)

        if (rep.hardBlocked || !rep.valid) {
            tvRateStatus.text = "BLOCKED ($mbps): ${rep.errors.firstOrNull().orEmpty()}"
            tvRateStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_error))
            btnDownsample.visibility = View.VISIBLE
        } else {
            tvRateStatus.text = "Compliant LPCM: $rate Hz · $bits-bit · ${ch}ch ($mbps <= 9.60 Mbps)"
            tvRateStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_success))
            btnDownsample.visibility = View.GONE
        }
        return rep
    }

    private fun renderTracks(root: View, tracks: List<AudioTrack>) {
        val container = root.findViewById<LinearLayout>(R.id.audio_tracks_container)
        val empty = root.findViewById<TextView>(R.id.audio_tracks_empty)
        val summary = root.findViewById<TextView>(R.id.audio_capacity_summary)
        container.removeAllViews()
        empty.visibility = if (tracks.isEmpty()) View.VISIBLE else View.GONE

        val estBytes = tracks.sumOf { t ->
            (t.sampleRateHz.toLong() * (t.bitDepth / 8) * t.channels * (t.durationMs / 1000.0)).toLong()
        }
        val groupCount = tracks.map { it.groupNumber }.distinct().size
        summary.text = "${tracks.size} tracks across $groupCount group(s) · Est. LPCM size: ${Formatters.formatBytes(estBytes)}"

        tracks.forEach { t ->
            val row = layoutInflater.inflate(R.layout.item_media_row, container, false)
            row.findViewById<TextView>(R.id.item_title_text).text = "G${t.groupNumber}·T${t.trackNumber} ${t.title}"
            row.findViewById<TextView>(R.id.item_subtitle_text).text =
                "${t.sampleRateHz} Hz · ${t.bitDepth}-bit · ${t.channels}ch · ${Formatters.formatDurationShort(t.durationMs)}"
            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                app.updateProject { p -> p.copy(audioTracks = p.audioTracks.filterNot { it.id == t.id }) }
            }
            container.addView(row)
        }
    }
}
