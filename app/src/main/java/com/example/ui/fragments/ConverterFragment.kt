package com.example.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ProgressBar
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
import com.example.domain.Formatters
import com.example.domain.JobStatus
import com.example.domain.TvStandard
import com.example.ui.UiHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ConverterFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var selectedSourceUri: String = ""
    private var selectedCachedPath: String = ""
    private var selectedFileName: String = ""
    private var selectedDurationMs: Long = 0L
    private var lastConvertedFile: File? = null

    private val presetIds = listOf(
        "dvd_mpeg2" to ".mpg",
        "mpeg2_elementary" to ".m2v",
        "ac3_48k" to ".ac3",
        "lpcm_16_48" to ".wav",
        "lpcm_24_96" to ".wav",
        "flac_lossless" to ".flac"
    )

    private val pickSourceLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            selectedSourceUri = uri.toString()
            selectedFileName = app.storage.getDisplayName(uri, "source_media")
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val (staged, probe) = withContext(Dispatchers.IO) {
                        val dir = File(app.repository.tempDir, "conv_probe").apply { mkdirs() }
                        val s = app.storage.resolveOrCopyToWorkFile(selectedSourceUri, dir, selectedFileName)
                        val p = app.toolRunner.probeMediaFile(s)
                        s to p
                    }
                    if (!isAdded) return@launch
                    selectedCachedPath = staged.absolutePath
                    selectedDurationMs = probe.durationMs
                    view?.findViewById<TextView>(R.id.tv_converter_source)?.text =
                        "$selectedFileName (${probe.width}×${probe.height} · ${Formatters.formatDurationShort(probe.durationMs)})"
                } catch (t: Throwable) {
                    if (!isAdded) return@launch
                    selectedSourceUri = ""
                    selectedCachedPath = ""
                    val msg = com.example.service.BuildDiagnostics.formatThrowable("Import", t)
                    AlertDialog.Builder(requireContext())
                        .setTitle("Could Not Open Media File")
                        .setMessage(msg)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }

    private val exportConvertedLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { destUri ->
            if (destUri == null) return@registerForActivityResult
            val out = lastConvertedFile ?: return@registerForActivityResult
            viewLifecycleOwner.lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    try {
                        Result.success(app.storage.exportFileToUri(out, destUri))
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
                if (!isAdded) return@launch
                res.onFailure { t ->
                    UiHelpers.showErrorDialog(
                        requireContext(),
                        "Could Not Export File",
                        com.example.service.BuildDiagnostics.formatThrowable("Export '${out.name}'", t)
                    )
                }.onSuccess { ok ->
                    if (ok) {
                        Toast.makeText(requireContext(), "Exported ${out.name}", Toast.LENGTH_SHORT).show()
                    } else {
                        UiHelpers.showErrorDialog(
                            requireContext(),
                            "Export Failed",
                            "Cause: Could not write ${out.name} to the chosen destination.\nFix: Check available storage space and SAF folder permissions, then retry."
                        )
                    }
                }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_converter, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val spCodec = view.findViewById<Spinner>(R.id.sp_conv_target_codec)
        val spStd = view.findViewById<Spinner>(R.id.sp_conv_standard)
        val pb = view.findViewById<ProgressBar>(R.id.pb_conv_progress)
        val tvStatus = view.findViewById<TextView>(R.id.tv_conv_status)
        val btnExport = view.findViewById<Button>(R.id.btn_conv_export)

        UiHelpers.bindSpinner(spCodec, R.array.target_codecs, 0)
        UiHelpers.bindSpinner(spStd, R.array.tv_standards, 0)

        view.findViewById<Button>(R.id.btn_converter_pick_file).setOnClickListener {
            pickSourceLauncher.launch(arrayOf("*/*"))
        }

        val btnRun = view.findViewById<Button>(R.id.btn_conv_run)
        val btnCancel = view.findViewById<Button>(R.id.btn_conv_cancel)

        btnRun.setOnClickListener {
            if (selectedSourceUri.isBlank()) {
                Toast.makeText(requireContext(), "Select a source file first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (app.toolRunner.inventory().ffmpeg == null) {
                UiHelpers.showErrorDialog(
                    requireContext(),
                    "FFmpeg Binary Missing",
                    "Cause: Required native executable (libffmpeg.so) is missing from the app package.\nFix: Reinstall the complete APK matching your device ABI."
                )
                return@setOnClickListener
            }
            val (presetId, ext) = presetIds.getOrElse(spCodec.selectedItemPosition) { "dvd_mpeg2" to ".mpg" }
            val std = if (spStd.selectedItemPosition == 1) TvStandard.PAL else TvStandard.NTSC
            val base = selectedFileName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "converted" }
            val outFile = File(app.repository.outputDir, "${base}_$presetId$ext")
            lastConvertedFile = outFile
            app.runStandaloneConvert(presetId, selectedSourceUri, outFile, std, selectedDurationMs, selectedCachedPath)
        }

        btnCancel.setOnClickListener {
            app.cancelActiveBuild()
        }

        btnExport.setOnClickListener {
            val out = lastConvertedFile
            if (out == null || !out.exists() || out.length() <= 0L) {
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.output_not_built_title)
                    .setMessage(getString(R.string.output_not_built_with_saf, "converted media file"))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            } else {
                exportConvertedLauncher.launch(out.name)
            }
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.queueState.collect { q ->
                val running = q.status == JobStatus.RUNNING
                val cancelling = running && q.stageLabel.startsWith("Cancelling", ignoreCase = true)
                btnRun.isEnabled = !running
                btnCancel.isEnabled = running && !cancelling
                btnCancel.text = getString(if (cancelling) R.string.btn_cancelling else R.string.btn_cancel)
                pb.progress = q.progressPercent
                tvStatus.text = if (q.status == JobStatus.FAILED && q.errors.isNotEmpty()) {
                    q.errors.first()
                } else {
                    q.stageLabel
                }
                btnExport.visibility = if (q.status == JobStatus.COMPLETED && lastConvertedFile?.exists() == true) {
                    View.VISIBLE
                } else View.GONE
            }
        }
    }
}
