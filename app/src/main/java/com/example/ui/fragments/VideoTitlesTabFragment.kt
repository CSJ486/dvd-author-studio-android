package com.example.ui.fragments

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.cardview.widget.CardView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.MainActivity
import com.example.R
import com.example.domain.ChapterEntry
import com.example.domain.DvdLanguages
import com.example.domain.Formatters
import com.example.domain.VideoAudioCodecOption
import com.example.domain.VideoAudioStream
import com.example.domain.VideoTitle
import com.example.ui.UiHelpers
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import java.util.Locale

class VideoTitlesTabFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private lateinit var adapter: TitlesAdapter
    private lateinit var touchHelper: ItemTouchHelper
    private var availableEncoders: Set<String> = emptySet()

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
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                        val isDvdFormat = ext in setOf("vob", "mpg", "mpeg")
                        val isMpeg1 = probe.isMpeg1Video
                        val isMpeg2 = probe.isMpeg2Video
                        val remuxOk = !isMpeg1 && probe.isDvdVideoRemuxCompliant(tvStd)
                        val titleNum = cur.videoTitles.size + idx + 1

                        val defaultCodecLabel = cur.videoDefaults.audioCodec
                        val defaultKbps = cur.videoDefaults.effectiveAudioBitrateKbps()
                        val initialAudio = if (probe.detectedAudioStreams.isNotEmpty()) {
                            probe.detectedAudioStreams.take(8).mapIndexed { aIdx, det ->
                                val normalizedLang = DvdLanguages.normalizeCode(det.language).ifBlank {
                                    cur.videoDefaults.audioLanguage.ifBlank { "en" }
                                }
                                val targetCh = when {
                                    det.channels >= 6 -> 6
                                    det.channels == 1 -> 1
                                    else -> 2
                                }
                                VideoAudioStream(
                                    sourceStreamIndex = det.audioIndex,
                                    originalCodec = det.codec,
                                    language = normalizedLang,
                                    codec = defaultCodecLabel,
                                    channels = targetCh,
                                    sourceChannels = det.channels.coerceAtLeast(1),
                                    sampleRateHz = 48000,
                                    bitrateKbps = if (defaultCodecLabel.contains("LPCM", ignoreCase = true)) {
                                        if (targetCh <= 1) 768 else 1536
                                    } else defaultKbps,
                                    durationMs = if (det.durationMs > 0L) det.durationMs else probe.durationMs,
                                    isDefault = (aIdx == 0)
                                )
                            }
                        } else {
                            listOf(
                                VideoAudioStream(
                                    sourceStreamIndex = 0,
                                    originalCodec = probe.audioCodec,
                                    language = DvdLanguages.normalizeCode(cur.videoDefaults.audioLanguage).ifBlank { "en" },
                                    codec = defaultCodecLabel,
                                    channels = cur.videoDefaults.audioChannelsInt(),
                                    sourceChannels = probe.audioChannels.coerceAtLeast(1),
                                    sampleRateHz = 48000,
                                    bitrateKbps = defaultKbps,
                                    durationMs = probe.durationMs,
                                    isDefault = true
                                )
                            )
                        }

                        val targetAspectShort = if (cur.videoDefaults.aspectCode() == 1) "4:3" else "16:9"
                        val aspectMatches = probe.sourceDar.isNotBlank() && probe.sourceDar.startsWith(targetAspectShort)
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
                            avgFps = probe.avgFps,
                            fieldOrder = probe.fieldOrder,
                            timeBase = probe.timeBase,
                            sourceSar = probe.sourceSar,
                            sourceDar = probe.sourceDar,
                            bitrateKbps = probe.bitrateKbps,
                            sourceVideoCodec = probe.videoCodec,
                            sourceAudioCodec = probe.audioCodec,
                            sourceAudioRateHz = probe.audioSampleRateHz,
                            detectedAudioStreams = probe.detectedAudioStreams,
                            detectedSubtitleStreams = probe.detectedSubtitleStreams,
                            audioStreams = initialAudio,
                            remuxCompatible = remuxOk,
                            remuxEnabled = !isMpeg1 && remuxOk && ((isDvdFormat && isMpeg2) || (aspectMatches && cur.videoDefaults.preferRemux && initialAudio.size <= 1)),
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

        viewLifecycleOwner.lifecycleScope.launch {
            availableEncoders = withContext(Dispatchers.IO) { app.toolRunner.detectAvailableEncoders() }
        }

        adapter = TitlesAdapter(
            onStartDrag = { vh -> touchHelper.startDrag(vh) },
            onRename = { title -> showRenameTitleDialog(title) },
            onToggleRemux = { title ->
                if (title.isMpeg1Video) {
                    Toast.makeText(requireContext(), getString(R.string.mpeg1_transcode_notice), Toast.LENGTH_SHORT).show()
                } else if (title.remuxCompatible) {
                    app.updateProject { p ->
                        p.copy(videoTitles = p.videoTitles.map {
                            if (it.id == title.id) it.copy(remuxEnabled = !it.remuxEnabled) else it
                        })
                    }
                } else {
                    Toast.makeText(requireContext(), "Source is not MPEG-2/48kHz DVD compliant; transcoding required.", Toast.LENGTH_SHORT).show()
                }
            },
            onEditStreams = { title -> showAudioTrackManagerDialog(title.id) },
            onDelete = { pos -> deleteWithUndo(view, pos) },
            getSubtitleCount = { tid -> app.project.value.subtitles.count { it.titleId == tid } },
            getChapterCount = { tid -> app.project.value.chapters.count { it.titleId == tid } },
            getTargetDefaults = { app.project.value.videoDefaults }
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
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                val list = app.project.value.videoTitles.toMutableList()
                Collections.swap(list, from, to)
                val renumbered = list.mapIndexed { idx, t -> t.copy(titleNumber = idx + 1) }
                app.updateProject { it.copy(videoTitles = renumbered) }
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) deleteWithUndo(view, pos)
            }
        })
        touchHelper.attachToRecyclerView(rv)

        view.findViewById<FloatingActionButton>(R.id.fab_add_video_title).setOnClickListener {
            pickVideosLauncher.launch(arrayOf("video/*", "*/*"))
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            var lastRenderedKey: Triple<List<VideoTitle>, Int, Pair<Int, String>>? = null
            app.project.collect { proj ->
                val key = Triple(
                    proj.videoTitles,
                    proj.chapters.size + proj.subtitles.size * 1000,
                    proj.videoDefaults.standard.code to proj.videoDefaults.aspectRatio
                )
                if (key == lastRenderedKey) return@collect
                lastRenderedKey = key
                adapter.submitList(proj.videoTitles)
                emptyCard.visibility = if (proj.videoTitles.isEmpty()) View.VISIBLE else View.GONE
                val totalDur = proj.videoTitles.sumOf { it.durationMs }
                tvSummary.text = "${proj.videoTitles.size}/99 titles · Total ${Formatters.formatDurationShort(totalDur)} · ${proj.videoDefaults.standard.name} ${proj.videoDefaults.aspectRatio} · Drag to reorder"
            }
        }
    }

    private fun deleteWithUndo(anchor: View, pos: Int) {
        val current = app.project.value
        val removed = current.videoTitles.getOrNull(pos) ?: return
        val removedChapters = current.chapters.filter { it.titleId == removed.id }
        val removedSubs = current.subtitles.filter { it.titleId == removed.id }

        app.updateProject { p ->
            val remaining = p.videoTitles.filterNot { it.id == removed.id }
                .mapIndexed { idx, t -> t.copy(titleNumber = idx + 1) }
            p.copy(
                videoTitles = remaining,
                chapters = p.chapters.filterNot { it.titleId == removed.id },
                subtitles = p.subtitles.filterNot { it.titleId == removed.id }
            )
        }

        Snackbar.make(anchor, "Removed ${removed.titleName}", Snackbar.LENGTH_LONG)
            .setAction("UNDO") {
                app.updateProject { p ->
                    val restored = p.videoTitles.toMutableList()
                    restored.add(pos.coerceIn(0, restored.size), removed)
                    val renumbered = restored.mapIndexed { idx, t -> t.copy(titleNumber = idx + 1) }
                    p.copy(
                        videoTitles = renumbered,
                        chapters = p.chapters + removedChapters,
                        subtitles = p.subtitles + removedSubs
                    )
                }
            }
            .show()
    }

    private fun showRenameTitleDialog(title: VideoTitle) {
        val input = EditText(requireContext()).apply {
            setText(title.titleName)
            hint = "Title name"
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Rename Title #${title.titleNumber}")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text.toString().trim().ifEmpty { title.titleName }
                app.updateProject { p ->
                    p.copy(videoTitles = p.videoTitles.map { if (it.id == title.id) it.copy(titleName = newName) else it })
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showAudioTrackManagerDialog(titleId: String) {
        val title = app.project.value.videoTitles.firstOrNull { it.id == titleId } ?: return
        val ctx = requireContext()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val scroll = ScrollView(ctx)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        scroll.addView(root)

        val subCount = app.project.value.subtitles.count { it.titleId == title.id }
        val chapCount = app.project.value.chapters.count { it.titleId == title.id }
        val header = TextView(ctx).apply {
            textSize = 12f
            text = buildString {
                appendLine("Source: ${title.width}×${title.height} @ ${String.format(Locale.US, "%.2f", title.fps)} fps · SAR ${title.sourceSar.ifBlank { "1:1" }} · DAR ${title.sourceDar.ifBlank { "-" }}")
                appendLine("Video codec: ${title.sourceVideoCodec.ifBlank { "unknown" }} · Duration: ${Formatters.formatDurationShort(title.durationMs)}")
                appendLine("Detected audio streams: ${title.detectedAudioStreams.size} · Detected sub streams: ${title.detectedSubtitleStreams.size}")
                append("Subtitles: $subCount/32 · Chapters: $chapCount/99")
            }
        }
        root.addView(header)

        val tracksContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad / 2, 0, 0)
        }
        root.addView(tracksContainer)

        var dialogRef: AlertDialog? = null
        var btnAddRef: Button? = null
        val touchPx = (48 * resources.displayMetrics.density).toInt()
        val iconPadPx = (12 * resources.displayMetrics.density).toInt()

        fun refreshList() {
            tracksContainer.removeAllViews()
            val curTitle = app.project.value.videoTitles.firstOrNull { it.id == titleId } ?: return
            btnAddRef?.text = "Add Audio Track (${curTitle.audioStreams.size}/8)"
            if (curTitle.audioStreams.isEmpty()) {
                tracksContainer.addView(TextView(ctx).apply {
                    text = "No audio tracks configured. Tap Add Audio Track."
                    setPadding(0, pad / 2, 0, pad / 2)
                })
                return
            }
            curTitle.audioStreams.forEachIndexed { idx, stream ->
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
                    setBackgroundResource(R.drawable.bg_card)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.bottomMargin = pad / 2
                    layoutParams = lp
                }
                val langName = DvdLanguages.displayNameFor(stream.language)
                val defaultTag = if (stream.isDefault) " [DEFAULT]" else ""
                val chLabel = when (stream.channels) {
                    1 -> "1.0 Mono"
                    6 -> "5.1 Surround"
                    else -> "2.0 Stereo"
                }
                val dur = if (stream.durationMs > 0L) Formatters.formatDurationShort(stream.durationMs) else Formatters.formatDurationShort(curTitle.durationMs)
                val tvTitle = TextView(ctx).apply {
                    textSize = 13f
                    text = "Track #${idx + 1} (src 0:a:${stream.sourceStreamIndex}) · $langName$defaultTag"
                }
                val tvDetails = TextView(ctx).apply {
                    textSize = 12f
                    text = "Orig: ${stream.originalCodec.ifBlank { curTitle.sourceAudioCodec.ifBlank { "?" } }} -> Out: ${stream.codec} · $chLabel · ${stream.sampleRateHz} Hz · ${stream.effectiveBitrateKbps()} kbps · $dur" +
                        if (stream.delayMs != 0) " · delay ${stream.delayMs} ms" else ""
                }
                val infoCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    addView(tvTitle)
                    addView(tvDetails)
                }
                val canDelete = curTitle.audioStreams.size > 1
                val btnDeleteTrack = ImageButton(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(touchPx, touchPx)
                    setPadding(iconPadPx, iconPadPx, iconPadPx, iconPadPx)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setImageResource(R.drawable.ic_delete)
                    setColorFilter(androidx.core.content.ContextCompat.getColor(ctx, R.color.md_error))
                    alpha = if (canDelete) 1.0f else 0.45f
                    setBackgroundResource(R.drawable.bg_ripple_rect)
                    contentDescription = getString(R.string.cd_delete_audio_track)
                    setOnClickListener {
                        if (curTitle.audioStreams.size <= 1) {
                            Toast.makeText(ctx, "Keep at least 1 audio track per title.", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        app.updateProject { p ->
                            p.copy(videoTitles = p.videoTitles.map { t ->
                                if (t.id == titleId) {
                                    t.copy(
                                        audioStreams = removeAudioTrackAt(t.audioStreams, idx),
                                        remuxEnabled = false
                                    )
                                } else t
                            })
                        }
                        refreshList()
                    }
                }
                val topRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(infoCol)
                    addView(btnDeleteTrack)
                }
                card.addView(topRow)

                val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                val btnEdit = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
                    text = "Edit"
                    setOnClickListener { showEditAudioStreamDialog(curTitle, idx) { refreshList() } }
                }
                val btnDefault = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
                    text = if (stream.isDefault) "Default" else "Set Default"
                    isEnabled = !stream.isDefault
                    setOnClickListener {
                        app.updateProject { p ->
                            p.copy(videoTitles = p.videoTitles.map { t ->
                                if (t.id == titleId) t.copy(
                                    audioStreams = t.audioStreams.mapIndexed { i, s -> s.copy(isDefault = i == idx) }
                                ) else t
                            })
                        }
                        refreshList()
                    }
                }
                val btnUp = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
                    text = "↑"
                    isEnabled = idx > 0
                    setOnClickListener {
                        app.updateProject { p ->
                            p.copy(videoTitles = p.videoTitles.map { t ->
                                if (t.id == titleId) {
                                    val m = t.audioStreams.toMutableList()
                                    Collections.swap(m, idx, idx - 1)
                                    t.copy(audioStreams = m)
                                } else t
                            })
                        }
                        refreshList()
                    }
                }
                val btnDown = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
                    text = "↓"
                    isEnabled = idx < curTitle.audioStreams.lastIndex
                    setOnClickListener {
                        app.updateProject { p ->
                            p.copy(videoTitles = p.videoTitles.map { t ->
                                if (t.id == titleId) {
                                    val m = t.audioStreams.toMutableList()
                                    Collections.swap(m, idx, idx + 1)
                                    t.copy(audioStreams = m)
                                } else t
                            })
                        }
                        refreshList()
                    }
                }
                btnRow.addView(btnEdit)
                btnRow.addView(btnDefault)
                btnRow.addView(btnUp)
                btnRow.addView(btnDown)
                card.addView(btnRow)
                tracksContainer.addView(card)
            }
        }

        val btnAdd = Button(ctx).apply {
            text = "Add Audio Track (${title.audioStreams.size}/8)"
            setOnClickListener {
                val curTitle = app.project.value.videoTitles.firstOrNull { it.id == titleId } ?: return@setOnClickListener
                if (curTitle.audioStreams.size >= 8) {
                    Toast.makeText(ctx, "Max 8 audio streams per DVD title.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val nextDet = curTitle.detectedAudioStreams.getOrNull(curTitle.audioStreams.size)
                val newStream = VideoAudioStream(
                    sourceStreamIndex = nextDet?.audioIndex ?: 0,
                    originalCodec = nextDet?.codec ?: curTitle.sourceAudioCodec,
                    language = DvdLanguages.normalizeCode(nextDet?.language).ifBlank {
                        DvdLanguages.COMMON_LANGUAGES[curTitle.audioStreams.size % 16].code
                    },
                    codec = curTitle.settings.audioCodec,
                    channels = when {
                        (nextDet?.channels ?: 2) >= 6 -> 6
                        nextDet?.channels == 1 -> 1
                        else -> 2
                    },
                    sourceChannels = (nextDet?.channels ?: 2).coerceAtLeast(1),
                    sampleRateHz = 48000,
                    bitrateKbps = curTitle.settings.effectiveAudioBitrateKbps(),
                    durationMs = nextDet?.durationMs?.takeIf { it > 0L } ?: curTitle.durationMs,
                    isDefault = curTitle.audioStreams.isEmpty()
                )
                app.updateProject { p ->
                    p.copy(videoTitles = p.videoTitles.map { t ->
                        if (t.id == titleId) t.copy(audioStreams = t.audioStreams + newStream, remuxEnabled = false) else t
                    })
                }
                refreshList()
            }
        }
        btnAddRef = btnAdd
        root.addView(btnAdd)

        refreshList()
        dialogRef = AlertDialog.Builder(ctx)
            .setTitle("Audio Tracks & Streams — ${title.titleName}")
            .setView(scroll)
            .setPositiveButton("Done", null)
            .create()
        dialogRef.show()
    }

    private fun showEditAudioStreamDialog(title: VideoTitle, streamIdx: Int, onSaved: () -> Unit) {
        val stream = title.audioStreams.getOrNull(streamIdx) ?: return
        val ctx = requireContext()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val scroll = ScrollView(ctx)
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        scroll.addView(layout)

        // Source stream picker
        val spSource = Spinner(ctx)
        val srcLabels = if (title.detectedAudioStreams.isNotEmpty()) {
            title.detectedAudioStreams.map {
                "0:a:${it.audioIndex} · ${it.codec} · ${it.channels}ch · ${it.sampleRateHz}Hz · ${DvdLanguages.displayNameFor(DvdLanguages.normalizeCode(it.language))}"
            }
        } else {
            listOf("0:a:0 (default)", "0:a:1", "0:a:2", "0:a:3", "0:a:4", "0:a:5", "0:a:6", "0:a:7")
        }
        val curSrcPos = if (title.detectedAudioStreams.isNotEmpty()) {
            title.detectedAudioStreams.indexOfFirst { it.audioIndex == stream.sourceStreamIndex }.coerceAtLeast(0)
        } else {
            stream.sourceStreamIndex.coerceIn(0, 7)
        }
        UiHelpers.bindStringListSpinner(spSource, srcLabels, curSrcPos)
        layout.addView(TextView(ctx).apply { text = "Source Audio Stream" })
        layout.addView(spSource)

        // Language picker + custom 2-letter ISO code
        val spLang = Spinner(ctx)
        val langIdx = DvdLanguages.indexOfCode(stream.language)
        UiHelpers.bindStringListSpinner(spLang, DvdLanguages.labelsForSpinner(), if (langIdx >= 0) langIdx else 0)
        val etCustomLang = EditText(ctx).apply {
            hint = "Optional custom ISO 639-1 code (e.g. pl, tr, sv)"
            if (langIdx < 0 && stream.language.isNotBlank()) setText(stream.language)
        }
        layout.addView(TextView(ctx).apply { text = "Audio Language (ISO 639-1)" })
        layout.addView(spLang)
        layout.addView(etCustomLang)

        // Output codec picker (annotated with FFmpeg encoder availability)
        val codecs = VideoAudioCodecOption.values()
        val codecLabels = codecs.map { opt ->
            val ffName = when (opt) {
                VideoAudioCodecOption.AC3 -> "ac3"
                VideoAudioCodecOption.MP2 -> "mp2"
                VideoAudioCodecOption.LPCM -> "pcm_dvd"
                VideoAudioCodecOption.DCA -> "dca"
            }
            if (availableEncoders.isNotEmpty() && ffName !in availableEncoders) {
                "${opt.label} [missing in FFmpeg]"
            } else opt.label
        }
        val spCodec = Spinner(ctx)
        UiHelpers.bindStringListSpinner(spCodec, codecLabels, stream.codecCode().coerceIn(0, codecs.lastIndex))
        layout.addView(TextView(ctx).apply { text = "Output Audio Codec" })
        layout.addView(spCodec)

        // Channels
        val chOptions = listOf("Stereo (2.0)", "Mono (1.0)", "Surround (5.1)")
        val chValues = intArrayOf(2, 1, 6)
        val spCh = Spinner(ctx)
        val curChPos = chValues.indexOf(stream.channels).takeIf { it >= 0 } ?: 0
        UiHelpers.bindStringListSpinner(spCh, chOptions, curChPos)
        layout.addView(TextView(ctx).apply { text = "Channels (Mono/Stereo -> 5.1 uses surround filter)" })
        layout.addView(spCh)

        // Bitrate
        val etBitrate = EditText(ctx).apply {
            hint = "Bitrate kbps (e.g. 192, 224, 384, 448, 768, 1536)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(stream.effectiveBitrateKbps().toString())
        }
        layout.addView(TextView(ctx).apply { text = "Bitrate (kbps, ignored for LPCM 48 kHz fixed)" })
        layout.addView(etBitrate)

        // Delay
        val etDelay = EditText(ctx).apply {
            hint = "Audio sync delay (ms, negative or positive)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(stream.delayMs.toString())
        }
        layout.addView(TextView(ctx).apply { text = "Sync Delay (ms)" })
        layout.addView(etDelay)

        val cbDefault = CheckBox(ctx).apply {
            text = "Set as default audio track"
            isChecked = stream.isDefault
        }
        layout.addView(cbDefault)

        layout.addView(TextView(ctx).apply {
            textSize = 12f
            text = "Sample rate is fixed at 48000 Hz for DVD-Video compliance."
        })

        AlertDialog.Builder(ctx)
            .setTitle("Edit Audio Track #${streamIdx + 1}")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                val customRaw = etCustomLang.text.toString().trim().lowercase(Locale.US)
                val chosenLang = if (customRaw.isNotEmpty()) {
                    if (!DvdLanguages.isValidCode(customRaw)) {
                        Toast.makeText(ctx, "Invalid ISO 639-1 code '$customRaw' (use 2 lowercase letters).", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    customRaw
                } else {
                    DvdLanguages.COMMON_LANGUAGES.getOrElse(spLang.selectedItemPosition) { DvdLanguages.COMMON_LANGUAGES.first() }.code
                }

                val srcIndex = if (title.detectedAudioStreams.isNotEmpty()) {
                    title.detectedAudioStreams.getOrNull(spSource.selectedItemPosition)?.audioIndex ?: 0
                } else spSource.selectedItemPosition
                val det = title.detectedAudioStreams.firstOrNull { it.audioIndex == srcIndex }
                val chosenCodec = codecs.getOrElse(spCodec.selectedItemPosition) { VideoAudioCodecOption.AC3 }
                val rawCh = chValues.getOrElse(spCh.selectedItemPosition) { 2 }
                val chosenCh = if ((chosenCodec == VideoAudioCodecOption.MP2 || chosenCodec == VideoAudioCodecOption.LPCM) && rawCh > 2) {
                    Toast.makeText(ctx, "${chosenCodec.label} supports mono/stereo only; clamped to 2.0.", Toast.LENGTH_SHORT).show()
                    2
                } else rawCh
                val defaultKbps = when (chosenCodec) {
                    VideoAudioCodecOption.LPCM -> if (chosenCh <= 1) 768 else 1536
                    VideoAudioCodecOption.DCA -> 768
                    else -> 224
                }
                val chosenKbps = when (chosenCodec) {
                    VideoAudioCodecOption.LPCM -> defaultKbps
                    VideoAudioCodecOption.AC3 -> (etBitrate.text.toString().toIntOrNull() ?: defaultKbps).coerceIn(128, 448)
                    VideoAudioCodecOption.MP2 -> (etBitrate.text.toString().toIntOrNull() ?: defaultKbps).coerceIn(128, 384)
                    VideoAudioCodecOption.DCA -> (etBitrate.text.toString().toIntOrNull() ?: defaultKbps).coerceIn(384, 1536)
                }
                val delayMs = (etDelay.text.toString().toIntOrNull() ?: 0).coerceIn(-10_000, 10_000)

                val updated = stream.copy(
                    sourceStreamIndex = srcIndex,
                    originalCodec = det?.codec ?: stream.originalCodec,
                    sourceChannels = det?.channels?.coerceAtLeast(1) ?: stream.sourceChannels,
                    language = chosenLang,
                    codec = chosenCodec.label,
                    channels = chosenCh,
                    sampleRateHz = 48000,
                    bitrateKbps = chosenKbps,
                    delayMs = delayMs,
                    durationMs = det?.durationMs?.takeIf { it > 0L } ?: stream.durationMs,
                    isDefault = cbDefault.isChecked || stream.isDefault
                )

                app.updateProject { p ->
                    p.copy(videoTitles = p.videoTitles.map { t ->
                        if (t.id == title.id) {
                            val list = t.audioStreams.mapIndexed { i, s ->
                                when {
                                    i == streamIdx -> updated
                                    cbDefault.isChecked -> s.copy(isDefault = false)
                                    else -> s
                                }
                            }
                            t.copy(audioStreams = list, remuxEnabled = false)
                        } else t
                    })
                }
                onSaved()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private class TitlesAdapter(
        private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
        private val onRename: (VideoTitle) -> Unit,
        private val onToggleRemux: (VideoTitle) -> Unit,
        private val onEditStreams: (VideoTitle) -> Unit,
        private val onDelete: (Int) -> Unit,
        private val getSubtitleCount: (String) -> Int,
        private val getChapterCount: (String) -> Int,
        private val getTargetDefaults: () -> com.example.domain.VideoConversionSettings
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
            val subs = getSubtitleCount(item.id)
            val chaps = getChapterCount(item.id)
            val srcMissing = item.sourceUri.isBlank() && (item.localCachedPath.isBlank() || !File(item.localCachedPath).exists())
            holder.nameTxt.text = "Title ${item.titleNumber}: ${item.titleName}" + if (srcMissing) " [MISSING]" else ""
            holder.nameTxt.setOnClickListener { onRename(item) }
            val sarDar = if (item.sourceDar.isNotBlank()) " · DAR ${item.sourceDar}" else ""
            holder.metaTxt.text = "${item.width}×${item.height}$sarDar · ${Formatters.formatDurationShort(item.durationMs)} · ${Formatters.formatBytes(item.fileSizeBytes)}\nAudio: ${item.audioStreams.size}/8 · Subs: $subs/32 · Ch: $chaps/99"
            val targetDefaults = getTargetDefaults()
            val targetAspectShort = if (targetDefaults.aspectCode() == 1) "4:3" else "16:9"
            val aspectMatches = item.sourceDar.isNotBlank() && item.sourceDar.startsWith(targetAspectShort)
            val stdMatches = if (targetDefaults.standard.code == 1) {
                item.height == 576 && kotlin.math.abs(item.fps - 25.0) < 0.25
            } else {
                item.height == 480 && (kotlin.math.abs(item.fps - 29.97) < 0.25 || kotlin.math.abs(item.fps - 23.976) < 0.25)
            }
            val isMpeg1 = item.isMpeg1Video
            val isMpeg2 = item.isMpeg2Video
            val isDvdFormat = item.isDvdFormatFile
            val canOfferRemux = !isMpeg1 && item.remuxCompatible &&
                (if (isDvdFormat && isMpeg2) stdMatches && item.audioStreams.size <= 1 else (aspectMatches && stdMatches && item.audioStreams.size <= 1 &&
                targetDefaults.resolutionProfile == com.example.domain.ResolutionProfile.FULL_D1 &&
                targetDefaults.effectiveFitMode() == com.example.domain.VideoFitMode.PAD &&
                !targetDefaults.twoPass && !targetDefaults.audioNormalize && targetDefaults.scanModeCode() == 0))
            holder.remuxBadge.text = when {
                isMpeg1 -> holder.itemView.context.getString(R.string.mpeg1_transcode_badge)
                item.remuxEnabled && canOfferRemux -> if (isDvdFormat && isMpeg2) holder.itemView.context.getString(R.string.mpeg2_keep_badge) else "Remux copy (${targetDefaults.standard.name} $targetAspectShort)"
                canOfferRemux -> if (isDvdFormat && isMpeg2) "MPEG-2 DVD detected · Click to keep (no re-encoding)" else "Compliant · Click to Remux (${targetDefaults.standard.name} $targetAspectShort)"
                else -> "Transcode -> ${targetDefaults.standard.name} ${targetDefaults.resolutionProfile.widthFor(targetDefaults.standard)}×${targetDefaults.resolutionProfile.heightFor(targetDefaults.standard)} ($targetAspectShort · ${targetDefaults.effectiveFitMode().label} · ${item.audioStreams.size} audio)"
            }
            holder.remuxBadge.setOnClickListener { onToggleRemux(item) }
            holder.streamsBtn.contentDescription = holder.itemView.context.getString(R.string.cd_audio_tracks)
            holder.streamsBtn.setOnClickListener { onEditStreams(item) }
            holder.deleteBtn.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onDelete(pos)
            }
            holder.dragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onStartDrag(holder)
                false
            }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        internal fun removeAudioTrackAt(
            streams: List<VideoAudioStream>,
            indexToRemove: Int
        ): List<VideoAudioStream> {
            if (streams.size <= 1 || indexToRemove !in streams.indices) return streams
            val remaining = streams.filterIndexed { i, _ -> i != indexToRemove }
            return if (remaining.none { it.isDefault } && remaining.isNotEmpty()) {
                remaining.mapIndexed { i, s -> s.copy(isDefault = i == 0) }
            } else {
                remaining
            }
        }
    }
}
