package com.example.ui.fragments

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.BuildCheckpoint
import com.example.domain.BuildOutputMode
import com.example.domain.Formatters
import com.example.domain.JobStatus
import com.example.domain.ProjectValidationResult
import com.example.domain.ProjectValidator
import com.example.domain.ValidationSeverity
import com.example.nativebridge.DvdCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
                checkIsoCollisionAndProceed {
                    app.startBuildJob(resumeFromCheckpoint = false)
                }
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
            Toast.makeText(requireContext(), "Exporting disc folder...", Toast.LENGTH_SHORT).show()
            viewLifecycleOwner.lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    try {
                        Result.success(app.storage.exportFolderToTreeUri(srcDir, treeUri))
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
                if (!isAdded) return@launch
                res.onFailure { t ->
                    com.example.ui.UiHelpers.showErrorDialog(
                        requireContext(),
                        "Could Not Export Disc Folder",
                        com.example.service.BuildDiagnostics.formatThrowable("Export Disc Folder", t)
                    )
                }.onSuccess { copied ->
                    if (copied <= 0) {
                        com.example.ui.UiHelpers.showErrorDialog(
                            requireContext(),
                            "Disc Folder Export Failed",
                            "Cause: No files could be written to the selected SAF folder.\nFix: Verify folder write permission and available free space, then retry."
                        )
                    } else {
                        Toast.makeText(requireContext(), "Exported $copied files to selected folder", Toast.LENGTH_LONG).show()
                    }
                }
            }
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
            Toast.makeText(requireContext(), "Exporting ${isoFile.name}...", Toast.LENGTH_SHORT).show()
            viewLifecycleOwner.lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    try {
                        Result.success(app.storage.exportFileToUri(isoFile, destUri))
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
                if (!isAdded) return@launch
                res.onFailure { t ->
                    com.example.ui.UiHelpers.showErrorDialog(
                        requireContext(),
                        "Could Not Export ISO",
                        com.example.service.BuildDiagnostics.formatThrowable("Export ISO", t)
                    )
                }.onSuccess { ok ->
                    if (ok) {
                        Toast.makeText(requireContext(), "Exported ${isoFile.name}", Toast.LENGTH_LONG).show()
                    } else {
                        com.example.ui.UiHelpers.showErrorDialog(
                            requireContext(),
                            "ISO Export Failed",
                            "Cause: Could not copy ${isoFile.name} to the chosen destination.\nFix: Check free storage space (FAT32 limits files to 4 GiB) and SAF write permissions."
                        )
                    }
                }
            }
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
        val rowRecovery = view.findViewById<View>(R.id.row_vb_recovery)
        val btnResume = view.findViewById<Button>(R.id.btn_vb_resume)
        val btnRetry = view.findViewById<Button>(R.id.btn_vb_retry)
        val btnCancel = view.findViewById<Button>(R.id.btn_vb_cancel)
        val tvSafFolder = view.findViewById<TextView>(R.id.tv_vb_saf_folder)
        val btnPickSaf = view.findViewById<Button>(R.id.btn_vb_pick_saf_folder)
        val btnClearSaf = view.findViewById<Button>(R.id.btn_vb_clear_saf_folder)

        fun renderValidationSummary(result: ProjectValidationResult) {
            val proj = app.project.value
            val d = proj.videoDefaults
            val menuLabel = if (proj.menuConfig.enabled) "ON" else "OFF (direct play)"
            val fitLabel = d.effectiveFitMode().label
            val rcLabel = if (d.rateControlCode() == 1) "CBR" else if (d.twoPass) "VBR 2-Pass" else "VBR 1-Pass"
            val q = app.queueState.value
            val actualFolderPath = q.folderOutputPath.ifBlank { proj.checkpoint.folderOutputPath }
            val actualIsoPath = q.isoOutputPath.ifBlank { proj.checkpoint.isoOutputPath }
            val actualIsoSize = actualIsoPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }?.length() ?: 0L
            val actualFolderSize = actualFolderPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }?.let { app.repository.getFolderSizeBytes(it) } ?: 0L
            val lines = mutableListOf<String>()
            lines.add("Compliance: ${if (result.canBuild) "READY" else "BLOCKED"} · ${d.standard.name} ${d.aspectRatio} · ${d.resolutionProfile.widthFor(d.standard)}×${d.resolutionProfile.heightFor(d.standard)} · $rcLabel")
            lines.add("Mode: ${proj.outputMode.label} · Menu: $menuLabel · Fit: $fitLabel")
            lines.add("Estimated Size: ${Formatters.formatBytes(result.estimatedBytes)} / ${Formatters.formatBytes(result.discCapacityBytes)} ${getString(R.string.capacity_estimate_disclaimer)}")
            if (actualFolderSize > 0L || actualIsoSize > 0L) {
                val actualParts = mutableListOf<String>()
                if (actualFolderSize > 0L) actualParts.add("Folder ${Formatters.formatBytes(actualFolderSize)}")
                if (actualIsoSize > 0L) actualParts.add("ISO ${Formatters.formatBytes(actualIsoSize)}")
                lines.add("Actual Built Output: ${actualParts.joinToString(" · ")}")
            }
            lines.add("Errors: ${result.errors.size} · Warnings: ${result.warnings.size} · Info: ${result.infos.size}")
            result.errors.forEach { lines.add(com.example.service.BuildDiagnostics.formatIssueLine(it)) }
            result.warnings.forEach { lines.add(com.example.service.BuildDiagnostics.formatIssueLine(it)) }
            result.infos.forEach { lines.add(com.example.service.BuildDiagnostics.formatIssueLine(it)) }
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

        fun proceedWithSafOrBuild() {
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

        btnBuild.setOnClickListener {
            validationJob?.cancel()
            validationJob = viewLifecycleOwner.lifecycleScope.launch {
                val res = app.validateCurrentProject()
                renderValidationSummary(res)
                if (!res.canBuild) {
                    val details = com.example.service.BuildDiagnostics.formatValidationDialogMessage(res)
                    AlertDialog.Builder(requireContext())
                        .setTitle("Cannot Build Disc (${res.errors.size} Error(s))")
                        .setMessage(details)
                        .setNeutralButton("Copy Details") { _, _ ->
                            val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("DVD Validation Report", details))
                            Toast.makeText(requireContext(), "Validation details copied", Toast.LENGTH_SHORT).show()
                        }
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                } else {
                    checkIsoCollisionAndProceed {
                        proceedWithSafOrBuild()
                    }
                }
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
            val mode = app.project.value.outputMode
            val folderPath = app.queueState.value.folderOutputPath.ifBlank { app.project.value.checkpoint.folderOutputPath }
            val srcDir = File(folderPath)
            if (mode == BuildOutputMode.ISO_IMAGE && (folderPath.isBlank() || !srcDir.exists())) {
                Toast.makeText(requireContext(), "Output Mode is 'ISO Image Only' — no disc folder is kept. Export ISO instead.", Toast.LENGTH_LONG).show()
            } else if (folderPath.isBlank() || !srcDir.exists() || srcDir.listFiles().isNullOrEmpty()) {
                showNotBuiltYetDialog("disc folder (VIDEO_TS/AUDIO_TS)")
            } else {
                exportFolderLauncher.launch(null)
            }
        }
        view.findViewById<Button>(R.id.btn_vb_export_iso).setOnClickListener {
            val mode = app.project.value.outputMode
            val isoPath = app.queueState.value.isoOutputPath.ifBlank { app.project.value.checkpoint.isoOutputPath }
            val isoFile = File(isoPath)
            if (mode == BuildOutputMode.DISC_FOLDER && (isoPath.isBlank() || !isoFile.exists())) {
                Toast.makeText(requireContext(), "Output Mode is 'Disc Folder Only' — ISO creation was skipped.", Toast.LENGTH_LONG).show()
            } else if (isoPath.isBlank() || !isoFile.exists() || isoFile.length() <= 0L) {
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
            var lastProjectFingerprint: com.example.domain.DvdProject? = null
            var lastRenderedLogs = ""
            var cachedSafUri = ""
            var cachedSafHasPerm = false
            var cachedSafDesc = ""

            launch {
                app.project.collect { proj ->
                    if (cbVerify.isChecked != proj.verifyAfterBuild) {
                        cbVerify.isChecked = proj.verifyAfterBuild
                    }
                    val fingerprint = proj.copy(
                        checkpoint = BuildCheckpoint(),
                        trackedAssets = emptyList(),
                        updatedAtMs = 0L
                    )
                    if (fingerprint == lastProjectFingerprint) return@collect
                    lastProjectFingerprint = fingerprint

                    if (proj.outputFolderUri.isBlank()) {
                        cachedSafUri = ""
                        cachedSafHasPerm = false
                        cachedSafDesc = ""
                        tvSafFolder.text = getString(R.string.saf_output_default)
                        btnClearSaf.visibility = View.GONE
                    } else {
                        val (hasPerm, label) = withContext(Dispatchers.IO) {
                            app.storage.hasTreeUriWritePermission(proj.outputFolderUri) to
                                app.storage.describeTreeUri(proj.outputFolderUri)
                        }
                        cachedSafUri = proj.outputFolderUri
                        cachedSafHasPerm = hasPerm
                        cachedSafDesc = label
                        tvSafFolder.text = if (hasPerm) {
                            "SAF: $label"
                        } else {
                            "SAF: $label\n${getString(R.string.saf_output_permission_lost)}"
                        }
                        btnClearSaf.visibility = View.VISIBLE
                    }

                    runValidation(showToast = false)

                    val d = proj.videoDefaults
                    val capBytes = proj.targetCapacityBytes()
                    val space = withContext(Dispatchers.IO) {
                        app.storage.checkFreeSpaceForBuild(app.repository.outputDir, capBytes)
                    }
                    val totalSec = proj.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(0.0) }
                    val maxAudioSum = proj.videoTitles.maxOfOrNull { t ->
                        if (t.audioStreams.isEmpty()) d.effectiveAudioBitrateKbps()
                        else t.audioStreams.sumOf { it.effectiveBitrateKbps() }
                    } ?: d.effectiveAudioBitrateKbps()
                    val menuOverhead = if (proj.menuConfig.enabled && proj.menuConfig.buttons.isNotEmpty()) {
                        ProjectValidator.ESTIMATED_MENU_OVERHEAD_BYTES
                    } else 0L
                    val cap = DvdCore.calculateCapacity(
                        proj.capacityPreset.coreCode,
                        proj.customCapacityBytes,
                        totalSec,
                        maxAudioSum,
                        if (proj.subtitles.isNotEmpty()) proj.subtitles.size.coerceAtMost(32) * 16 else 0,
                        menuOverhead,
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
                    val cancelling = running && q.stageLabel.startsWith("Cancelling", ignoreCase = true)
                    btnBuild.isEnabled = !running
                    btnCancel.isEnabled = running && !cancelling
                    btnCancel.text = getString(if (cancelling) R.string.btn_cancelling else R.string.btn_cancel)
                    val showResume = !running && q.canResume
                    val showRetry = !running && q.status == JobStatus.FAILED
                    btnResume.visibility = if (showResume) View.VISIBLE else View.GONE
                    btnRetry.visibility = if (showRetry) View.VISIBLE else View.GONE
                    rowRecovery.visibility = if (showResume || showRetry) View.VISIBLE else View.GONE
                    val resumeLp = btnResume.layoutParams as? android.widget.LinearLayout.LayoutParams
                    if (resumeLp != null) {
                        val targetEnd = if (showRetry) (6 * resources.displayMetrics.density).toInt() else 0
                        if (resumeLp.marginEnd != targetEnd) {
                            resumeLp.marginEnd = targetEnd
                            btnResume.layoutParams = resumeLp
                        }
                    }
                    if (pb.progress != q.progressPercent) pb.progress = q.progressPercent
                    val pctLabel = "${q.progressPercent}% (${q.status.name})"
                    if (tvPct.text.toString() != pctLabel) tvPct.text = pctLabel
                    if (tvStage.text.toString() != q.stageLabel) tvStage.text = q.stageLabel
                    val stageColorAttr = when {
                        q.status == JobStatus.FAILED -> ContextCompat.getColor(requireContext(), R.color.md_error)
                        q.status == JobStatus.COMPLETED && q.warnings.isNotEmpty() -> ContextCompat.getColor(requireContext(), R.color.md_warning)
                        q.status == JobStatus.COMPLETED -> ContextCompat.getColor(requireContext(), R.color.md_success)
                        else -> {
                            val tv = android.util.TypedValue()
                            requireContext().theme.resolveAttribute(R.attr.appTextPrimary, tv, true)
                            tv.data
                        }
                    }
                    tvStage.setTextColor(stageColorAttr)
                    val elapsedLabel = if (q.etaMs > 0L) {
                        "Elapsed: ${Formatters.formatDurationShort(q.elapsedMs)} · ETA: ${Formatters.formatDurationShort(q.etaMs)}"
                    } else {
                        "Elapsed: ${Formatters.formatDurationShort(q.elapsedMs)}"
                    }
                    if (tvElapsed.text.toString() != elapsedLabel) tvElapsed.text = elapsedLabel

                    val rawLogText = buildString {
                        if (q.errors.isNotEmpty()) {
                            appendLine("=== ERRORS (${q.errors.size}) ===")
                            q.errors.forEach { appendLine("ERROR: $it") }
                            appendLine()
                        }
                        if (q.warnings.isNotEmpty()) {
                            appendLine("=== WARNINGS (${q.warnings.size}) ===")
                            q.warnings.forEach { appendLine("WARN: $it") }
                            appendLine()
                        }
                        if (q.logLines.isNotEmpty()) {
                            appendLine("=== TOOL LOG ===")
                            q.logLines.takeLast(50).forEach { appendLine(it) }
                        }
                    }.trim()
                    val logText = if (rawLogText.isNotEmpty()) {
                        rawLogText
                    } else {
                        when {
                            !cachedSafUri.startsWith("content://") ->
                                "Nothing built yet. No SAF (content://) output folder placed yet — tap Choose Folder (SAF) above, then Build Disc."
                            !cachedSafHasPerm ->
                                "Nothing built yet. SAF output folder permission lost — tap Choose Folder (SAF) again."
                            else ->
                                "Nothing built yet. Ready to export directly to SAF: $cachedSafDesc"
                        }
                    }
                    if (logText != lastRenderedLogs) {
                        lastRenderedLogs = logText
                        tvLogs.text = logText
                    }
                }
            }
        }
    }

    private fun checkIsoCollisionAndProceed(onProceed: () -> Unit) {
        val proj = app.project.value
        if (proj.outputMode == BuildOutputMode.DISC_FOLDER) {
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
