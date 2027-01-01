package com.example.ui.fragments

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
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
import com.example.data.AssetTracker
import com.example.domain.AssetHealthStatus
import com.example.domain.AssetKind
import com.example.domain.DvdProject
import com.example.domain.Formatters
import com.example.domain.ProjectMode
import com.example.domain.TrackedAssetRecord
import com.example.nativebridge.DvdCore
import com.example.ui.UiHelpers
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DvdManagerFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container

    private var pendingLogToSave: String = ""
    private var pendingRelinkAsset: TrackedAssetRecord? = null

    private val pickSafWorkspaceLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) return@registerForActivityResult
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { requireContext().contentResolver.takePersistableUriPermission(treeUri, flags) }
            app.setSafWorkspaceDirectory(treeUri.toString(), syncOutputFolderIfBlank = true)
            val (_, msg) = app.repository.saveProjectSmart(app.project.value, app.storage)
            refreshSafProjectsAsync()
            Toast.makeText(requireContext(), "SAF workspace folder linked · $msg", Toast.LENGTH_SHORT).show()
        }

    private val relinkAssetLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val target = pendingRelinkAsset
            pendingRelinkAsset = null
            if (uri == null || target == null) return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewLifecycleOwner.lifecycleScope.launch {
                val updated = app.relinkTrackedAsset(target, uri)
                bindTrackedAssets(updated)
                Toast.makeText(requireContext(), "Relinked ${target.displayName} via SAF", Toast.LENGTH_SHORT).show()
            }
        }

    private val importJsonLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { requireContext().contentResolver.takePersistableUriPermission(uri, flags) }
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try {
                    Result.success(app.repository.loadProjectFromUri(uri))
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            if (!isAdded) return@launch
            res.onFailure { t ->
                UiHelpers.showErrorDialog(
                    requireContext(),
                    "Could Not Open Project",
                    com.example.service.BuildDiagnostics.formatThrowable("Open Project (SAF)", t)
                )
            }.onSuccess { loaded ->
                if (loaded != null) {
                    app.replaceProject(loaded)
                    app.repository.saveProjectLocal(loaded)
                    refreshLists()
                    Toast.makeText(requireContext(), "Loaded ${loaded.name} (SAF)", Toast.LENGTH_SHORT).show()
                } else {
                    UiHelpers.showErrorDialog(
                        requireContext(),
                        "Invalid Project File",
                        "Cause: The selected file is not a readable .dvdproject JSON file.\nFix: Choose a project exported by DVD Video/Audio Author and ensure storage permissions are granted."
                    )
                }
            }
        }
    }

    private val exportJsonLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { requireContext().contentResolver.takePersistableUriPermission(uri, flags) }
        val linked = app.project.value.copy(savedFilePath = uri.toString())
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try {
                    val ok = app.repository.saveProjectToUri(linked, uri)
                    if (ok) app.repository.saveProjectLocal(linked)
                    Result.success(ok)
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            if (!isAdded) return@launch
            res.onFailure { t ->
                UiHelpers.showErrorDialog(
                    requireContext(),
                    "Could Not Save Project",
                    com.example.service.BuildDiagnostics.formatThrowable("Save Project (SAF)", t)
                )
            }.onSuccess { ok ->
                if (ok) {
                    app.replaceProject(linked)
                    Toast.makeText(requireContext(), "Saved project to SAF (content://)", Toast.LENGTH_SHORT).show()
                } else {
                    UiHelpers.showErrorDialog(
                        requireContext(),
                        "SAF Save Failed",
                        "Cause: Could not write the project JSON to the selected SAF destination.\nFix: Re-grant write permission via SAF and check free storage space."
                    )
                }
            }
        }
    }

    private val saveLogSafLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val logText = pendingLogToSave
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try {
                    Result.success(app.storage.saveTextToUri(uri, logText))
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            if (!isAdded) return@launch
            res.onFailure { t ->
                UiHelpers.showErrorDialog(
                    requireContext(),
                    "Could Not Save Log",
                    com.example.service.BuildDiagnostics.formatThrowable("Save Build Log", t)
                )
            }.onSuccess { ok ->
                if (ok) {
                    Toast.makeText(requireContext(), "Saved build log (SAF)", Toast.LENGTH_SHORT).show()
                } else {
                    UiHelpers.showErrorDialog(
                        requireContext(),
                        "Log Save Failed",
                        "Cause: Could not write the build log to the selected destination.\nFix: Check free storage space and SAF write permissions."
                    )
                }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_dvd_manager, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val tvName = view.findViewById<TextView>(R.id.mgr_active_name)
        val tvMeta = view.findViewById<TextView>(R.id.mgr_active_meta)
        val tvSession = view.findViewById<TextView>(R.id.mgr_session_status)
        val pbCap = view.findViewById<ProgressBar>(R.id.mgr_capacity_bar)
        val tvCap = view.findViewById<TextView>(R.id.mgr_capacity_text)
        val etLabel = view.findViewById<EditText>(R.id.et_mgr_disc_label)
        val tvNative = view.findViewById<TextView>(R.id.mgr_native_status)
        val tvSafWorkspace = view.findViewById<TextView>(R.id.tv_mgr_saf_workspace)
        val btnPickSafDir = view.findViewById<Button>(R.id.btn_mgr_pick_saf_dir)
        val btnClearSafDir = view.findViewById<Button>(R.id.btn_mgr_clear_saf_dir)
        val btnVerifyAssets = view.findViewById<Button>(R.id.btn_mgr_verify_assets)

        val inv = app.toolRunner.inventory()
        tvNative.text = "${DvdCore.version()} (JNI=${DvdCore.isNativeLoaded})\n${inv.summaryLine()}"

        view.findViewById<Button>(R.id.btn_mgr_open_workspace).setOnClickListener {
            val cleanLabel = etLabel.text.toString().uppercase(Locale.US)
                .replace(Regex("[^A-Z0-9_]"), "_")
                .take(32)
                .ifEmpty { "DVD_DISC" }
            app.updateProject { it.copy(discLabel = cleanLabel) }
            val target = if (app.project.value.mode == ProjectMode.DVD_AUDIO) {
                MainActivity.SCREEN_AUDIO
            } else {
                MainActivity.SCREEN_VIDEO
            }
            (requireActivity() as MainActivity).navigateTo(target)
        }

        view.findViewById<Button>(R.id.btn_mgr_import_json).setOnClickListener {
            importJsonLauncher.launch(arrayOf("application/json", "*/*"))
        }

        view.findViewById<Button>(R.id.btn_mgr_export_json).setOnClickListener {
            val clean = app.project.value.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            exportJsonLauncher.launch("$clean.dvdproject")
        }

        view.findViewById<Button>(R.id.btn_mgr_duplicate).setOnClickListener {
            val cur = app.project.value
            val dup = app.repository.duplicateProject(cur, "${cur.name}_copy")
            app.replaceProject(dup)
            refreshLists()
            Toast.makeText(requireContext(), "Duplicated as ${dup.name}", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btn_mgr_reset).setOnClickListener {
            (requireActivity() as MainActivity).showResetProjectDialog {
                refreshLists()
            }
        }

        btnPickSafDir.setOnClickListener {
            val initial = app.session.value.safWorkspaceDirUri
                .ifBlank { app.project.value.safWorkspaceDirUri }
                .takeIf { it.startsWith("content://") }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            pickSafWorkspaceLauncher.launch(initial)
        }

        btnClearSafDir.setOnClickListener {
            val old = app.session.value.safWorkspaceDirUri
            if (old.startsWith("content://")) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching {
                    requireContext().contentResolver.releasePersistableUriPermission(Uri.parse(old), flags)
                }
            }
            app.setSafWorkspaceDirectory("", syncOutputFolderIfBlank = false)
            refreshSafProjectsAsync()
            Toast.makeText(requireContext(), "Cleared SAF project directory", Toast.LENGTH_SHORT).show()
        }

        btnVerifyAssets.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val summary = app.verifyProjectAssets()
                bindTrackedAssets(app.project.value)
                Toast.makeText(
                    requireContext(),
                    "Verified ${summary.totalCount} asset(s): ${summary.readyCount} ready, ${summary.missingCount} missing",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        view.findViewById<FloatingActionButton>(R.id.fab_new_project).setOnClickListener {
            (requireActivity() as MainActivity).showNewProjectDialog()
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            launch {
                app.verifyProjectAssets()
            }
            launch {
                app.project.collect { proj ->
                    bindActiveProject(proj, tvName, tvMeta, tvSession, pbCap, tvCap, etLabel)
                    bindSafWorkspace(proj, tvSafWorkspace, btnClearSafDir)
                    bindTrackedAssets(proj)
                    refreshLists()
                }
            }
            launch {
                app.session.collect { sess ->
                    bindSessionLine(app.project.value, sess.lastSavedTimestampMs, sess.lastVideoTabIndex, tvSession)
                    bindSafWorkspace(app.project.value, tvSafWorkspace, btnClearSafDir)
                }
            }
        }
    }

    private fun bindActiveProject(
        proj: DvdProject,
        tvName: TextView,
        tvMeta: TextView,
        tvSession: TextView,
        pbCap: ProgressBar,
        tvCap: TextView,
        etLabel: EditText
    ) {
        tvName.text = proj.name
        val safTags = buildList {
            if (proj.safWorkspaceDirUri.startsWith("content://")) add("Workspace: SAF")
            if (proj.savedFilePath.startsWith("content://")) add("Project: SAF")
            if (proj.outputFolderUri.startsWith("content://")) add("Output: SAF")
        }
        val safSuffix = if (safTags.isEmpty()) "" else "\n${safTags.joinToString(" · ")}"
        tvMeta.text = "${proj.mode.label} · ${proj.videoTitles.size} titles · ${proj.audioTracks.size} audio tracks · ${proj.capacityPreset.label}$safSuffix"
        if (etLabel.text.toString() != proj.discLabel && !etLabel.hasFocus()) {
            etLabel.setText(proj.discLabel)
        }
        bindSessionLine(proj, app.session.value.lastSavedTimestampMs, app.session.value.lastVideoTabIndex, tvSession)

        val totalVideoSec = proj.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(0.0) }
        val audioBytes = proj.audioTracks.sumOf { track ->
            val bps = track.sampleRateHz.toLong() * (track.bitDepth / 8) * track.channels
            (bps * (track.durationMs / 1000.0)).toLong()
        }
        val cap = DvdCore.calculateCapacity(
            proj.capacityPreset.coreCode,
            proj.customCapacityBytes,
            totalVideoSec,
            proj.videoDefaults.effectiveAudioBitrateKbps(),
            if (proj.subtitles.isNotEmpty()) 32 else 0,
            audioBytes,
            if (proj.videoDefaults.autoFitBitrate) 0 else proj.videoDefaults.videoBitrateKbps
        )
        val pct = (cap.fillRatio * 100.0).toInt().coerceIn(0, 100)
        pbCap.progress = pct
        tvCap.text = "Est: ${Formatters.formatBytes(cap.estimatedBytes)} / ${Formatters.formatBytes(cap.discBytes)} ($pct%) · Auto video: ${cap.recommendedVideoKbps} kbps"
    }

    private fun bindSessionLine(proj: DvdProject, lastSavedMs: Long, lastVideoTab: Int, tvSession: TextView) {
        val ts = if (lastSavedMs > 0L) lastSavedMs else proj.updatedAtMs
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ts))
        val checkpointNote = if (proj.checkpoint.completedSteps.isNotEmpty()) {
            "${proj.checkpoint.completedSteps.size} checkpoint step(s)"
        } else {
            "clean session"
        }
        val tabNames = listOf("Titles", "Menu", "Settings", "Build")
        val tabLabel = tabNames.getOrElse(lastVideoTab) { "Titles" }
        tvSession.text = "Session persisted · Saved $timeFmt · Studio tab: $tabLabel · $checkpointNote"
    }

    private fun bindSafWorkspace(proj: DvdProject, tvSafWorkspace: TextView, btnClearSafDir: Button) {
        val activeUri = proj.safWorkspaceDirUri.ifBlank { app.session.value.safWorkspaceDirUri }
        if (activeUri.isBlank()) {
            tvSafWorkspace.text = getString(R.string.saf_workspace_default)
            btnClearSafDir.visibility = View.GONE
        } else {
            val hasPerm = app.storage.hasTreeUriWritePermission(activeUri)
            val label = app.storage.describeTreeUri(activeUri)
            tvSafWorkspace.text = if (hasPerm) {
                "SAF Workspace: $label\nProjects and disc outputs sync automatically with this folder."
            } else {
                "SAF Workspace: $label\n${getString(R.string.saf_output_permission_lost)}"
            }
            btnClearSafDir.visibility = View.VISIBLE
        }
    }

    private fun bindTrackedAssets(proj: DvdProject) {
        val root = view ?: return
        val summaryTv = root.findViewById<TextView>(R.id.tv_mgr_assets_summary)
        val container = root.findViewById<LinearLayout>(R.id.mgr_assets_list)
        val emptyTv = root.findViewById<TextView>(R.id.mgr_assets_empty)

        val assets = proj.trackedAssets.ifEmpty { AssetTracker.syncTrackedAssets(proj) }
        val summary = AssetTracker.summarize(assets)

        if (summary.totalCount == 0) {
            summaryTv.text = "0 tracked assets"
            container.removeAllViews()
            emptyTv.visibility = View.VISIBLE
            return
        }

        emptyTv.visibility = View.GONE
        summaryTv.text = "${summary.totalCount} tracked · ${summary.readyCount} ready · ${summary.missingCount} missing · ${Formatters.formatBytes(summary.totalTrackedBytes)}"
        container.removeAllViews()

        assets.forEach { asset ->
            val row = layoutInflater.inflate(R.layout.item_project_card, container, false)
            val titleTv = row.findViewById<TextView>(R.id.proj_item_name)
            val subTv = row.findViewById<TextView>(R.id.proj_item_sub)
            val relinkBtn = row.findViewById<Button>(R.id.btn_proj_rename)
            val delBtn = row.findViewById<ImageButton>(R.id.btn_proj_delete)

            titleTv.text = "${asset.kind.label}: ${asset.displayName}"
            val sizeText = if (asset.sizeBytes > 0L) "${Formatters.formatBytes(asset.sizeBytes)} · " else ""
            subTv.text = "$sizeText${asset.status.label}\n${asset.sourceUri}"
            val statusColor = when (asset.status) {
                AssetHealthStatus.MISSING -> R.color.md_error
                AssetHealthStatus.CACHED_ONLY -> R.color.md_warning
                else -> R.color.md_success
            }
            subTv.setTextColor(ContextCompat.getColor(requireContext(), statusColor))

            relinkBtn.text = getString(R.string.btn_relink_asset)
            relinkBtn.visibility = if (asset.status == AssetHealthStatus.MISSING || asset.status == AssetHealthStatus.CACHED_ONLY) {
                View.VISIBLE
            } else {
                View.GONE
            }
            relinkBtn.setOnClickListener {
                pendingRelinkAsset = asset
                val mime = when (asset.kind) {
                    AssetKind.VIDEO -> arrayOf("video/*", "*/*")
                    AssetKind.AUDIO, AssetKind.MENU_AUDIO, AssetKind.SLIDESHOW_AUDIO -> arrayOf("audio/*", "*/*")
                    AssetKind.MENU_IMAGE, AssetKind.SLIDESHOW_IMAGE -> arrayOf("image/*")
                    AssetKind.SUBTITLE -> arrayOf("text/*", "application/*", "*/*")
                    AssetKind.FONT -> arrayOf("*/*")
                }
                relinkAssetLauncher.launch(mime)
            }
            delBtn.visibility = View.GONE
            container.addView(row)
        }
    }

    private fun refreshLists() {
        val root = view ?: return
        val projList = root.findViewById<LinearLayout>(R.id.mgr_projects_list)
        val emptyTxt = root.findViewById<TextView>(R.id.mgr_projects_empty)
        val histList = root.findViewById<LinearLayout>(R.id.mgr_history_list)

        val recent = app.repository.listRecentProjects()
        renderProjectList(projList, emptyTxt, recent, emptySafList = emptyList())
        refreshSafProjectsAsync()

        histList.removeAllViews()
        val history = app.repository.getBuildHistory()
        if (history.isEmpty()) {
            val tv = TextView(requireContext()).apply {
                text = "No completed builds recorded yet."
                setPadding(16, 16, 16, 16)
            }
            histList.addView(tv)
        } else {
            history.take(8).forEach { h ->
                val row = layoutInflater.inflate(R.layout.item_media_row, histList, false)
                row.findViewById<TextView>(R.id.item_title_text).text = "${h.projectName} · ${h.outputType}"
                row.findViewById<TextView>(R.id.item_subtitle_text).text =
                    "${Formatters.formatBytes(h.sizeBytes)} · ${h.note}\n${h.outputPath}"
                row.findViewById<ImageButton>(R.id.item_btn_delete).visibility = View.GONE
                row.setOnClickListener {
                    if (h.logExcerpt.isNotBlank()) {
                        AlertDialog.Builder(requireContext())
                            .setTitle("Build Log: ${h.projectName}")
                            .setMessage(h.logExcerpt)
                            .setPositiveButton("Share Log") { _, _ ->
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "DVD Build Log - ${h.projectName}")
                                    putExtra(Intent.EXTRA_TEXT, h.logExcerpt)
                                }
                                startActivity(Intent.createChooser(send, "Share build log"))
                            }
                            .setNeutralButton(R.string.btn_save_log_saf) { _, _ ->
                                pendingLogToSave = h.logExcerpt
                                val safe = h.projectName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "dvd" }
                                saveLogSafLauncher.launch("${safe}_build_log.txt")
                            }
                            .setNegativeButton(R.string.btn_cancel, null)
                            .show()
                    }
                }
                histList.addView(row)
            }
        }
    }

    private fun refreshSafProjectsAsync() {
        val root = view ?: return
        val projList = root.findViewById<LinearLayout>(R.id.mgr_projects_list)
        val emptyTxt = root.findViewById<TextView>(R.id.mgr_projects_empty)
        val workspaceUri = app.repository.getSafWorkspaceDirUri()
        if (!workspaceUri.startsWith("content://")) return

        viewLifecycleOwner.lifecycleScope.launch {
            val (localProjects, safProjects) = withContext(Dispatchers.IO) {
                app.repository.listRecentProjects() to app.repository.listSafProjects(app.storage)
            }
            if (!isAdded) return@launch
            renderProjectList(projList, emptyTxt, localProjects, safProjects)
        }
    }

    private fun renderProjectList(
        projList: LinearLayout,
        emptyTxt: TextView,
        localProjects: List<Pair<File, DvdProject>>,
        emptySafList: List<Pair<Uri, DvdProject>>
    ) {
        projList.removeAllViews()
        emptyTxt.visibility = if (localProjects.isEmpty() && emptySafList.isEmpty()) View.VISIBLE else View.GONE

        emptySafList.forEach { (uri, proj) ->
            val row = layoutInflater.inflate(R.layout.item_project_card, projList, false)
            row.findViewById<TextView>(R.id.proj_item_name).text = "[SAF] ${proj.name}"
            row.findViewById<TextView>(R.id.proj_item_sub).text =
                "${proj.mode.label} · ${proj.videoTitles.size} titles · ${proj.audioTracks.size} tracks"

            row.setOnClickListener {
                app.replaceProject(proj)
                Toast.makeText(requireContext(), "Opened SAF project ${proj.name}", Toast.LENGTH_SHORT).show()
            }
            row.findViewById<Button>(R.id.btn_proj_rename).visibility = View.GONE
            row.findViewById<ImageButton>(R.id.btn_proj_delete).setOnClickListener {
                app.storage.deleteDocumentUri(uri)
                refreshSafProjectsAsync()
                Toast.makeText(requireContext(), "Deleted SAF project ${proj.name}", Toast.LENGTH_SHORT).show()
            }
            projList.addView(row)
        }

        localProjects.forEach { (file, proj) ->
            val row = layoutInflater.inflate(R.layout.item_project_card, projList, false)
            row.findViewById<TextView>(R.id.proj_item_name).text = proj.name
            row.findViewById<TextView>(R.id.proj_item_sub).text =
                "[Local] ${proj.mode.label} · ${proj.videoTitles.size} titles · ${proj.audioTracks.size} tracks"

            row.setOnClickListener {
                app.replaceProject(proj)
                Toast.makeText(requireContext(), "Opened ${proj.name}", Toast.LENGTH_SHORT).show()
            }
            row.findViewById<Button>(R.id.btn_proj_rename).setOnClickListener {
                promptRenameProject(file, proj)
            }
            row.findViewById<ImageButton>(R.id.btn_proj_delete).setOnClickListener {
                app.repository.deleteProjectFile(file)
                refreshLists()
                Toast.makeText(requireContext(), "Deleted ${file.name}", Toast.LENGTH_SHORT).show()
            }
            projList.addView(row)
        }
    }

    private fun promptRenameProject(oldFile: File, proj: DvdProject) {
        val input = EditText(requireContext()).apply { setText(proj.name) }
        AlertDialog.Builder(requireContext())
            .setTitle("Rename Project")
            .setView(input)
            .setPositiveButton("Rename") { _, _ ->
                val nextName = input.text.toString().trim().ifEmpty { proj.name }
                app.repository.deleteProjectFile(oldFile)
                val renamed = proj.copy(name = nextName)
                val saved = app.repository.saveProjectLocal(renamed, nextName)
                if (app.project.value.id == proj.id) {
                    app.replaceProject(renamed.copy(savedFilePath = saved.absolutePath))
                }
                refreshLists()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }
}

