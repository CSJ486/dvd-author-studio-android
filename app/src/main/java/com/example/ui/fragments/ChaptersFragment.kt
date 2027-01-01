package com.example.ui.fragments

import android.graphics.Bitmap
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
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.MainActivity
import com.example.R
import com.example.data.VideoTitleImporter
import com.example.domain.ChapterEntry
import com.example.domain.Formatters
import com.example.domain.VideoTitle
import com.example.nativebridge.DvdCore
import com.example.ui.UiHelpers
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ChaptersFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var selectedTitleId: String? = null
    private var isUpdatingUi = false
    private var lastTitleLabels: List<String> = emptyList()
    private var lastTitleIds: List<String> = emptyList()
    private var loadedThumbTitleId: String? = null
    private var thumbJob: Job? = null
    private lateinit var thumbAdapter: ThumbAdapter

    private val pickVideosLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            val resolver = requireContext().applicationContext.contentResolver
            Toast.makeText(requireContext(), "Importing ${uris.size} video(s)...", Toast.LENGTH_SHORT).show()
            viewLifecycleOwner.lifecycleScope.launch {
                val res = VideoTitleImporter.importVideos(app, resolver, uris)
                if (!isAdded) return@launch
                if (res.skippedLimitReached) {
                    Toast.makeText(requireContext(), "DVD-Video supports at most 99 titles.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (res.addedTitles.isNotEmpty()) {
                    // Select the first newly imported title right away in Chapters & Timeline.
                    selectedTitleId = res.addedTitles.first().id
                    app.updateProject { proj ->
                        proj.copy(
                            videoTitles = proj.videoTitles + res.addedTitles,
                            chapters = proj.chapters + res.addedChapters
                        )
                    }
                    Toast.makeText(
                        requireContext(),
                        "Imported ${res.addedTitles.size} video title(s) into Chapters & Timeline",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                if (res.failedImports.isNotEmpty()) {
                    UiHelpers.showErrorDialog(
                        requireContext(),
                        "Could Not Import ${res.failedImports.size} Video(s)",
                        res.failedImports.joinToString("\n\n")
                    )
                }
            }
        }

    private val importChaptersLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val tid = selectedTitleId ?: run {
                Toast.makeText(requireContext(), "Tap + to add a video title first.", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val resolver = requireContext().applicationContext.contentResolver
            viewLifecycleOwner.lifecycleScope.launch {
                val readResult = withContext(Dispatchers.IO) {
                    try {
                        val stream = resolver.openInputStream(uri)
                            ?: error("Selected file stream could not be opened.")
                        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val parsed = text.lines()
                            .mapNotNull { line -> Formatters.parseTimestamp(line.substringBefore(',').trim()) }
                            .distinct()
                            .sorted()
                            .take(99)
                            .mapIndexed { idx, ms -> ChapterEntry(titleId = tid, name = "Chapter ${idx + 1}", timestampMs = ms) }
                        Result.success(parsed)
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
                if (!isAdded) return@launch
                readResult.onFailure { t ->
                    UiHelpers.showErrorDialog(
                        requireContext(),
                        "Could Not Import Chapters",
                        com.example.service.BuildDiagnostics.formatThrowable("Import Chapters", t)
                    )
                }.onSuccess { parsed ->
                    if (parsed.isEmpty()) {
                        UiHelpers.showErrorDialog(
                            requireContext(),
                            "No Chapters Found",
                            "Cause: No valid HH:MM:SS or HH:MM:SS.mmm timestamps were found in the selected file.\nFix: Ensure each line starts with a timestamp like 00:02:30.000,Chapter Name."
                        )
                        return@onSuccess
                    }
                    app.updateProject { p ->
                        p.copy(chapters = p.chapters.filterNot { it.titleId == tid } + parsed)
                    }
                    Toast.makeText(requireContext(), "Imported ${parsed.size} chapters", Toast.LENGTH_SHORT).show()
                }
            }
        }

    private val exportChaptersLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val tid = selectedTitleId ?: return@registerForActivityResult
            val resolver = requireContext().applicationContext.contentResolver
            val lines = app.project.value.chapters.filter { it.titleId == tid }
                .sortedBy { it.timestampMs }
                .joinToString("\n") { "${DvdCore.formatChapterTimestamp(it.timestampMs)},${it.name}" }
            viewLifecycleOwner.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    try {
                        resolver.openOutputStream(uri)?.use { it.write(lines.toByteArray(Charsets.UTF_8)) }
                            ?: error("Output stream unavailable")
                        null
                    } catch (t: Throwable) {
                        com.example.service.BuildDiagnostics.formatThrowable("Export Chapters", t)
                    }
                }
                if (!isAdded) return@launch
                if (result == null) {
                    Toast.makeText(requireContext(), "Exported chapters", Toast.LENGTH_SHORT).show()
                } else {
                    UiHelpers.showErrorDialog(requireContext(), "Could Not Export Chapters", result)
                }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_chapters, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val spTitle = view.findViewById<Spinner>(R.id.sp_chapter_title)
        val rvThumbs = view.findViewById<RecyclerView>(R.id.rv_chapter_thumbs)
        val tvThumbsHint = view.findViewById<TextView>(R.id.tv_chapter_thumbs_hint)
        val etName = view.findViewById<EditText>(R.id.et_chapter_name)
        val etTime = view.findViewById<EditText>(R.id.et_chapter_time)

        thumbAdapter = ThumbAdapter { ms ->
            etTime.setText(DvdCore.formatChapterTimestamp(ms))
        }
        rvThumbs.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        rvThumbs.adapter = thumbAdapter

        spTitle.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                val title = app.project.value.videoTitles.getOrNull(pos)
                selectedTitleId = title?.id
                renderChaptersList(view)
                if (title != null && title.id != loadedThumbTitleId) {
                    loadThumbnailFilmstrip(view, title)
                } else if (title == null) {
                    clearFilmstrip(rvThumbs, tvThumbsHint, "Tap the pink + button to add a video title or quick chapter marker.")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        view.findViewById<FloatingActionButton>(R.id.fab_chapters_add).setOnClickListener {
            val titles = app.project.value.videoTitles
            if (titles.isEmpty()) {
                pickVideosLauncher.launch(arrayOf("video/*"))
            } else {
                val options = arrayOf("Add Video Title(s)", "Add Chapter Marker")
                AlertDialog.Builder(requireContext())
                    .setTitle("Add to Chapters & Timeline")
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> pickVideosLauncher.launch(arrayOf("video/*"))
                            1 -> showQuickAddChapterDialog(etName.text.toString(), etTime.text.toString())
                        }
                    }
                    .show()
            }
        }

        view.findViewById<Button>(R.id.btn_add_chapter).setOnClickListener {
            val tid = selectedTitleId ?: run {
                Toast.makeText(requireContext(), "Tap + to add a video title first.", Toast.LENGTH_SHORT).show()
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
            etName.setText("")
            Toast.makeText(requireContext(), "Added '$label'", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btn_auto_chapters).setOnClickListener {
            val title = app.project.value.videoTitles.firstOrNull { it.id == selectedTitleId } ?: run {
                Toast.makeText(requireContext(), "Tap + to add a video title first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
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
            val title = app.project.value.videoTitles.firstOrNull { it.id == selectedTitleId } ?: run {
                Toast.makeText(requireContext(), "Tap + to add a video title first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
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
                if (!isAdded) return@launch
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
                val newLabels = if (titles.isEmpty()) listOf("No DVD-Video titles")
                else titles.map { "Title ${it.titleNumber}: ${it.titleName}" }
                val newIds = titles.map { it.id }

                val chosenIdx = if (titles.isEmpty()) {
                    selectedTitleId = null
                    0
                } else {
                    val idx = titles.indexOfFirst { it.id == selectedTitleId }.coerceAtLeast(0)
                    selectedTitleId = titles[idx].id
                    idx
                }

                // Only rebind spinner when titles actually changed — prevents flickering and resetting selection!
                if (newLabels != lastTitleLabels || newIds != lastTitleIds) {
                    lastTitleLabels = newLabels
                    lastTitleIds = newIds
                    isUpdatingUi = true
                    try {
                        UiHelpers.bindStringListSpinner(spTitle, newLabels, chosenIdx)
                    } finally {
                        isUpdatingUi = false
                    }
                } else if (titles.isNotEmpty() && spTitle.selectedItemPosition != chosenIdx) {
                    isUpdatingUi = true
                    try {
                        spTitle.setSelection(chosenIdx)
                    } finally {
                        isUpdatingUi = false
                    }
                }

                val activeTitle = titles.firstOrNull { it.id == selectedTitleId }
                if (activeTitle == null) {
                    clearFilmstrip(rvThumbs, tvThumbsHint, "Tap the pink + button to add a video title or quick chapter marker.")
                } else if (activeTitle.id != loadedThumbTitleId) {
                    loadThumbnailFilmstrip(view, activeTitle)
                }

                renderChaptersList(view)
            }
        }
    }

    override fun onDestroyView() {
        thumbJob?.cancel()
        if (::thumbAdapter.isInitialized) {
            thumbAdapter.clear()
        }
        loadedThumbTitleId = null
        lastTitleLabels = emptyList()
        lastTitleIds = emptyList()
        super.onDestroyView()
    }

    private fun clearFilmstrip(rvThumbs: RecyclerView, hint: TextView, message: String) {
        thumbJob?.cancel()
        loadedThumbTitleId = null
        thumbAdapter.clear()
        rvThumbs.visibility = View.GONE
        hint.visibility = View.VISIBLE
        hint.text = message
    }

    private fun loadThumbnailFilmstrip(root: View, title: VideoTitle) {
        val rvThumbs = root.findViewById<RecyclerView>(R.id.rv_chapter_thumbs)
        val tvHint = root.findViewById<TextView>(R.id.tv_chapter_thumbs_hint)
        thumbJob?.cancel()
        loadedThumbTitleId = title.id

        val srcFile = File(title.localCachedPath)
        if (!srcFile.exists() || app.toolRunner.inventory().ffmpeg == null) {
            thumbAdapter.clear()
            rvThumbs.visibility = View.GONE
            tvHint.visibility = View.VISIBLE
            tvHint.text = "Filmstrip preview unavailable for this title. You can still add chapters manually or use Auto Chapters."
            return
        }

        val durSec = (title.durationMs / 1000.0).coerceAtLeast(6.0)
        val thumbDir = File(app.repository.tempDir, "thumbs_${title.id}").apply { mkdirs() }
        tvHint.visibility = View.VISIBLE
        tvHint.text = "Loading thumbnail filmstrip..."

        thumbJob = viewLifecycleOwner.lifecycleScope.launch {
            val thumbs = withContext(Dispatchers.IO) {
                (0 until 6).mapNotNull { i ->
                    val tSec = (durSec * (i + 0.5)) / 6.0
                    val out = File(thumbDir, "strip_$i.png")
                    if (!out.exists()) app.toolRunner.extractThumbnailPng(srcFile, tSec, out)
                    if (!out.exists()) return@mapNotNull null
                    val bmp = BitmapFactory.decodeFile(out.absolutePath) ?: return@mapNotNull null
                    (tSec * 1000.0).toLong() to bmp
                }
            }
            if (!isAdded || selectedTitleId != title.id) {
                thumbs.forEach { (_, bmp) -> if (!bmp.isRecycled) bmp.recycle() }
                return@launch
            }
            if (thumbs.isEmpty()) {
                rvThumbs.visibility = View.GONE
                tvHint.visibility = View.VISIBLE
                tvHint.text = "No preview frames extracted. Enter a timestamp manually or tap Auto Chapters."
            } else {
                thumbAdapter.submit(thumbs)
                rvThumbs.visibility = View.VISIBLE
                tvHint.visibility = View.VISIBLE
                tvHint.text = "Tap any frame below to fill its timestamp."
            }
        }
    }

    private fun showQuickAddChapterDialog(defaultName: String, defaultTime: String) {
        val tid = selectedTitleId ?: return
        val title = app.project.value.videoTitles.firstOrNull { it.id == tid }
        val currentForTitle = app.project.value.chapters.count { it.titleId == tid }
        if (currentForTitle >= 99) {
            Toast.makeText(requireContext(), "Maximum 99 chapters per title reached.", Toast.LENGTH_SHORT).show()
            return
        }
        val layout = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val etName = EditText(requireContext()).apply {
            hint = "Chapter Name"
            setText(defaultName.trim().ifEmpty { "Chapter ${currentForTitle + 1}" })
        }
        val etTime = EditText(requireContext()).apply {
            hint = "HH:MM:SS.mmm"
            setText(defaultTime.trim().ifEmpty { "00:00:00.000" })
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
            .setTitle("Add Chapter Marker")
            .setView(layout)
            .setPositiveButton("Add") { _, _ ->
                val ms = Formatters.parseTimestamp(etTime.text.toString())
                if (ms == null || ms < 0L) {
                    Toast.makeText(requireContext(), "Use HH:MM:SS.mmm timestamp format", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val label = etName.text.toString().trim().ifEmpty { "Chapter ${currentForTitle + 1}" }
                app.updateProject { p ->
                    p.copy(chapters = p.chapters + ChapterEntry(titleId = tid, name = label, timestampMs = ms))
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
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

        private var items: List<Pair<Long, Bitmap>> = emptyList()

        fun submit(newItems: List<Pair<Long, Bitmap>>) {
            val old = items
            items = newItems
            notifyDataSetChanged()
            old.forEach { (_, bmp) ->
                if (!bmp.isRecycled && newItems.none { it.second === bmp }) {
                    bmp.recycle()
                }
            }
        }

        fun clear() {
            val old = items
            items = emptyList()
            notifyDataSetChanged()
            old.forEach { (_, bmp) -> if (!bmp.isRecycled) bmp.recycle() }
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
            val (ms, bitmap) = items[position]
            holder.txt.text = Formatters.formatDurationShort(ms)
            if (!bitmap.isRecycled) {
                holder.img.setImageBitmap(bitmap)
            } else {
                holder.img.setImageDrawable(null)
            }
            holder.itemView.setOnClickListener { onTapTime(ms) }
        }

        override fun getItemCount(): Int = items.size
    }
}
