package com.example.ui.fragments

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.MainActivity
import com.example.R
import com.example.domain.Formatters
import com.example.domain.ProjectMode
import com.example.domain.ValidationEngine
import com.example.nativebridge.NativeDvdEngine
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {

    private val openProjectLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        val loaded = act.container.repository.loadProjectFromUri(uri)
        if (loaded != null) {
            act.container.replaceProject(loaded)
            Toast.makeText(act, "Opened ${loaded.name}", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(act, "Invalid .dvdproject JSON file", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val projNameTv = view.findViewById<TextView>(R.id.home_project_name)
        val projSummaryTv = view.findViewById<TextView>(R.id.home_project_summary)
        val capBar = view.findViewById<ProgressBar>(R.id.home_capacity_bar)
        val capLabel = view.findViewById<TextView>(R.id.home_capacity_label)
        val queueTv = view.findViewById<TextView>(R.id.home_queue_status)
        val engineTv = view.findViewById<TextView>(R.id.home_engine_status)
        val recentContainer = view.findViewById<LinearLayout>(R.id.home_recent_container)
        val recentEmpty = view.findViewById<TextView>(R.id.home_recent_empty)

        engineTv.text = if (NativeDvdEngine.isNativeLoaded) {
            "Native C++ bridge active (${NativeDvdEngine.getPrimaryAbi()})."
        } else {
            "Mode: Kotlin Authoring / ISO-9660 & XML Spec Builder · ABI: ${NativeDvdEngine.getPrimaryAbi()} (compile C++ NDK/FFmpeg/dvdauthor/dvda-author via Android Studio or CI for full transcoding)."
        }

        view.findViewById<View>(R.id.btn_home_new).setOnClickListener { act.showNewProjectDialog() }
        view.findViewById<View>(R.id.fab_home_new).setOnClickListener { act.showNewProjectDialog() }
        view.findViewById<View>(R.id.btn_home_open).setOnClickListener {
            openProjectLauncher.launch(arrayOf("*/*"))
        }
        view.findViewById<View>(R.id.btn_home_save).setOnClickListener {
            val file = act.container.repository.saveProjectLocal(act.container.project.value)
            Toast.makeText(act, "Saved ${file.name}", Toast.LENGTH_SHORT).show()
            renderRecent(act, recentContainer, recentEmpty)
        }

        view.findViewById<View>(R.id.card_author_video).setOnClickListener {
            act.container.updateProject { it.copy(mode = ProjectMode.DVD_VIDEO) }
            act.navigateTo(MainActivity.SCREEN_VIDEO)
        }
        view.findViewById<View>(R.id.card_author_audio).setOnClickListener {
            act.container.updateProject { it.copy(mode = ProjectMode.DVD_AUDIO) }
            act.navigateTo(MainActivity.SCREEN_AUDIO)
        }
        view.findViewById<View>(R.id.card_author_hybrid).setOnClickListener {
            act.container.updateProject { it.copy(mode = ProjectMode.HYBRID) }
            act.navigateTo(MainActivity.SCREEN_MANAGER)
        }
        view.findViewById<View>(R.id.card_build_queue).setOnClickListener {
            act.navigateTo(MainActivity.SCREEN_QUEUE)
        }

        renderRecent(act, recentContainer, recentEmpty)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    act.container.project.collect { p ->
                        projNameTv.text = p.name
                        projSummaryTv.text = "${p.mode.label} · ${p.videoTitles.size} titles · ${p.audioTracks.size} audio tracks · ${p.chapters.size} chapters"
                        val est = ValidationEngine.estimateProjectBytes(p)
                        val cap = p.targetCapacityBytes().coerceAtLeast(1L)
                        val pct = ((est * 100.0) / cap).toInt().coerceIn(0, 100)
                        capBar.progress = pct
                        capLabel.text = "Estimated: ${Formatters.formatBytes(est)} / ${Formatters.formatBytes(cap)} ($pct%)"
                    }
                }
                launch {
                    act.container.queueState.collect { q ->
                        queueTv.text = "Status: ${q.status.name.lowercase().replaceFirstChar { it.uppercase() }} (${q.progressPercent}%)"
                    }
                }
            }
        }
    }

    private fun renderRecent(act: MainActivity, container: LinearLayout, empty: TextView) {
        container.removeAllViews()
        val recent = act.container.repository.listRecentProjects()
        if (recent.isEmpty()) {
            empty.visibility = View.VISIBLE
            container.visibility = View.GONE
            return
        }
        empty.visibility = View.GONE
        container.visibility = View.VISIBLE
        val inflater = LayoutInflater.from(act)
        recent.forEach { (file, proj) ->
            val row = inflater.inflate(R.layout.item_simple_divider_row, container, false)
            row.findViewById<TextView>(R.id.row_primary).text = proj.name
            row.findViewById<TextView>(R.id.row_secondary).text =
                "${proj.mode.label} · ${proj.videoTitles.size} video · ${proj.audioTracks.size} audio · ${file.name}"
            row.setOnClickListener {
                act.container.replaceProject(proj)
                Toast.makeText(act, "Loaded ${proj.name}", Toast.LENGTH_SHORT).show()
            }
            container.addView(row)
        }
    }
}
