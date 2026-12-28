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
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.Formatters
import com.example.domain.JobStatus
import com.example.domain.ProjectValidationResult
import com.example.domain.ValidationSeverity
import com.example.nativebridge.DvdCore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

class VideoBuildTabFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var validationJob: Job? = null
    private var pendingBuildAfterSaf: Boolean = false

    private val pickOutputFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) {
                pendingBuildAfterSaf = false
                return@registerForActivityResult
            }
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(treeUri, flags)
            }
            app.updateProject { it.copy(outputFolderUri = treeUri.toString()) }
            Toast.makeText(requireContext(), "Output folder set (SAF)", Toast.LENGTH_SHORT).show()
            if (pendingBuildAfterSaf) {
                pendingBuildAfterSaf = false
                app.startBuildJob(resumeFromCheckpoint = false)
            }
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
        val btnValidate = view.findViewById<Button>(R.id.btn_vb_validate)
        val tvStage = view.findViewById<TextView>(R.id.tv_vb_stage)
        val pb = view.findViewById<ProgressBar>(R.id.pb_vb_progress)
        val tvPct = view.findViewById<TextView>(R.id.tv_vb_pct)
        val tvElapsed = view.findViewById<TextView>(R.id.tv_vb_elapsed)
        val tvLogs = view.findViewById<TextView>(R.id.tv_vb_logs)
        val btnBuild = view.findViewById<Button>(R.id.btn_vb_build)
        val btnResume = view.findViewById<Button>(R.id.btn_vb_resume)
        val btnRetry = view.findViewById<Button>(R.id.btn_vb_retry)
        val btnCancel = view.findViewById<Button>(R.id.btn_vb_cancel)
        val tvSafFolder = view.findViewById<TextView>(R.id.tv_vb_saf_folder)
        val btnPickSaf = view.findViewById<Button>(R.id.btn_vb_pick_saf_folder)
        val btnClearSaf = view.findViewById<Button>(R.id.btn_vb_clear_saf_folder)

        fun renderValidationSummary(result: ProjectValidationResult) {
            val proj = app.project.value
            val menuLabel = if (proj.menuConfig.enabled) "ON" else "OFF (direct play)"
            val fitLabel = proj.videoDefaults.effectiveFitMode().label
            val lines = mutableListOf<String>()
            lines.add("Compliance: ${if (result.canBuild) "READY" else "BLOCKED"} · Mode: ${proj.outputMode.label} · Menu: $menuLabel · Fit: $fitLabel")
            lines.add("Est. Size: ${Formatters.formatBytes(result.estimatedBytes)} / ${Formatters.formatBytes(result.discCapacityBytes)} ${getString(R.string.capacity_estimate_disclaimer)}")
            lines.add("Errors: ${result.errors.size} · Warnings: ${result.warnings.size} · Info: ${result.infos.size}")
            result.errors.forEach { lines.add("ERROR [${it.section}]: ${it.message}") }
            result.warnings.forEach { lines.add("WARN [${it.section}]: ${it.message}") }
            result.infos.forEach { lines.add("INFO [${it.section}]: ${it.message}") }
            tvCompliance.text = lines.joinToString("\n")
        }

        fun runValidation(showToast: Boolean) {
            validationJob?.cancel()
            validationJob = viewLifecycleOwner.lifecycleScope.launch {
                val res = app.validateCurrentProject()
                renderValidationSummary(res)
                if (showToast) {
                    val msg = if (res.canBuild) {
                        "Validation passed (${res.warnings.size} warning(s))"
                    } else {
                        "Validation found ${res.errors.size} error(s)"
                    }
                    Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        fun launchSafFolderPicker() {
            val initial = app.project.value.outputFolderUri
                .takeIf { it.startsWith("content://") }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            pickOutputFolderLauncher.launch(initial)
        }

        fun hasWritableSafOutput(): Boolean {
            val uri = app.project.value.outputFolderUri
            return uri.startsWith("content://") && app.storage.hasTreeUriWritePermission(uri)
        }

        fun showNotBuiltYetDialog(artifactLabel: String) {
            val noSaf = !hasWritableSafOutput()
            val builder = AlertDialog.Builder(requireContext())
                .setTitle(R.string.output_not_built_title)
                .setMessage(
                    if (noSaf) getString(R.string.output_not_built_no_saf, artifactLabel)
                    else getString(R.string.output_not_built_with_saf, artifactLabel)
                )
            if (noSaf) {
                builder.setPositiveButton(R.string.btn_pick_saf_folder) { _, _ -> launchSafFolderPicker() }
                builder.setNegativeButton(R.string.btn_cancel, null)
            } else {
                builder.setPositiveButton(android.R.string.ok, null)
            }
            builder.show()
        }

        btnPickSaf.setOnClickListener {
            pendingBuildAfterSaf = false
            launchSafFolderPicker()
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
            Toast.makeText(requireContext(), "SAF output folder cleared", Toast.LENGTH_SHORT).show()
        }

        cbVerify.setOnCheckedChangeListener { _, checked ->
            if (app.project.value.verifyAfterBuild != checked) {
                app.updateProject { it.copy(verifyAfterBuild = checked) }
            }
        }

        btnValidate.setOnClickListener { runValidation(showToast = true) }

        btnBuild.setOnClickListener {
            if (!hasWritableSafOutput()) {
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.saf_not_set_build_title)
                    .setMessage(R.string.saf_not_set_build_message)
                    .setPositiveButton(R.string.btn_choose_saf_and_build) { _, _ ->
                        pendingBuildAfterSaf = true
                        launchSafFolderPicker()
                    }
                    .setNeutralButton(R.string.btn_build_private_staging) { _, _ ->
                        app.startBuildJob(resumeFromCheckpoint = false)
                    }
                    .setNegativeButton(R.string.btn_cancel, null)
                    .show()
            } else {
                app.startBuildJob(resumeFromCheckpoint = false)
            }
        }
        btnResume.setOnClickListener {
            app.startBuildJob(resumeFromCheckpoint = true)
        }
        btnRetry.setOnClickListener {
            app.retryLastFailedBuild()
        }
        btnCancel.setOnClickListener {
            app.cancelActiveBuild()
        }

        view.findViewById<Button>(R.id.btn_vb_export_folder).setOnClickListener {
            val folderPath = app.queueState.value.folderOutputPath.ifBlank { app.project.value.checkpoint.folderOutputPath }
            val srcDir = File(folderPath)
            if (folderPath.isBlank() || !srcDir.exists() || srcDir.listFiles().isNullOrEmpty()) {
                showNotBuiltYetDialog("disc folder (VIDEO_TS/AUDIO_TS)")
            } else {
                exportFolderLauncher.launch(null)
            }
        }
        view.findViewById<Button>(R.id.btn_vb_export_iso).setOnClickListener {
            val isoPath = app.queueState.value.isoOutputPath.ifBlank { app.project.value.checkpoint.isoOutputPath }
            val isoFile = File(isoPath)
            if (isoPath.isBlank() || !isoFile.exists() || isoFile.length() <= 0L) {
                showNotBuiltYetDialog("ISO image")
            } else {
                val safe = app.project.value.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "DVD_Image" }
                exportIsoLauncher.launch("$safe.iso")
            }
        }
        view.findViewById<Button>(R.id.btn_vb_reset).setOnClickListener {
            (requireActivity() as MainActivity).showResetProjectDialog()
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            launch {
                app.project.collect { proj ->
                    if (cbVerify.isChecked != proj.verifyAfterBuild) {
                        cbVerify.isChecked = proj.verifyAfterBuild
                    }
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

                    runValidation(showToast = false)

                    val d = proj.videoDefaults
                    val space = app.storage.checkFreeSpaceForBuild(app.repository.outputDir, proj.targetCapacityBytes())
                    val totalSec = proj.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(0.0) }
                    val maxAudioSum = proj.videoTitles.maxOfOrNull { t ->
                        if (t.audioStreams.isEmpty()) d.effectiveAudioBitrateKbps()
                        else t.audioStreams.sumOf { it.effectiveBitrateKbps() }
                    } ?: d.effectiveAudioBitrateKbps()
                    val cap = DvdCore.calculateCapacity(
                        proj.capacityPreset.coreCode,
                        proj.customCapacityBytes,
                        totalSec,
                        maxAudioSum,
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
                    btnRetry.visibility = if (!running && q.status == JobStatus.FAILED) View.VISIBLE else View.GONE
                    pb.progress = q.progressPercent
                    tvPct.text = "${q.progressPercent}% (${q.status.name})"
                    tvStage.text = q.stageLabel
                    tvElapsed.text = if (q.etaMs > 0L) {
                        "Elapsed: ${Formatters.formatDurationShort(q.elapsedMs)} · ETA: ${Formatters.formatDurationShort(q.etaMs)}"
                    } else {
                        "Elapsed: ${Formatters.formatDurationShort(q.elapsedMs)}"
                    }
                    val proj = app.project.value
                    val idlePlaceholder = when {
                        !proj.outputFolderUri.startsWith("content://") ->
                            "Nothing built yet. No SAF (content://) output folder placed yet — tap Choose Folder (SAF) above, then Build Disc."
                        !app.storage.hasTreeUriWritePermission(proj.outputFolderUri) ->
                            "Nothing built yet. SAF output folder permission lost — tap Choose Folder (SAF) again."
                        else ->
                            "Nothing built yet. Ready to export directly to SAF: ${app.storage.describeTreeUri(proj.outputFolderUri)}"
                    }
                    val logText = buildString {
                        q.errors.forEach { appendLine("ERROR: $it") }
                        q.warnings.forEach { appendLine("WARN: $it") }
                        q.logLines.takeLast(50).forEach { appendLine(it) }
                    }.trim().ifEmpty { idlePlaceholder }
                    tvLogs.text = logText
                }
            }
        }
    }
}
