package com.example.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.MainActivity
import com.example.R
import com.example.domain.Formatters
import kotlinx.coroutines.launch

class BuildQueueFragment : Fragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_build_queue, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val tvTask = view.findViewById<TextView>(R.id.tv_queue_task)
        val tvStage = view.findViewById<TextView>(R.id.tv_queue_stage)
        val tvFile = view.findViewById<TextView>(R.id.tv_queue_file)
        val pb = view.findViewById<ProgressBar>(R.id.pb_queue_progress)
        val tvPct = view.findViewById<TextView>(R.id.tv_queue_pct)
        val tvElapsed = view.findViewById<TextView>(R.id.tv_queue_elapsed)
        val tvOut = view.findViewById<TextView>(R.id.tv_queue_output_path)
        val tvLogs = view.findViewById<TextView>(R.id.tv_queue_logs)
        val historyContainer = view.findViewById<LinearLayout>(R.id.queue_history_container)

        view.findViewById<View>(R.id.btn_queue_start_folders).setOnClickListener {
            act.container.startBuildFoldersJob()
        }
        view.findViewById<View>(R.id.btn_queue_start_iso).setOnClickListener {
            act.container.startIsoBuildJob()
        }
        view.findViewById<View>(R.id.btn_queue_cancel).setOnClickListener {
            act.container.cancelActiveBuild()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                act.container.queueState.collect { q ->
                    tvTask.text = "${q.taskName} [${q.status.name}]"
                    tvStage.text = q.stageLabel
                    tvFile.text = "File: ${q.currentFile}"
                    pb.progress = q.progressPercent.coerceIn(0, 100)
                    tvPct.text = "${q.progressPercent}%"
                    tvElapsed.text = "Elapsed: ${Formatters.formatDurationShort(q.elapsedMs)}"
                    tvOut.text = if (q.outputPath.isNotBlank()) "Output: ${q.outputPath}" else ""
                    val logLines = q.errors.map { "ERROR: $it" } + q.warnings.map { "INFO/WARN: $it" }
                    tvLogs.text = if (logLines.isEmpty()) "No warnings or errors." else logLines.joinToString("\n")
                    renderHistory(act, historyContainer)
                }
            }
        }
    }

    private fun renderHistory(act: MainActivity, container: LinearLayout) {
        container.removeAllViews()
        val history = act.container.repository.getBuildHistory()
        if (history.isEmpty()) {
            val tv = TextView(act).apply {
                text = "No completed builds yet."
                setPadding(32, 24, 32, 24)
            }
            container.addView(tv)
            return
        }
        val inflater = LayoutInflater.from(act)
        history.forEach { item ->
            val row = inflater.inflate(R.layout.item_simple_divider_row, container, false)
            row.findViewById<TextView>(R.id.row_primary).text =
                "${item.projectName} · ${item.outputType} (${if (item.success) "OK" else "WARN"})"
            row.findViewById<TextView>(R.id.row_secondary).text =
                "${Formatters.formatBytes(item.sizeBytes)} · ${item.note}"
            container.addView(row)
        }
    }
}
