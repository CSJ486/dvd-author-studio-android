package com.example.ui.fragments

import android.app.AlertDialog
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
import com.example.domain.ChapterEntry
import com.example.domain.Formatters
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch

class ChaptersFragment : Fragment() {

    private val importChaptersLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        val raw = act.container.repository.readTextFromUri(uri) ?: return@registerForActivityResult
        val targetTitle = act.container.project.value.videoTitles.firstOrNull()
        if (targetTitle == null) {
            Toast.makeText(act, "Add a DVD-Video title first.", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val imported = mutableListOf<ChapterEntry>()
        raw.lines().forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEachIndexed
            val parts = trimmed.split(" ", "\t", ",").filter { it.isNotBlank() }
            val ts = Formatters.parseTimestamp(parts.first()) ?: return@forEachIndexed
            val name = parts.drop(1).joinToString(" ").ifBlank { "Chapter ${idx + 1}" }
            imported.add(ChapterEntry(titleId = targetTitle.id, name = name, timestampMs = ts))
        }
        if (imported.isNotEmpty()) {
            act.container.updateProject { p -> p.copy(chapters = p.chapters + imported) }
            Toast.makeText(act, "Imported ${imported.size} chapter(s)", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(act, "No valid HH:MM:SS.mmm timestamps found.", Toast.LENGTH_LONG).show()
        }
    }

    private val exportChaptersLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        val text = act.container.project.value.chapters.sortedBy { it.timestampMs }
            .joinToString("\n") { "${Formatters.formatTimestamp(it.timestampMs)} ${it.name}" }
        runCatching {
            act.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            Toast.makeText(act, "Exported chapters list", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(act, "Export failed: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_chapters, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val spTitle = view.findViewById<Spinner>(R.id.sp_chapter_title)
        val etName = view.findViewById<EditText>(R.id.et_chapter_name)
        val etTime = view.findViewById<EditText>(R.id.et_chapter_time)
        val container = view.findViewById<LinearLayout>(R.id.chapters_container)
        val empty = view.findViewById<TextView>(R.id.chapters_empty)

        view.findViewById<View>(R.id.btn_add_chapter).setOnClickListener {
            val titles = act.container.project.value.videoTitles
            val selectedTitle = titles.getOrNull(spTitle.selectedItemPosition)
            if (selectedTitle == null) {
                Toast.makeText(act, "Add a video title in DVD-Video first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val ts = Formatters.parseTimestamp(etTime.text.toString())
            if (ts == null) {
                Toast.makeText(act, "Use format HH:MM:SS.mmm (e.g. 00:05:00.000)", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val count = act.container.project.value.chapters.count { it.titleId == selectedTitle.id } + 1
            val name = etName.text.toString().trim().ifEmpty { "Chapter $count" }
            act.container.updateProject { p ->
                p.copy(chapters = (p.chapters + ChapterEntry(titleId = selectedTitle.id, name = name, timestampMs = ts)).sortedBy { it.timestampMs })
            }
            etName.setText("")
            Toast.makeText(act, "Added $name @ ${Formatters.formatTimestamp(ts)}", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<View>(R.id.btn_auto_chapters).setOnClickListener {
            val titles = act.container.project.value.videoTitles
            val selectedTitle = titles.getOrNull(spTitle.selectedItemPosition)
            if (selectedTitle == null) {
                Toast.makeText(act, "Add a video title first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val intervals = arrayOf("Every 2 minutes", "Every 5 minutes", "Every 10 minutes")
            val msChoices = longArrayOf(120_000L, 300_000L, 600_000L)
            AlertDialog.Builder(act)
                .setTitle("Auto-Create Chapters")
                .setItems(intervals) { _, which ->
                    val step = msChoices[which]
                    val maxDur = if (selectedTitle.durationMs > step) selectedTitle.durationMs else step * 4
                    val generated = mutableListOf<ChapterEntry>()
                    var cur = 0L
                    var idx = 1
                    while (cur < maxDur) {
                        generated.add(ChapterEntry(titleId = selectedTitle.id, name = "Chapter $idx", timestampMs = cur))
                        cur += step
                        idx++
                    }
                    act.container.updateProject { p ->
                        p.copy(chapters = p.chapters.filterNot { it.titleId == selectedTitle.id } + generated)
                    }
                    Toast.makeText(act, "Generated ${generated.size} chapters", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        view.findViewById<View>(R.id.btn_import_chapters).setOnClickListener {
            importChaptersLauncher.launch(arrayOf("text/*", "*/*"))
        }
        view.findViewById<View>(R.id.btn_export_chapters).setOnClickListener {
            exportChaptersLauncher.launch("chapters.txt")
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                act.container.project.collect { proj ->
                    val titleLabels = if (proj.videoTitles.isEmpty()) listOf("(No video titles)")
                    else proj.videoTitles.map { "Title ${it.titleNumber}: ${it.titleName}" }
                    UiHelpers.bindStringListSpinner(spTitle, titleLabels, spTitle.selectedItemPosition.coerceIn(0, titleLabels.lastIndex))

                    container.removeAllViews()
                    if (proj.chapters.isEmpty()) {
                        empty.visibility = View.VISIBLE
                    } else {
                        empty.visibility = View.GONE
                        val inflater = LayoutInflater.from(act)
                        proj.chapters.sortedBy { it.timestampMs }.forEach { ch ->
                            val row = inflater.inflate(R.layout.item_media_row, container, false)
                            val tLabel = proj.videoTitles.firstOrNull { it.id == ch.titleId }?.let { "T${it.titleNumber}" } ?: "?"
                            row.findViewById<TextView>(R.id.item_title_text).text = "[$tLabel] ${ch.name}"
                            row.findViewById<TextView>(R.id.item_subtitle_text).text = Formatters.formatTimestamp(ch.timestampMs)
                            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                                act.container.updateProject { p -> p.copy(chapters = p.chapters.filterNot { it.id == ch.id }) }
                            }
                            row.setOnClickListener {
                                val input = EditText(act).apply { setText(ch.name) }
                                AlertDialog.Builder(act)
                                    .setTitle("Rename Chapter")
                                    .setView(input)
                                    .setPositiveButton("Save") { _, _ ->
                                        val newName = input.text.toString().trim().ifEmpty { ch.name }
                                        act.container.updateProject { p ->
                                            p.copy(chapters = p.chapters.map { if (it.id == ch.id) it.copy(name = newName) else it })
                                        }
                                    }
                                    .setNegativeButton(R.string.btn_cancel, null)
                                    .show()
                            }
                            container.addView(row)
                        }
                    }
                }
            }
        }
    }
}
