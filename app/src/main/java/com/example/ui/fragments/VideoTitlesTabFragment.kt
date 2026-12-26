package com.example.ui.fragments

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.cardview.widget.CardView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.MainActivity
import com.example.R
import com.example.domain.ChapterEntry
import com.example.domain.Formatters
import com.example.domain.VideoAudioStream
import com.example.domain.VideoTitle
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections

class VideoTitlesTabFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private lateinit var adapter: TitlesAdapter
    private lateinit var touchHelper: ItemTouchHelper

    private val pickVideosLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            viewLifecycleOwner.lifecycleScope.launch {
                val cur = app.project.value
                val remainingSlots = (99 - cur.videoTitles.size).coerceAtLeast(0)
                if (remainingSlots == 0) {
                    Toast.makeText(requireContext(), "DVD-Video supports at most 99 titles.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val toImport = uris.take(remainingSlots)
                val addedTitles = mutableListOf<VideoTitle>()
                val addedChapters = mutableListOf<ChapterEntry>()
                val probeDir = File(app.repository.tempDir, "probed_sources").apply { mkdirs() }

                withContext(Dispatchers.IO) {
                    toImport.forEachIndexed { idx, uri ->
                        runCatching {
                            requireContext().contentResolver.takePersistableUriPermission(
                                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        val name = app.storage.getDisplayName(uri, "title_${cur.videoTitles.size + idx + 1}.mp4")
                        val staged = app.storage.resolveOrCopyToWorkFile(uri.toString(), probeDir, name)
                        val probe = app.toolRunner.probeMediaFile(staged)
                        val tvStd = cur.videoDefaults.standard
                        val remuxOk = probe.isDvdVideoRemuxCompliant(tvStd)
                        val titleNum = cur.videoTitles.size + idx + 1
                        val title = VideoTitle(
                            titleNumber = titleNum,
                            titleName = name.substringBeforeLast('.').ifBlank { "Title $titleNum" },
                            fileName = name,
                            sourceUri = uri.toString(),
                            localCachedPath = staged.absolutePath,
                            durationMs = probe.durationMs,
                            fileSizeBytes = staged.length(),
                            width = probe.width,
                            height = probe.height,
                            fps = probe.fps,
                            sourceVideoCodec = probe.videoCodec,
                            sourceAudioCodec = probe.audioCodec,
                            sourceAudioRateHz = probe.audioSampleRateHz,
                            remuxCompatible = remuxOk,
                            remuxEnabled = remuxOk && cur.videoDefaults.preferRemux,
                            settings = cur.videoDefaults
                        )
                        addedTitles.add(title)
                        if (probe.chapterTimestampsMs.isNotEmpty()) {
                            probe.chapterTimestampsMs.take(99).forEachIndexed { cIdx, ms ->
                                addedChapters.add(ChapterEntry(titleId = title.id, name = "Chapter ${cIdx + 1}", timestampMs = ms))
                            }
                        } else {
                            addedChapters.add(ChapterEntry(titleId = title.id, name = "Chapter 1", timestampMs = 0L))
                        }
                    }
                }

                app.updateProject { proj ->
                    proj.copy(
                        videoTitles = proj.videoTitles + addedTitles,
                        chapters = proj.chapters + addedChapters
                    )
                }
                Toast.makeText(requireContext(), "Imported ${addedTitles.size} title(s)", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.tab_video_titles, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val rv = view.findViewById<RecyclerView>(R.id.rv_video_titles)
        val emptyCard = view.findViewById<CardView>(R.id.card_titles_empty)
        val tvSummary = view.findViewById<TextView>(R.id.tv_titles_summary)

        adapter = TitlesAdapter(
            onStartDrag = { vh -> touchHelper.startDrag(vh) },
            onToggleRemux = { title ->
                if (title.remuxCompatible) {
                    app.updateProject { p ->
                        p.copy(videoTitles = p.videoTitles.map {
                            if (it.id == title.id) it.copy(remuxEnabled = !it.remuxEnabled) else it
                        })
                    }
                } else {
                    Toast.makeText(requireContext(), "Source is not MPEG-2/48kHz DVD compliant; transcoding required.", Toast.LENGTH_SHORT).show()
                }
            },
            onEditStreams = { title -> showStreamsDialog(title) },
            onDelete = { pos -> deleteWithUndo(view, pos) }
        )

        rv.layoutManager = LinearLayoutManager(requireContext())
        rv.adapter = adapter

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.adapterPosition
                val to = target.adapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                val list = app.project.value.videoTitles.toMutableList()
                Collections.swap(list, from, to)
                val renumbered = list.mapIndexed { idx, t -> t.copy(titleNumber = idx + 1) }
                app.updateProject { it.copy(videoTitles = renumbered) }
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) deleteWithUndo(view, pos)
            }
        })
        touchHelper.attachToRecyclerView(rv)

        view.findViewById<FloatingActionButton>(R.id.fab_add_video_title).setOnClickListener {
            pickVideosLauncher.launch(arrayOf("video/*", "*/*"))
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.project.collect { proj ->
                    adapter.submitList(proj.videoTitles)
                    emptyCard.visibility = if (proj.videoTitles.isEmpty()) View.VISIBLE else View.GONE
                    val totalDur = proj.videoTitles.sumOf { it.durationMs }
                    tvSummary.text = "${proj.videoTitles.size}/99 titles · Total ${Formatters.formatDurationShort(totalDur)} · Drag handle or swipe to delete"
                }
            }
        }
    }

    private fun deleteWithUndo(anchor: View, pos: Int) {
        val current = app.project.value
        val removed = current.videoTitles.getOrNull(pos) ?: return
        val remaining = current.videoTitles.filterNot { it.id == removed.id }
            .mapIndexed { idx, t -> t.copy(titleNumber = idx + 1) }
        app.updateProject { it.copy(videoTitles = remaining) }

        Snackbar.make(anchor, "Removed ${removed.titleName}", Snackbar.LENGTH_LONG)
            .setAction("UNDO") {
                val restored = app.project.value.videoTitles.toMutableList()
                restored.add(pos.coerceIn(0, restored.size), removed)
                val renumbered = restored.mapIndexed { idx, t -> t.copy(titleNumber = idx + 1) }
                app.updateProject { it.copy(videoTitles = renumbered) }
            }
            .show()
    }

    private fun showStreamsDialog(title: VideoTitle) {
        val subCount = app.project.value.subtitles.count { it.titleId == title.id }
        val chapCount = app.project.value.chapters.count { it.titleId == title.id }
        val msg = buildString {
            appendLine("Title #${title.titleNumber}: ${title.titleName}")
            appendLine("Resolution: ${title.width}×${title.height} @ ${String.format("%.2f", title.fps)} fps")
            appendLine("Codecs: video=${title.sourceVideoCodec.ifBlank { "unknown" }}, audio=${title.sourceAudioCodec.ifBlank { "unknown" }} (${title.sourceAudioRateHz} Hz)")
            appendLine("Audio Streams (${title.audioStreams.size}/8): ${title.audioStreams.joinToString { "${it.language}:${it.codec}@${it.bitrateKbps}k" }}")
            appendLine("Subtitle Streams ($subCount/32) · Chapters ($chapCount/99)")
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Title Streams Inspector")
            .setMessage(msg)
            .setPositiveButton("Add Audio Stream") { _, _ ->
                if (title.audioStreams.size >= 8) {
                    Toast.makeText(requireContext(), "Max 8 audio streams per DVD title.", Toast.LENGTH_SHORT).show()
                } else {
                    val nextLangs = listOf("en", "es", "fr", "de", "ja", "id", "pt", "it")
                    val lang = nextLangs[title.audioStreams.size % nextLangs.size]
                    app.updateProject { p ->
                        p.copy(videoTitles = p.videoTitles.map {
                            if (it.id == title.id) it.copy(audioStreams = it.audioStreams + VideoAudioStream(language = lang))
                            else it
                        })
                    }
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private class TitlesAdapter(
        private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
        private val onToggleRemux: (VideoTitle) -> Unit,
        private val onEditStreams: (VideoTitle) -> Unit,
        private val onDelete: (Int) -> Unit
    ) : RecyclerView.Adapter<TitlesAdapter.VH>() {

        private var items: List<VideoTitle> = emptyList()

        fun submitList(newItems: List<VideoTitle>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val dragHandle: ImageView = v.findViewById(R.id.title_drag_handle)
            val nameTxt: TextView = v.findViewById(R.id.title_name_txt)
            val metaTxt: TextView = v.findViewById(R.id.title_meta_txt)
            val remuxBadge: TextView = v.findViewById(R.id.title_remux_badge)
            val streamsBtn: ImageButton = v.findViewById(R.id.btn_title_streams)
            val deleteBtn: ImageButton = v.findViewById(R.id.btn_title_delete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_title_card, parent, false)
            return VH(v)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.nameTxt.text = "Title ${item.titleNumber}: ${item.titleName}"
            holder.metaTxt.text = "${item.width}×${item.height} · ${Formatters.formatDurationShort(item.durationMs)} · ${Formatters.formatBytes(item.fileSizeBytes)}"
            holder.remuxBadge.text = when {
                item.remuxEnabled && item.remuxCompatible -> "Remux copy (No re-encode)"
                item.remuxCompatible -> "Compliant · Click to Remux"
                else -> "Transcode -> MPEG-2 (${item.settings.audioCodec})"
            }
            holder.remuxBadge.setOnClickListener { onToggleRemux(item) }
            holder.streamsBtn.setOnClickListener { onEditStreams(item) }
            holder.deleteBtn.setOnClickListener {
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) onDelete(pos)
            }
            holder.dragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onStartDrag(holder)
                false
            }
        }

        override fun getItemCount(): Int = items.size
    }
}
