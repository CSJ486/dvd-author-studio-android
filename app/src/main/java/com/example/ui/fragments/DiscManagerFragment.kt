package com.example.ui.fragments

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
import com.example.domain.DiscCapacityPreset
import com.example.domain.Formatters
import com.example.domain.ProjectMode
import com.example.domain.ValidationEngine
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch

class DiscManagerFragment : Fragment() {

    private val saveProjectSafLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        val ok = act.container.repository.saveProjectToUri(act.container.project.value, uri)
        Toast.makeText(act, if (ok) "Exported .dvdproject JSON" else "Failed to export project", Toast.LENGTH_SHORT).show()
    }

    private val openProjectSafLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        val loaded = act.container.repository.loadProjectFromUri(uri)
        if (loaded != null) {
            act.container.replaceProject(loaded)
            Toast.makeText(act, "Opened ${loaded.name}", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(act, "Invalid .dvdproject JSON", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_disc_manager, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val etName = view.findViewById<EditText>(R.id.et_mgr_name)
        val etLabel = view.findViewById<EditText>(R.id.et_mgr_label)
        val spMode = view.findViewById<Spinner>(R.id.sp_mgr_mode)
        val spCap = view.findViewById<Spinner>(R.id.sp_mgr_capacity)
        val capBar = view.findViewById<ProgressBar>(R.id.mgr_capacity_bar)
        val tvCap = view.findViewById<TextView>(R.id.tv_mgr_capacity_info)
        val tvSpace = view.findViewById<TextView>(R.id.tv_mgr_space_info)
        val tvTree = view.findViewById<TextView>(R.id.tv_mgr_tree)
        val tvReport = view.findViewById<TextView>(R.id.tv_mgr_validation_report)

        val initProj = act.container.project.value
        etName.setText(initProj.name)
        etLabel.setText(initProj.discLabel)
        UiHelpers.bindSpinner(spMode, R.array.project_modes, initProj.mode.ordinal)
        UiHelpers.bindSpinner(spCap, R.array.disc_capacities, initProj.capacityPreset.ordinal)

        fun persistFields() {
            val mode = ProjectMode.values().getOrElse(spMode.selectedItemPosition) { ProjectMode.DVD_VIDEO }
            val cap = DiscCapacityPreset.values().getOrElse(spCap.selectedItemPosition) { DiscCapacityPreset.DVD_5 }
            act.container.updateProject {
                it.copy(
                    name = etName.text.toString().trim().ifEmpty { "MyDVDProject" },
                    discLabel = etLabel.text.toString().trim().uppercase().ifEmpty { "DVD_AUTHOR" }.take(32),
                    mode = mode,
                    capacityPreset = cap
                )
            }
        }

        view.findViewById<View>(R.id.btn_mgr_save).setOnClickListener {
            persistFields()
            val f = act.container.repository.saveProjectLocal(act.container.project.value)
            Toast.makeText(act, "Saved ${f.name}", Toast.LENGTH_SHORT).show()
        }
        view.findViewById<View>(R.id.btn_mgr_save_as_saf).setOnClickListener {
            persistFields()
            saveProjectSafLauncher.launch("${act.container.project.value.name}.dvdproject")
        }
        view.findViewById<View>(R.id.btn_mgr_open_saf).setOnClickListener {
            openProjectSafLauncher.launch(arrayOf("*/*"))
        }
        view.findViewById<View>(R.id.btn_mgr_validate).setOnClickListener {
            persistFields()
            val issues = ValidationEngine.validateProject(act.container.project.value)
            tvReport.text = issues.joinToString("\n") { "[${it.severity}] ${it.section}: ${it.message}" }
        }
        view.findViewById<View>(R.id.btn_mgr_build_folders).setOnClickListener {
            persistFields()
            act.container.startBuildFoldersJob()
            act.navigateTo(MainActivity.SCREEN_QUEUE)
        }
        view.findViewById<View>(R.id.btn_mgr_build_iso).setOnClickListener {
            persistFields()
            act.container.startIsoBuildJob()
            act.navigateTo(MainActivity.SCREEN_QUEUE)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                act.container.project.collect { p ->
                    val est = ValidationEngine.estimateProjectBytes(p)
                    val cap = p.targetCapacityBytes().coerceAtLeast(1L)
                    val pct = ((est * 100.0) / cap).toInt().coerceIn(0, 100)
                    capBar.progress = pct
                    tvCap.text = "Estimated: ${Formatters.formatBytes(est)} / ${Formatters.formatBytes(cap)} ($pct%)"
                    val avail = act.container.repository.getAvailableBytes()
                    tvSpace.text = "Device free space: ${Formatters.formatBytes(avail)}"
                    tvTree.text = buildString {
                        appendLine("/${p.discLabel}/")
                        if (p.mode != ProjectMode.DVD_AUDIO) {
                            appendLine(" ├── VIDEO_TS/  (${p.videoTitles.size} titles, ${p.chapters.size} chapters, ${p.subtitles.size} subs)")
                            appendLine(" │    ├── dvdauthor.xml")
                            appendLine(" │    └── VIDEO_TS.IFO / BUP / VTS_01_x.VOB (via NDK)")
                        }
                        if (p.mode != ProjectMode.DVD_VIDEO) {
                            appendLine(" ├── AUDIO_TS/  (${p.audioTracks.size} tracks)")
                            appendLine(" │    └── ATS_01_0.IFO / AOB (via dvda-author NDK)")
                        }
                        appendLine(" └── ${p.name}.dvdproject")
                    }
                }
            }
        }
    }
}
