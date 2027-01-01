package com.example.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.ChapterEntry
import com.example.domain.SlideshowProjectSpec
import com.example.domain.VideoTitle
import com.example.nativebridge.DvdCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SlideshowFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container

    private val pickPhotosLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            uris.forEach { uri ->
                runCatching {
                    requireContext().contentResolver.takePersistableUriPermission(
                        uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            app.updateProject { p ->
                p.copy(slideshow = p.slideshow.copy(imageUris = uris.map { it.toString() }))
            }
        }

    private val pickMusicLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            app.updateProject { p ->
                p.copy(slideshow = p.slideshow.copy(backgroundMusicUri = uri.toString()))
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_slideshow, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val etTitle = view.findViewById<EditText>(R.id.et_slide_title)
        val etSeconds = view.findViewById<EditText>(R.id.et_slide_seconds)
        val tvSummary = view.findViewById<TextView>(R.id.tv_slide_summary)
        val tvStatus = view.findViewById<TextView>(R.id.tv_slide_status)
        val btnBuild = view.findViewById<Button>(R.id.btn_slide_build_and_add)

        view.findViewById<Button>(R.id.btn_slide_pick_photos).setOnClickListener {
            pickPhotosLauncher.launch(arrayOf("image/*"))
        }

        view.findViewById<Button>(R.id.btn_slide_pick_music).setOnClickListener {
            pickMusicLauncher.launch(arrayOf("audio/*"))
        }

        btnBuild.setOnClickListener {
            val proj = app.project.value
            val imgs = proj.slideshow.imageUris
            if (imgs.isEmpty()) {
                Toast.makeText(requireContext(), "Pick at least 1 photo first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (app.toolRunner.inventory().ffmpeg == null) {
                com.example.ui.UiHelpers.showErrorDialog(
                    requireContext(),
                    "FFmpeg Binary Missing",
                    "Cause: Required native executable (libffmpeg.so) is missing from the app package.\nFix: Reinstall the complete APK matching your device ABI."
                )
                return@setOnClickListener
            }
            val rawSeconds = etSeconds.text.toString().trim()
            val parsedSeconds = rawSeconds.toDoubleOrNull()
            if (rawSeconds.isNotEmpty() && (parsedSeconds == null || !parsedSeconds.isFinite() || parsedSeconds < 1.0 || parsedSeconds > 30.0)) {
                Toast.makeText(requireContext(), "Enter a duration between 1 and 30 seconds per photo.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val secPerPhoto = (parsedSeconds ?: 4.0).coerceIn(1.0, 30.0)
            val titleName = etTitle.text.toString().trim().ifEmpty { "Photo Slideshow" }
            btnBuild.isEnabled = false
            tvStatus.text = "Preparing photos and concat playlist..."

            viewLifecycleOwner.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    val slideDir = File(app.repository.tempDir, "slideshow_${System.currentTimeMillis()}").apply { mkdirs() }
                    try {
                        val copiedPhotos = imgs.mapIndexed { idx, uriStr ->
                            app.storage.resolveOrCopyToWorkFile(uriStr, slideDir, "slide_${idx + 1}.jpg")
                        }
                        val concatFile = File(slideDir, "slides.ffconcat")
                        val sb = StringBuilder("ffconcat version 1.0\n")
                        copiedPhotos.forEach { f ->
                            val escaped = f.absolutePath.replace("'", "'\\''")
                            sb.append("file '").append(escaped).append("'\n")
                            sb.append("duration ").append(secPerPhoto).append("\n")
                        }
                        val lastEscaped = copiedPhotos.last().absolutePath.replace("'", "'\\''")
                        sb.append("file '").append(lastEscaped).append("'\n")
                        concatFile.writeText(sb.toString(), Charsets.UTF_8)

                        val audioPath = if (proj.slideshow.backgroundMusicUri.isNotBlank()) {
                            app.storage.resolveOrCopyToWorkFile(proj.slideshow.backgroundMusicUri, slideDir, "slide_music.audio").absolutePath
                        } else ""

                        val outMpg = File(app.repository.outputDir, "${titleName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.mpg")
                        val totalSec = copiedPhotos.size * secPerPhoto
                        val std = proj.videoDefaults.standard
                        val args = DvdCore.buildSlideshowArgs(
                            concatFile.absolutePath,
                            audioPath,
                            outMpg.absolutePath,
                            std.code,
                            proj.videoDefaults.aspectCode(),
                            proj.videoDefaults.videoBitrateKbps,
                            totalSec
                        )
                        val execRes = app.toolRunner.runFfmpegWithProgress(args, (totalSec * 1000).toLong(), std) { pct, line ->
                            tvStatus.post { tvStatus.text = "$pct% · $line" }
                        }
                        Result.success(Triple(execRes, outMpg, (totalSec * 1000).toLong()))
                    } catch (t: Throwable) {
                        Result.failure(t)
                    } finally {
                        runCatching { slideDir.deleteRecursively() }
                    }
                }

                if (!isAdded) return@launch
                btnBuild.isEnabled = true
                result.onFailure { t ->
                    val diag = com.example.service.BuildDiagnostics.formatThrowable("Slideshow '$titleName'", t)
                    tvStatus.text = diag
                    com.example.ui.UiHelpers.showErrorDialog(requireContext(), "Slideshow Build Failed", diag)
                }.onSuccess { (execRes, outMpg, durMs) ->
                    if (execRes.exitCode == 0 && outMpg.exists()) {
                        val cur = app.project.value
                        val nextNum = cur.videoTitles.size + 1
                        val title = VideoTitle(
                            titleNumber = nextNum,
                            titleName = titleName,
                            fileName = outMpg.name,
                            sourceUri = outMpg.absolutePath,
                            localCachedPath = outMpg.absolutePath,
                            durationMs = durMs,
                            fileSizeBytes = outMpg.length(),
                            width = cur.videoDefaults.standard.width,
                            height = cur.videoDefaults.standard.height,
                            fps = cur.videoDefaults.standard.fps,
                            sourceVideoCodec = "mpeg2video",
                            sourceAudioCodec = "ac3",
                            sourceAudioRateHz = 48000,
                            remuxCompatible = true,
                            remuxEnabled = true,
                            isSlideshow = true,
                            settings = cur.videoDefaults
                        )
                        app.updateProject { p ->
                            p.copy(
                                slideshow = SlideshowProjectSpec(titleName, imgs, secPerPhoto, proj.slideshow.backgroundMusicUri),
                                videoTitles = p.videoTitles + title,
                                chapters = p.chapters + ChapterEntry(titleId = title.id, name = "Chapter 1", timestampMs = 0L)
                            )
                        }
                        tvStatus.text = "Slideshow rendered (${outMpg.name}) and added as Title #$nextNum!"
                        Toast.makeText(requireContext(), "Added slideshow as Title #$nextNum", Toast.LENGTH_SHORT).show()
                    } else {
                        val diag = com.example.service.BuildDiagnostics.formatToolFailure(
                            toolName = "ffmpeg",
                            contextLabel = "Slideshow '$titleName'",
                            exitCode = execRes.exitCode,
                            stderr = execRes.stderr,
                            stdout = execRes.stdout
                        )
                        tvStatus.text = diag
                        com.example.ui.UiHelpers.showErrorDialog(requireContext(), "Slideshow Render Failed", diag)
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                val s = proj.slideshow
                if (!etTitle.hasFocus() && etTitle.text.toString() != s.titleName) etTitle.setText(s.titleName)
                val musicTxt = if (s.backgroundMusicUri.isBlank()) "No background audio" else "Background music attached"
                tvSummary.text = "${s.imageUris.size} photo(s) · $musicTxt"
            }
        }
    }
}
