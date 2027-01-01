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
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.AudioTrack
import com.example.domain.DvdaAudioCodecOption
import com.example.domain.Formatters
import com.example.domain.JobStatus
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
    private val bitDepths = listOf(16, 20, 24)
    private val channelCounts = listOf(2, 1, 6)

    private lateinit var spCodec: Spinner
    private lateinit var spRate: Spinner
    private lateinit var spBits: Spinner
    private lateinit var spCh: Spinner
    private lateinit var cbMlpDownmix: CheckBox
    private lateinit var cbMlpFallback: CheckBox
    private lateinit var etGroup: EditText
    private lateinit var tvRateStatus: TextView
    private lateinit var btnDownsample: Button
    private var syncingFromProject = false
    private var pendingBuildAfterSaf = false

    private fun selectedCodec(): DvdaAudioCodecOption =
        DvdaAudioCodecOption.values().getOrElse(spCodec.selectedItemPosition) { DvdaAudioCodecOption.MLP }

    private fun selectedBits(): Int =
        bitDepths.getOrElse(spBits.selectedItemPosition) { 24 }

    private val pickOutputFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) {
                pendingBuildAfterSaf = false
                return@registerForActivityResult
            }
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { requireContext().contentResolver.takePersistableUriPermission(treeUri, flags) }
            app.updateProject { it.copy(outputFolderUri = treeUri.toString()) }
            Toast.makeText(requireContext(), "Output folder set (SAF)", Toast.LENGTH_SHORT).show()
            if (pendingBuildAfterSaf) {
                pendingBuildAfterSaf = false
                checkIsoCollisionAndProceed {
                    app.startBuildJob(resumeFromCheckpoint = false)
                    Toast.makeText(requireContext(), "Started DVD-Audio (${selectedCodec().name}) build", Toast.LENGTH_SHORT).show()
                }
            }
        }

    private val pickAudioLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            val groupNum = (etGroup.text.toString().toIntOrNull() ?: 1).coerceIn(1, 9)
            val codec = selectedCodec()
            val rate = sampleRates.getOrElse(spRate.selectedItemPosition) { 96000 }
            var bits = selectedBits()
            if (codec == DvdaAudioCodecOption.LPCM && bits == 20) bits = 24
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
                val failed = mutableListOf<String>()
                withContext(Dispatchers.IO) {
                    uris.take(slots).forEachIndexed { idx, uri ->
                        runCatching {
                            requireContext().contentResolver.takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        val name = app.storage.getDisplayName(uri, "track_${inGroupCount + idx + 1}.wav")
                        try {
                            val staged = app.storage.resolveOrCopyToWorkFile(uri.toString(), probeDir, name)
                            val probe = app.toolRunner.probeMediaFile(staged)
                            added.add(
                                AudioTrack(
                                    groupNumber = groupNum,
                                    trackNumber = inGroupCount + added.size + 1,
                                    fileName = name,
                                    sourceUri = uri.toString(),
                                    localCachedPath = staged.absolutePath,
                                    title = name.substringBeforeLast('.').ifBlank { "Track ${inGroupCount + added.size + 1}" },
                                    durationMs = probe.durationMs,
                                    sampleRateHz = rate,
                                    bitDepth = bits,
                                    channels = ch,
                                    fileSizeBytes = staged.length(),
                                    format = name.substringAfterLast('.', "WAV").uppercase(Locale.US),
                                    codec = codec
                                )
                            )
                        } catch (t: Throwable) {
                            failed.add("• $name: ${t.message ?: "Unreadable audio file"}")
                        }
                    }
                }
                if (!isAdded) return@launch
                if (added.isNotEmpty()) {
                    app.updateProject { proj ->
                        val nextMode = if (proj.mode == ProjectMode.DVD_VIDEO && !proj.hybridVideoTs) {
                            ProjectMode.DVD_AUDIO
                        } else proj.mode
                        proj.copy(mode = nextMode, dvdaCodec = codec, audioTracks = proj.audioTracks + added)
                    }
                    Toast.makeText(requireContext(), "Added ${added.size} ${codec.name} track(s) to Group $groupNum", Toast.LENGTH_SHORT).show()
                }
                if (failed.isNotEmpty()) {
                    AlertDialog.Builder(requireContext())
                        .setTitle("Could Not Import ${failed.size} Audio File(s)")
                        .setMessage(failed.joinToString("\n") + "\n\nFix: Verify the file exists, is not empty, and app permission is granted.")
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_dvd_audio, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val etAlbum = view.findViewById<EditText>(R.id.et_audio_album)
        val etArtist = view.findViewById<EditText>(R.id.et_audio_artist)
        val cbHybrid = view.findViewById<CheckBox>(R.id.cb_daudio_hybrid)
        spCodec = view.findViewById(R.id.sp_daudio_codec)
        spRate = view.findViewById(R.id.sp_daudio_rate)
        spBits = view.findViewById(R.id.sp_daudio_bits)
        spCh = view.findViewById(R.id.sp_daudio_channels)
        cbMlpDownmix = view.findViewById(R.id.cb_daudio_mlp_downmix)
        cbMlpFallback = view.findViewById(R.id.cb_daudio_mlp_fallback)
        etGroup = view.findViewById(R.id.et_daudio_group)
        tvRateStatus = view.findViewById(R.id.tv_daudio_rate_status)
        btnDownsample = view.findViewById(R.id.btn_daudio_downsample)
        val btnBuild = view.findViewById<Button>(R.id.btn_build_dvda)
        val pbProgress = view.findViewById<ProgressBar>(R.id.pb_daudio_progress)
        val tvBuildStatus = view.findViewById<TextView>(R.id.tv_daudio_build_status)

        val initCodecIdx = app.project.value.dvdaCodec.ordinal
        UiHelpers.bindSpinner(spCodec, R.array.dvd_audio_codecs, initCodecIdx)
        UiHelpers.bindSpinner(spRate, R.array.dvd_audio_sample_rates, 3) // default 96 kHz
        UiHelpers.bindSpinner(spBits, R.array.dvd_audio_bit_depths, 2)   // default 24-bit
        UiHelpers.bindSpinner(spCh, R.array.audio_channel_layouts, 0)    // default Stereo

        spCodec.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val codec = selectedCodec()
                val isMlp = codec == DvdaAudioCodecOption.MLP
                cbMlpDownmix.visibility = if (isMlp) View.VISIBLE else View.GONE
                cbMlpFallback.visibility = if (isMlp) View.VISIBLE else View.GONE
                if (!isMlp && spBits.selectedItemPosition == 1) {
                    spBits.setSelection(2) // 24-bit for LPCM
                }
                if (!syncingFromProject && app.project.value.dvdaCodec != codec) {
                    app.updateProject { proj ->
                        proj.copy(
                            dvdaCodec = codec,
                            audioTracks = proj.audioTracks.map { t ->
                                val adjustedBits = if (!isMlp && t.bitDepth == 20) 24 else t.bitDepth
                                t.copy(codec = codec, bitDepth = adjustedBits)
                            }
                        )
                    }
                }
                updateRateCheck()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updateRateCheck()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        spRate.onItemSelectedListener = listener
        spBits.onItemSelectedListener = listener
        spCh.onItemSelectedListener = listener

        cbMlpDownmix.setOnCheckedChangeListener { _, checked ->
            if (!syncingFromProject) {
                app.updateProject { it.copy(dvdaMlpStereoDownmix = checked) }
            }
        }
        cbMlpFallback.setOnCheckedChangeListener { _, checked ->
            if (!syncingFromProject) {
                app.updateProject { it.copy(dvdaMlpAutoFallback = checked) }
            }
        }

        btnDownsample.setOnClickListener {
            spRate.setSelection(3) // 96000 Hz
            spBits.setSelection(2) // 24-bit
            spCh.setSelection(0)   // Stereo (2.0)
            app.updateProject { p ->
                p.copy(audioTracks = p.audioTracks.map { t ->
                    val rate = if (t.channels > 2 && t.sampleRateHz > 96000) 96000 else t.sampleRateHz
                    val ch = if (rate > 96000) 2 else t.channels
                    val bits = if (t.codec == DvdaAudioCodecOption.LPCM && rate.toLong() * t.bitDepth * ch > 9_600_000L) 16 else t.bitDepth
                    t.copy(sampleRateHz = rate, channels = ch, bitDepth = bits)
                })
            }
            updateRateCheck()
            Toast.makeText(requireContext(), "Adjusted format inside 9.6 Mbps ceiling", Toast.LENGTH_SHORT).show()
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

        btnBuild.setOnClickListener {
            val chosenCodec = selectedCodec()
            app.updateProject { p ->
                p.copy(
                    albumTitle = etAlbum.text.toString().trim(),
                    albumArtist = etArtist.text.toString().trim(),
                    dvdaCodec = chosenCodec,
                    dvdaMlpStereoDownmix = cbMlpDownmix.isChecked,
                    dvdaMlpAutoFallback = cbMlpFallback.isChecked,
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
                val msg = buildString {
                    if (rep.errors.isNotEmpty()) {
                        appendLine("Errors (${rep.errors.size}):")
                        rep.errors.forEach { appendLine("• $it") }
                    } else {
                        appendLine("Cause: Audio format exceeds the 9.6 Mbps DVD-Audio bitrate ceiling.")
                    }
                    if (rep.warnings.isNotEmpty()) {
                        appendLine()
                        appendLine("Warnings (${rep.warnings.size}):")
                        rep.warnings.forEach { appendLine("• $it") }
                    }
                    appendLine()
                    append("Fix: Enable auto-fallback, lower sample rate/bit depth, or switch codec to MLP.")
                }.trim()
                com.example.ui.UiHelpers.showErrorDialog(requireContext(), "Cannot Build DVD-Audio", msg)
                return@setOnClickListener
            }

            val safUri = app.project.value.outputFolderUri
            checkIsoCollisionAndProceed {
                if (!safUri.startsWith("content://") || !app.storage.hasTreeUriWritePermission(safUri)) {
                    AlertDialog.Builder(requireContext())
                        .setTitle(R.string.saf_not_set_build_title)
                        .setMessage(R.string.saf_not_set_build_message)
                        .setPositiveButton(R.string.btn_choose_saf_and_build) { _, _ ->
                            pendingBuildAfterSaf = true
                            val initial = safUri.takeIf { it.startsWith("content://") }?.let { runCatching { Uri.parse(it) }.getOrNull() }
                            pickOutputFolderLauncher.launch(initial)
                        }
                        .setNeutralButton(R.string.btn_build_private_staging) { _, _ ->
                            app.startBuildJob(resumeFromCheckpoint = false)
                            Toast.makeText(requireContext(), "Started DVD-Audio (${chosenCodec.name}) build", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(R.string.btn_cancel, null)
                        .show()
                } else {
                    app.startBuildJob(resumeFromCheckpoint = false)
                    Toast.makeText(requireContext(), "Started DVD-Audio (${chosenCodec.name}) build", Toast.LENGTH_SHORT).show()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            var lastRenderedTracks: List<AudioTrack>? = null
            var lastSafUri: String? = null
            var cachedSafDesc: String = ""
            launch {
                app.project.collect { proj ->
                    syncingFromProject = true
                    try {
                        if (!etAlbum.hasFocus() && etAlbum.text.toString() != proj.albumTitle) {
                            etAlbum.setText(proj.albumTitle)
                        }
                        if (!etArtist.hasFocus() && etArtist.text.toString() != proj.albumArtist) {
                            etArtist.setText(proj.albumArtist)
                        }
                        if (spCodec.selectedItemPosition != proj.dvdaCodec.ordinal) {
                            spCodec.setSelection(proj.dvdaCodec.ordinal)
                        }
                        val isMlp = proj.dvdaCodec == DvdaAudioCodecOption.MLP
                        cbMlpDownmix.visibility = if (isMlp) View.VISIBLE else View.GONE
                        cbMlpFallback.visibility = if (isMlp) View.VISIBLE else View.GONE
                        cbMlpDownmix.isChecked = proj.dvdaMlpStereoDownmix
                        cbMlpFallback.isChecked = proj.dvdaMlpAutoFallback
                        cbHybrid.isChecked = proj.hybridVideoTs
                    } finally {
                        syncingFromProject = false
                    }
                    if (proj.outputFolderUri != lastSafUri) {
                        lastSafUri = proj.outputFolderUri
                        if (proj.outputFolderUri.isBlank()) {
                            cachedSafDesc = ""
                            tvSafFolder.text = getString(R.string.saf_output_default)
                            btnClearSaf.visibility = View.GONE
                        } else {
                            val (hasPerm, label) = withContext(Dispatchers.IO) {
                                app.storage.hasTreeUriWritePermission(proj.outputFolderUri) to
                                    app.storage.describeTreeUri(proj.outputFolderUri)
                            }
                            cachedSafDesc = label
                            tvSafFolder.text = if (hasPerm) "SAF: $label" else "SAF: $label\n${getString(R.string.saf_output_permission_lost)}"
                            btnClearSaf.visibility = View.VISIBLE
                        }
                    }
                    if (lastRenderedTracks != proj.audioTracks) {
                        lastRenderedTracks = proj.audioTracks
                        renderTracks(view, proj.audioTracks)
                    }
                }
            }
            launch {
                app.queueState.collect { q ->
                    val running = q.status == JobStatus.RUNNING
                    btnBuild.isEnabled = !running
                    val showBar = q.status != JobStatus.IDLE
                    pbProgress.visibility = if (showBar) View.VISIBLE else View.GONE
                    tvBuildStatus.visibility = View.VISIBLE
                    if (showBar) {
                        pbProgress.progress = q.progressPercent
                        val err = q.errors.firstOrNull()?.let { "\nERROR: $it" }.orEmpty()
                        val warn = if (q.errors.isEmpty() && q.warnings.isNotEmpty()) {
                            "\n${q.warnings.size} warning(s): ${q.warnings.first()}"
                        } else ""
                        tvBuildStatus.text = "${q.progressPercent}% (${q.status.name}) · ${q.stageLabel}$err$warn"
                        val statusColor = when {
                            q.status == JobStatus.FAILED -> ContextCompat.getColor(requireContext(), R.color.md_error)
                            q.status == JobStatus.COMPLETED && q.warnings.isNotEmpty() -> ContextCompat.getColor(requireContext(), R.color.md_warning)
                            q.status == JobStatus.COMPLETED -> ContextCompat.getColor(requireContext(), R.color.md_success)
                            else -> {
                                val tv = android.util.TypedValue()
                                requireContext().theme.resolveAttribute(R.attr.appTextSecondary, tv, true)
                                tv.data
                            }
                        }
                        tvBuildStatus.setTextColor(statusColor)
                    } else {
                        val safUri = app.project.value.outputFolderUri
                        tvBuildStatus.text = if (!safUri.startsWith("content://")) {
                            "Not built yet · Choose a SAF (content://) output folder or tap Build DVD-Audio."
                        } else {
                            "Not built yet · Ready to export to SAF: ${cachedSafDesc.ifBlank { safUri }}"
                        }
                    }
                }
            }
        }
        updateRateCheck()
    }

    private fun updateRateCheck(): com.example.nativebridge.ComplianceCheckResult {
        val codec = selectedCodec()
        val rate = sampleRates.getOrElse(spRate.selectedItemPosition) { 96000 }
        val bits = selectedBits()
        val ch = channelCounts.getOrElse(spCh.selectedItemPosition) { 2 }
        val groupNum = (etGroup.text.toString().toIntOrNull() ?: 1).coerceIn(1, 9)
        val rep = DvdCore.checkAudioCompliance(groupNum, 1, rate, bits, ch, codec.code)
        val mbps = String.format(Locale.US, "%.2f Mbps", rep.bitrateBps / 1_000_000.0)

        if (rep.hardBlocked || !rep.valid) {
            tvRateStatus.text = "BLOCKED ($mbps): ${rep.errors.firstOrNull().orEmpty()}"
            tvRateStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_error))
            btnDownsample.visibility = View.VISIBLE
        } else if (codec == DvdaAudioCodecOption.MLP) {
            val estMlp = String.format(Locale.US, "%.2f Mbps", (rep.bitrateBps * 0.62) / 1_000_000.0)
            val upmixNote = if (ch == 6) "\n${getString(R.string.dvda_mlp_surround_upmix_info)}" else ""
            val warnNote = rep.warnings.firstOrNull()?.let { "\n$it" }.orEmpty()
            tvRateStatus.text = "Compliant MLP: $rate Hz · $bits-bit · ${ch}ch (~$estMlp est. from $mbps PCM · ~5 ms restart blocks)$upmixNote$warnNote"
            tvRateStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.md_success))
            btnDownsample.visibility = View.GONE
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
            val raw = (t.sampleRateHz.toLong() * (t.bitDepth / 8.0) * t.channels * (t.durationMs / 1000.0)).toLong()
            if (t.codec == DvdaAudioCodecOption.MLP) (raw * 62L) / 100L else raw
        }
        val groupCount = tracks.map { it.groupNumber }.distinct().size
        val codecSummary = if (tracks.any { it.codec == DvdaAudioCodecOption.MLP }) "MLP/LPCM" else "LPCM"
        summary.text = "${tracks.size} tracks across $groupCount group(s) · Est. $codecSummary size: ${Formatters.formatBytes(estBytes)}"

        tracks.forEach { t ->
            val row = layoutInflater.inflate(R.layout.item_media_row, container, false)
            row.findViewById<TextView>(R.id.item_title_text).text = "G${t.groupNumber}·T${t.trackNumber} ${t.title}"
            row.findViewById<TextView>(R.id.item_subtitle_text).text =
                "${t.codec.name} · ${t.sampleRateHz} Hz · ${t.bitDepth}-bit · ${t.channels}ch · ${Formatters.formatDurationShort(t.durationMs)}"
            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                app.updateProject { p -> p.copy(audioTracks = p.audioTracks.filterNot { it.id == t.id }) }
            }
            container.addView(row)
        }
    }

    private fun checkIsoCollisionAndProceed(onProceed: () -> Unit) {
        val proj = app.project.value
        if (proj.outputMode == com.example.domain.BuildOutputMode.DISC_FOLDER) {
            onProceed()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val collision = withContext(Dispatchers.IO) {
                com.example.service.DvdIsoSupport.checkIsoCollision(
                    outputDir = app.repository.outputDir,
                    projectName = proj.name,
                    safTreeUri = proj.outputFolderUri
                ) { fileName ->
                    app.storage.fileExistsInTreeUri(proj.outputFolderUri, fileName)
                }
            }
            if (!isAdded) return@launch
            if (!collision.exists) {
                onProceed()
                return@launch
            }

            val input = EditText(requireContext()).apply {
                setText(collision.suggestedRename)
                setSelectAllOnFocus(true)
                hint = getString(R.string.iso_rename_hint)
                isSingleLine = true
                val pad = (16 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
            }
            val container = FrameLayout(requireContext()).apply {
                val padH = (20 * resources.displayMetrics.density).toInt()
                setPadding(padH, 4, padH, 4)
                addView(input)
            }

            fun doReplace() {
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        collision.localFile?.delete()
                        if (collision.existsInSaf) {
                            app.storage.deleteFileInTreeUri(proj.outputFolderUri, collision.existingName)
                        }
                    }
                    if (isAdded) onProceed()
                }
            }

            fun doRename(newName: String) {
                val sanitized = newName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { collision.suggestedRename }
                app.updateProject { it.copy(name = sanitized) }
                onProceed()
            }

            fun handleTypedOrRename() {
                val raw = input.text.toString().trim()
                when {
                    raw.equals("replace", ignoreCase = true) -> doReplace()
                    raw.equals("cancel", ignoreCase = true) -> { /* Cancelled */ }
                    raw.equals("rename", ignoreCase = true) -> doRename(collision.suggestedRename)
                    raw.isNotBlank() -> {
                        val clean = raw.removeSuffix(".iso").removeSuffix(".ISO").trim()
                        doRename(if (clean.isNotBlank()) clean else collision.suggestedRename)
                    }
                    else -> doRename(collision.suggestedRename)
                }
            }

            val msg = getString(
                R.string.iso_exists_dialog_msg,
                collision.existingName,
                Formatters.formatBytes(collision.existingSizeBytes)
            )

            AlertDialog.Builder(requireContext())
                .setTitle(R.string.iso_exists_dialog_title)
                .setMessage(msg)
                .setView(container)
                .setPositiveButton(R.string.iso_action_replace) { _, _ -> doReplace() }
                .setNeutralButton(R.string.iso_action_rename) { _, _ -> handleTypedOrRename() }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }
    }
}

