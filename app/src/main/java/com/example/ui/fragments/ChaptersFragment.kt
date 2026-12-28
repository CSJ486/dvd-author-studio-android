package com.example.ui.fragments

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.MainActivity
import com.example.R
import com.example.domain.ChapterEntry
import com.example.domain.Formatters
import com.example.domain.VideoTitle
import com.example.nativebridge.DvdCore
import com.example.ui.UiHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ChaptersFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var selectedTitleId: String? = null
    private lateinit var thumbAdapter: ThumbAdapter

    private val importChaptersLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val tid = selectedTitleId ?: return@registerForActivityResult
            val text = app.repository.readTextFromUri(uri).orEmpty()
            val parsed = text.lines()
                .mapNotNull { line -> Formatters.parseTimestamp(line.substringBefore(',').trim()) }
                .distinct()
                .sorted()
                .take(99)
                .mapIndexed { idx, ms -> ChapterEntry(titleId = tid, name = "Chapter ${idx + 1}", timestampMs = ms) }
            if (parsed.isEmpty()) {
                Toast.makeText(requireContext(), "No HH:MM:SS timestamps found", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            app.updateProject { p ->
                p.copy(chapters = p.chapters.filterNot { it.titleId == tid } + parsed)
            }
            Toast.makeText(requireContext(), "Imported ${parsed.size} chapters", Toast.LENGTH_SHORT).show()
        }

    private val exportChaptersLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val tid = selectedTitleId ?: return@registerForActivityResult
            val lines = app.project.value.chapters.filter { it.titleId == tid }
                .sortedBy { it.timestampMs }
                .joinToString("\n") { "${DvdCore.formatChapterTimestamp(it.timestampMs)},${it.name}" }
            runCatching {
                requireContext().contentResolver.openOutputStream(uri)?.use { it.write(lines.toByteArray()) }
            }
            Toast.makeText(requireContext(), "Exported chapters", Toast.LENGTH_SHORT).show()
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_chapters, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val spTitle = view.findViewById<Spinner>(R.id.sp_chapter_title)
        val rvThumbs = view.findViewById<RecyclerView>(R.id.rv_chapter_thumbs)
        val etName = view.findViewById<EditText>(R.id.et_chapter_name)
        val etTime = view.findViewById<EditText>(R.id.et_chapter_time)

        thumbAdapter = ThumbAdapter { ms ->
            etTime.setText(DvdCore.formatChapterTimestamp(ms))
        }
        rvThumbs.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        rvThumbs.adapter = thumbAdapter

        spTitle.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val title = app.project.value.videoTitles.getOrNull(pos)
                selectedTitleId = title?.id
                renderChaptersList(view)
                if (title != null) loadThumbnailFilmstrip(title)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        view.findViewById<Button>(R.id.btn_add_chapter).setOnClickListener {
            val tid = selectedTitleId ?: run {
                Toast.makeText(requireContext(), "Add a video title first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val ms = Formatters.parseTimestamp(etTime.text.toString()) ?: run {
                Toast.makeText(requireContext(), "Use HH:MM:SS.mmm timestamp format", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val currentForTitle = app.project.value.chapters.count { it.titleId == tid }
            if (currentForTitle >= 99) {
                Toast.makeText(requireContext(), "Maximum 99 chapters per title reached.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val label = etName.text.toString().trim().ifEmpty { "Chapter ${currentForTitle + 1}" }
            app.updateProject { p ->
                p.copy(chapters = p.chapters + ChapterEntry(titleId = tid, name = label, timestampMs = ms))
            }
        }

        view.findViewById<Button>(R.id.btn_auto_chapters).setOnClickListener {
            val title = app.project.value.videoTitles.firstOrNull { it.id == selectedTitleId } ?: return@setOnClickListener
            val intervals = arrayOf("Every 1 minute", "Every 3 minutes", "Every 5 minutes", "Every 10 minutes")
            val seconds = intArrayOf(60, 180, 300, 600)
            AlertDialog.Builder(requireContext())
                .setTitle("Generate Interval Chapters")
                .setItems(intervals) { _, which ->
                    val csv = DvdCore.generateIntervalChapters(title.durationMs.coerceAtLeast(60_000L), seconds[which])
                    val markers = csv.split(",").filter { it.isNotBlank() }.take(99).mapIndexed { idx, ts ->
                        val ms = Formatters.parseTimestamp(ts) ?: 0L
                        ChapterEntry(titleId = title.id, name = "Chapter ${idx + 1}", timestampMs = ms)
                    }
                    app.updateProject { p -> p.copy(chapters = p.chapters.filterNot { it.titleId == title.id } + markers) }
                }
                .show()
        }

        view.findViewById<Button>(R.id.btn_scene_chapters).setOnClickListener {
            val title = app.project.value.videoTitles.firstOrNull { it.id == selectedTitleId } ?: return@setOnClickListener
            val file = File(title.localCachedPath)
            if (!file.exists()) {
                Toast.makeText(requireContext(), "Local media cache unavailable for scene detection.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(requireContext(), "Running FFmpeg scene detection...", Toast.LENGTH_SHORT).show()
            viewLifecycleOwner.lifecycleScope.launch {
                val scenes = withContext(Dispatchers.IO) {
                    app.toolRunner.detectSceneTimestampsMs(file)
                }
                if (scenes.size <= 1) {
                    Toast.makeText(requireContext(), "No major scene cuts found (kept start marker).", Toast.LENGTH_SHORT).show()
                } else {
                    val markers = scenes.take(99).mapIndexed { idx, ms ->
                        ChapterEntry(titleId = title.id, name = "Scene ${idx + 1}", timestampMs = ms)
                    }
                    app.updateProject { p -> p.copy(chapters = p.chapters.filterNot { it.titleId == title.id } + markers) }
                    Toast.makeText(requireContext(), "Detected ${markers.size} scene chapters", Toast.LENGTH_SHORT).show()
                }
            }
        }

        view.findViewById<Button>(R.id.btn_import_chapters).setOnClickListener {
            importChaptersLauncher.launch(arrayOf("text/plain", "*/*"))
        }
        view.findViewById<Button>(R.id.btn_export_chapters).setOnClickListener {
            exportChaptersLauncher.launch("chapters.txt")
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                val titles = proj.videoTitles
                if (titles.isEmpty()) {
                    selectedTitleId = null
                    UiHelpers.bindStringListSpinner(spTitle, listOf("No DVD-Video titles"))
                } else {
                    val idx = titles.indexOfFirst { it.id == selectedTitleId }.coerceAtLeast(0)
                    selectedTitleId = titles[idx].id
                    UiHelpers.bindStringListSpinner(
                        spTitle,
                        titles.map { "Title ${it.titleNumber}: ${it.titleName}" },
                        idx
                    )
                }
                renderChaptersList(view)
            }
        }
    }

    private fun loadThumbnailFilmstrip(title: VideoTitle) {
        val srcFile = File(title.localCachedPath)
        if (!srcFile.exists() || app.toolRunner.inventory().ffmpeg == null) {
            thumbAdapter.submit(emptyList())
            return
        }
        val durSec = (title.durationMs / 1000.0).coerceAtLeast(6.0)
        val thumbDir = File(app.repository.tempDir, "thumbs_${title.id}").apply { mkdirs() }
        viewLifecycleOwner.lifecycleScope.launch {
            val thumbs = withContext(Dispatchers.IO) {
                (0 until 6).mapNotNull { i ->
                    val tSec = (durSec * (i + 0.5)) / 6.0
                    val out = File(thumbDir, "strip_$i.png")
                    if (!out.exists()) app.toolRunner.extractThumbnailPng(srcFile, tSec, out)
                    if (out.exists()) (tSec * 1000.0).toLong() to out else null
                }
            }
            thumbAdapter.submit(thumbs)
        }
    }

    private fun renderChaptersList(root: View) {
        val container = root.findViewById<LinearLayout>(R.id.chapters_container)
        val empty = root.findViewById<TextView>(R.id.chapters_empty)
        container.removeAllViews()
        val tid = selectedTitleId
        val title = app.project.value.videoTitles.firstOrNull { it.id == tid }
        val items = if (tid == null) emptyList() else {
            app.project.value.chapters.filter { it.titleId == tid }.sortedBy { it.timestampMs }
        }
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        items.forEachIndexed { idx, ch ->
            val row = layoutInflater.inflate(R.layout.item_media_row, container, false)
            val beyondDuration = title != null && title.durationMs > 0L && ch.timestampMs >= title.durationMs
            val titleTxt = row.findViewById<TextView>(R.id.item_title_text)
            val subTxt = row.findViewById<TextView>(R.id.item_subtitle_text)
            titleTxt.text = "#${idx + 1} · ${ch.name}"
            subTxt.text = buildString {
                append(DvdCore.formatChapterTimestamp(ch.timestampMs))
                if (beyondDuration) {
                    append(" · WARN: beyond title duration (${DvdCore.formatChapterTimestamp(title!!.durationMs)})")
                } else {
                    append(" · Tap to edit/rename")
                }
            }
            row.setOnClickListener { showEditChapterDialog(ch, title) }
            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                app.updateProject { p -> p.copy(chapters = p.chapters.filterNot { it.id == ch.id }) }
            }
            container.addView(row)
        }
    }

    private fun showEditChapterDialog(ch: ChapterEntry, title: VideoTitle?) {
        val layout = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val etName = EditText(requireContext()).apply {
            hint = "Chapter Name"
            setText(ch.name)
        }
        val etTime = EditText(requireContext()).apply {
            hint = "HH:MM:SS.mmm"
            setText(DvdCore.formatChapterTimestamp(ch.timestampMs))
        }
        layout.addView(TextView(requireContext()).apply { text = "Name" })
        layout.addView(etName)
        layout.addView(TextView(requireContext()).apply {
            text = if (title != null && title.durationMs > 0L) {
                "Timestamp (max ${DvdCore.formatChapterTimestamp(title.durationMs)})"
            } else {
                "Timestamp (HH:MM:SS.mmm)"
            }
        })
        layout.addView(etTime)

        AlertDialog.Builder(requireContext())
            .setTitle("Edit Chapter Marker")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val newTime = Formatters.parseTimestamp(etTime.text.toString())
                if (newTime == null || newTime < 0L) {
                    Toast.makeText(requireContext(), "Invalid timestamp. Use HH:MM:SS.mmm.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (title != null && title.durationMs > 0L && newTime >= title.durationMs) {
                    Toast.makeText(requireContext(), "Warning: chapter is at/past the end of this title.", Toast.LENGTH_LONG).show()
                }
                val newName = etName.text.toString().trim().ifEmpty { ch.name }
                app.updateProject { p ->
                    p.copy(
                        chapters = p.chapters.map { existing ->
                            if (existing.id == ch.id) existing.copy(name = newName, timestampMs = newTime) else existing
                        }.sortedWith(compareBy({ it.titleId }, { it.timestampMs }))
                    )
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private class ThumbAdapter(
        private val onTapTime: (Long) -> Unit
    ) : RecyclerView.Adapter<ThumbAdapter.VH>() {

        private var items: List<Pair<Long, File>> = emptyList()

        fun submit(newItems: List<Pair<Long, File>>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val img: ImageView = v.findViewById(R.id.iv_thumb_frame)
            val txt: TextView = v.findViewById(R.id.tv_thumb_time)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_chapter_thumb, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val (ms, file) = items[position]
            holder.txt.text = Formatters.formatDurationShort(ms)
            holder.img.setImageBitmap(BitmapFactory.decodeFile(file.absolutePath))
            holder.itemView.setOnClickListener { onTapTime(ms) }
        }

        override fun getItemCount(): Int = items.size
    }
}
