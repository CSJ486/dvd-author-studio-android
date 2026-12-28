package com.example.ui.fragments

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.Formatters
import com.example.domain.JobStatus
import com.example.nativebridge.DvdCore
import kotlinx.coroutines.launch
import java.io.File

class VideoBuildTabFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container

    private val pickOutputFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) return@registerForActivityResult
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(treeUri, flags)
            }
            app.updateProject { it.copy(outputFolderUri = treeUri.toString()) }
            Toast.makeText(requireContext(), "Output folder set (SAF)", Toast.LENGTH_SHORT).show()
        }

    private val exportFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) return@registerForActivityResult
            val folderPath = app.queueState.value.folderOutputPath.ifBlank { app.project.value.checkpoint.folderOutputPath }
            val srcDir = File(folderPath)
            if (!srcDir.exists()) {
                Toast.makeText(requireContext(), "No built disc folder yet.", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val copied = app.storage.exportFolderToTreeUri(srcDir, treeUri)
            Toast.makeText(requireContext(), "Exported $copied files to selected folder", Toast.LENGTH_LONG).show()
        }

    private val exportIsoLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { destUri ->
            if (destUri == null) return@registerForActivityResult
            val isoPath = app.queueState.value.isoOutputPath.ifBlank { app.project.value.checkpoint.isoOutputPath }
            val isoFile = File(isoPath)
            if (!isoFile.exists()) {
                Toast.makeText(requireContext(), "No built ISO image yet.", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val ok = app.storage.exportFileToUri(isoFile, destUri)
            Toast.makeText(requireContext(), if (ok) "Exported ${isoFile.name}" else "ISO export failed", Toast.LENGTH_LONG).show()
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.tab_video_build, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val tvCompliance = view.findViewById<TextView>(R.id.tv_vb_compliance)
        val tvWarn = view.findViewById<TextView>(R.id.tv_vb_storage_warn)
        val cbVerify = view.findViewById<CheckBox>(R.id.cb_vb_verify)
        val tvStage = view.findViewById<TextView>(R.id.tv_vb_stage)
        val pb = view.findViewById<ProgressBar>(R.id.pb_vb_progress)
        val tvPct = view.findViewById<TextView>(R.id.tv_vb_pct)
        val tvElapsed = view.findViewById<TextView>(R.id.tv_vb_elapsed)
        val tvLogs = view.findViewById<TextView>(R.id.tv_vb_logs)
        val btnBuild = view.findViewById<Button>(R.id.btn_vb_build)
        val btnResume = view.findViewById<Button>(R.id.btn_vb_resume)
        val btnCancel = view.findViewById<Button>(R.id.btn_vb_cancel)
        val tvSafFolder = view.findViewById<TextView>(R.id.tv_vb_saf_folder)
        val btnPickSaf = view.findViewById<Button>(R.id.btn_vb_pick_saf_folder)
        val btnClearSaf = view.findViewById<Button>(R.id.btn_vb_clear_saf_folder)

        btnPickSaf.setOnClickListener {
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

        cbVerify.setOnCheckedChangeListener { _, checked ->
            app.updateProject { it.copy(verifyAfterBuild = checked) }
        }

        btnBuild.setOnClickListener {
            app.startBuildJob(resumeFromCheckpoint = false)
        }
        btnResume.setOnClickListener {
            app.startBuildJob(resumeFromCheckpoint = true)
        }
        btnCancel.setOnClickListener {
            app.cancelActiveBuild()
        }

        view.findViewById<Button>(R.id.btn_vb_export_folder).setOnClickListener {
            exportFolderLauncher.launch(null)
        }
        view.findViewById<Button>(R.id.btn_vb_export_iso).setOnClickListener {
            val safe = app.project.value.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "DVD_Image" }
            exportIsoLauncher.launch("$safe.iso")
        }
        view.findViewById<Button>(R.id.btn_vb_reset).setOnClickListener {
            (requireActivity() as MainActivity).showResetProjectDialog()
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            launch {
                app.project.collect { proj ->
                    cbVerify.isChecked = proj.verifyAfterBuild
                    if (proj.outputFolderUri.isBlank()) {
                        tvSafFolder.text = getString(R.string.saf_output_default)
                        btnClearSaf.visibility = View.GONE
                    } else {
                        val hasPerm = app.storage.hasTreeUriWritePermission(proj.outputFolderUri)
                        val label = app.storage.describeTreeUri(proj.outputFolderUri)
                        tvSafFolder.text = if (hasPerm) {
                            "SAF: $label"
                        } else {
                            "SAF: $label\n${getString(R.string.saf_output_permission_lost)}"
                        }
                        btnClearSaf.visibility = View.VISIBLE
                    }
                    val d = proj.videoDefaults
                    val first = proj.videoTitles.firstOrNull()
                    val rep = DvdCore.checkVideoCompliance(
                        tvStdCode = d.standard.code,
                        width = first?.width ?: d.standard.width,
                        height = first?.height ?: d.standard.height,
                        fps = first?.fps ?: d.standard.fps,
                        videoKbps = d.videoBitrateKbps,
                        audioCodecCode = d.audioCodecCode(),
                        audioSampleRateHz = first?.sourceAudioRateHz ?: 48000,
                        audioKbps = d.effectiveAudioBitrateKbps(),
                        audioChannels = d.audioChannelsInt(),
                        titleCount = proj.videoTitles.size,
                        audioTrackCount = first?.audioStreams?.size ?: 1,
                        subtitleTrackCount = proj.subtitles.count { it.titleId == first?.id }
                    )
                    val lines = mutableListOf<String>()
                    val menuLabel = if (proj.menuConfig.enabled) "ON" else "OFF (direct play)"
                    lines.add("Compliance: ${if (rep.valid) "READY" else "BLOCKED"} · Mode: ${proj.outputMode.label} · Menu: $menuLabel")
                    rep.errors.forEach { lines.add("ERROR: $it") }
                    rep.warnings.forEach { lines.add("Note: $it") }
                    tvCompliance.text = lines.joinToString("\n")

                    val space = app.storage.checkFreeSpaceForBuild(app.repository.outputDir, proj.targetCapacityBytes())
                    val totalSec = proj.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(0.0) }
                    val cap = DvdCore.calculateCapacity(
                        proj.capacityPreset.coreCode,
                        proj.customCapacityBytes,
                        totalSec,
                        d.effectiveAudioBitrateKbps(),
                        0,
                        0L,
                        if (d.autoFitBitrate) 0 else d.videoBitrateKbps
                    )
                    val warnList = mutableListOf<String>()
                    if (!space.hasRec) warnList.add(space.message)
                    if (app.storage.isFat32Risk(cap.estimatedBytes)) warnList.add(getString(R.string.fat32_warning))
                    tvWarn.visibility = if (warnList.isEmpty()) View.GONE else View.VISIBLE
                    tvWarn.text = warnList.joinToString("\n")
                }
            }
            launch {
                app.queueState.collect { q ->
                    val running = q.status == JobStatus.RUNNING
                    btnBuild.isEnabled = !running
                    btnCancel.isEnabled = running
                    btnResume.visibility = if (!running && q.canResume) View.VISIBLE else View.GONE
                    pb.progress = q.progressPercent
                    tvPct.text = "${q.progressPercent}% (${q.status.name})"
                    tvStage.text = q.stageLabel
                    tvElapsed.text = if (q.etaMs > 0L) {
                        "Elapsed: ${Formatters.formatDurationShort(q.elapsedMs)} · ETA: ${Formatters.formatDurationShort(q.etaMs)}"
                    } else {
                        "Elapsed: ${Formatters.formatDurationShort(q.elapsedMs)}"
                    }
                    val logText = buildString {
                        q.errors.forEach { appendLine("ERROR: $it") }
                        q.warnings.forEach { appendLine("WARN: $it") }
                        q.logLines.takeLast(40).forEach { appendLine(it) }
                    }.trim().ifEmpty { "Ready. Output dir: ${app.repository.outputDir.absolutePath}" }
                    tvLogs.text = logText
                }
            }
        }
    }
}
