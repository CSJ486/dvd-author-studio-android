package com.example.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.*
import com.example.nativebridge.DvdCore
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch

class VideoSettingsTabFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.tab_video_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val spCap = view.findViewById<Spinner>(R.id.sp_vs_capacity)
        val etCustomMb = view.findViewById<EditText>(R.id.et_vs_custom_mb)
        val pbCap = view.findViewById<ProgressBar>(R.id.pb_vs_capacity)
        val tvCap = view.findViewById<TextView>(R.id.tv_vs_capacity_summary)
        val spOutMode = view.findViewById<Spinner>(R.id.sp_vs_output_mode)
        val spStd = view.findViewById<Spinner>(R.id.sp_vs_standard)
        val rgAspect = view.findViewById<RadioGroup>(R.id.rg_vs_aspect)
        val rb169 = view.findViewById<RadioButton>(R.id.rb_vs_16_9)
        val rb43 = view.findViewById<RadioButton>(R.id.rb_vs_4_3)
        val spRes = view.findViewById<Spinner>(R.id.sp_vs_resolution)
        val cbAutoFit = view.findViewById<CheckBox>(R.id.cb_vs_autofit)
        val etVideoKbps = view.findViewById<EditText>(R.id.et_vs_video_kbps)
        val spRateMode = view.findViewById<Spinner>(R.id.sp_vs_rate_mode)
        val cbTwoPass = view.findViewById<CheckBox>(R.id.cb_vs_twopass)
        val spScan = view.findViewById<Spinner>(R.id.sp_vs_scan_mode)
        val tvInterlaceInfo = view.findViewById<TextView>(R.id.tv_vs_interlace_info)
        val cbDeint = view.findViewById<CheckBox>(R.id.cb_vs_deinterlace)
        val cbPulldown = view.findViewById<CheckBox>(R.id.cb_vs_pulldown)
        val cbPalSpeedup = view.findViewById<CheckBox>(R.id.cb_vs_pal_speedup)
        val cbRemux = view.findViewById<CheckBox>(R.id.cb_vs_remux)
        val spAudCodec = view.findViewById<Spinner>(R.id.sp_vs_audio_codec)
        val spAudCh = view.findViewById<Spinner>(R.id.sp_vs_audio_channels)
        val spAudKbps = view.findViewById<Spinner>(R.id.sp_vs_audio_kbps)
        val tvLpcmInfo = view.findViewById<TextView>(R.id.tv_vs_lpcm_info)
        val tvAudHint = view.findViewById<TextView>(R.id.tv_vs_audio_hint)
        val cbAudNorm = view.findViewById<CheckBox>(R.id.cb_vs_audio_norm)

        UiHelpers.bindStringListSpinner(spCap, DiscCapacityPreset.values().map { it.label })
        UiHelpers.bindStringListSpinner(spOutMode, BuildOutputMode.values().map { it.label })
        UiHelpers.bindSpinner(spStd, R.array.tv_standards)
        UiHelpers.bindStringListSpinner(spRes, ResolutionProfile.values().map { it.label })
        UiHelpers.bindStringListSpinner(spRateMode, listOf("VBR (Variable)", "CBR (Constant)"))
        UiHelpers.bindSpinner(spScan, R.array.scan_modes)
        UiHelpers.bindStringListSpinner(spAudCodec, VideoAudioCodecOption.values().map { it.label })
        UiHelpers.bindSpinner(spAudCh, R.array.audio_channel_layouts)
        val stdAKbpsList = listOf(192, 224, 256, 384, 448)
        val dcaKbpsList = listOf(768, 1536)
        var currentAKbpsList = stdAKbpsList
        var activeIsDca = false
        UiHelpers.bindStringListSpinner(spAudKbps, stdAKbpsList.map { "$it kbps" })

        fun updateAudioUiVisibility(preferredKbps: Int? = null) {
            val codec = VideoAudioCodecOption.values().getOrElse(spAudCodec.selectedItemPosition) { VideoAudioCodecOption.AC3 }
            val isLpcm = codec == VideoAudioCodecOption.LPCM
            val isDca = codec == VideoAudioCodecOption.DCA
            spAudKbps.visibility = if (isLpcm) View.GONE else View.VISIBLE
            tvLpcmInfo.visibility = if (isLpcm) View.VISIBLE else View.GONE

            if (!isLpcm && isDca != activeIsDca) {
                activeIsDca = isDca
                currentAKbpsList = if (isDca) dcaKbpsList else stdAKbpsList
                UiHelpers.bindStringListSpinner(spAudKbps, currentAKbpsList.map { "$it kbps" })
                val target = preferredKbps ?: if (isDca) 768 else 224
                val idx = currentAKbpsList.indexOf(target).takeIf { it >= 0 } ?: 0
                spAudKbps.setSelection(idx)
            } else if (!isLpcm && preferredKbps != null) {
                val idx = currentAKbpsList.indexOf(preferredKbps)
                if (idx >= 0) spAudKbps.setSelection(idx)
            }

            val chLabel = spAudCh.selectedItem?.toString().orEmpty()
            val isSurround51 = chLabel.contains("5.1")
            if (isLpcm) {
                tvLpcmInfo.text = if (chLabel.contains("Mono")) {
                    getString(R.string.vs_lpcm_fixed_info_mono)
                } else {
                    getString(R.string.vs_lpcm_fixed_info_stereo)
                }
            }

            val hints = mutableListOf<String>()
            if (isDca) hints.add(getString(R.string.vs_dca_info))
            if ((codec == VideoAudioCodecOption.AC3 || isDca) && isSurround51) {
                hints.add(getString(R.string.vs_surround_upmix_info))
            }
            if (hints.isEmpty()) {
                tvAudHint.visibility = View.GONE
            } else {
                tvAudHint.visibility = View.VISIBLE
                tvAudHint.text = hints.joinToString("\n")
            }
        }

        val audioListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updateAudioUiVisibility()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        spAudCodec.onItemSelectedListener = audioListener
        spAudCh.onItemSelectedListener = audioListener

        spCap.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val preset = DiscCapacityPreset.values().getOrElse(pos) { DiscCapacityPreset.DVD_5 }
                etCustomMb.visibility = if (preset == DiscCapacityPreset.CUSTOM) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        fun updateInterlaceInfo() {
            val scanCode = spScan.selectedItemPosition.coerceIn(0, 2)
            val stdCode = if (spStd.selectedItemPosition == 1) 1 else 0
            val titleFps = app.project.value.videoTitles.firstOrNull()?.fps
                ?: if (stdCode == 1) 25.0 else 29.97
            val desc = DvdCore.describeInterlaceFilter(stdCode, titleFps, scanCode, cbDeint.isChecked)
            if (desc.isBlank()) {
                tvInterlaceInfo.visibility = View.GONE
            } else {
                tvInterlaceInfo.visibility = View.VISIBLE
                tvInterlaceInfo.text = desc
            }
        }

        val interlaceListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updateInterlaceInfo()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        spScan.onItemSelectedListener = interlaceListener
        spStd.onItemSelectedListener = interlaceListener
        cbDeint.setOnCheckedChangeListener { _, _ -> updateInterlaceInfo() }

        fun collectSettingsFromUi(base: VideoConversionSettings): VideoConversionSettings {
            val std = if (spStd.selectedItemPosition == 1) TvStandard.PAL else TvStandard.NTSC
            val res = ResolutionProfile.values().getOrElse(spRes.selectedItemPosition) { ResolutionProfile.FULL_D1 }
            val aCodec = VideoAudioCodecOption.values().getOrElse(spAudCodec.selectedItemPosition) { VideoAudioCodecOption.AC3 }
            val chLayout = spAudCh.selectedItem?.toString() ?: "Stereo (2.0)"
            val aKbps = if (aCodec == VideoAudioCodecOption.LPCM) {
                if (chLayout.contains("Mono")) 768 else 1536
            } else {
                val fallback = if (aCodec == VideoAudioCodecOption.DCA) 768 else 224
                currentAKbpsList.getOrElse(spAudKbps.selectedItemPosition) { fallback }
            }
            return base.copy(
                standard = std,
                aspectRatio = if (rb43.isChecked) "4:3" else "16:9",
                resolutionProfile = res,
                autoFitBitrate = cbAutoFit.isChecked,
                videoBitrateKbps = (etVideoKbps.text.toString().toIntOrNull() ?: 4500).coerceIn(1500, 9000),
                rateControlMode = if (spRateMode.selectedItemPosition == 1) "CBR" else "VBR",
                twoPass = cbTwoPass.isChecked,
                scanMode = spScan.selectedItem?.toString() ?: "Progressive",
                deinterlace = cbDeint.isChecked,
                pulldown23976 = cbPulldown.isChecked,
                palSpeedup4Pct = cbPalSpeedup.isChecked,
                preferRemux = cbRemux.isChecked,
                audioCodec = aCodec.label,
                audioChannelLayout = chLayout,
                audioBitrateKbps = aKbps,
                audioNormalize = cbAudNorm.isChecked
            )
        }

        view.findViewById<Button>(R.id.btn_vs_apply).setOnClickListener {
            val capPreset = DiscCapacityPreset.values().getOrElse(spCap.selectedItemPosition) { DiscCapacityPreset.DVD_5 }
            val customBytes = if (capPreset == DiscCapacityPreset.CUSTOM) {
                (etCustomMb.text.toString().toLongOrNull() ?: 4482L).coerceAtLeast(700L) * 1024L * 1024L
            } else capPreset.sizeBytes
            val outMode = BuildOutputMode.values().getOrElse(spOutMode.selectedItemPosition) { BuildOutputMode.BOTH }
            val updatedSettings = collectSettingsFromUi(app.project.value.videoDefaults)
            app.updateProject { p ->
                p.copy(
                    capacityPreset = capPreset,
                    customCapacityBytes = customBytes,
                    outputMode = outMode,
                    videoDefaults = updatedSettings,
                    videoTitles = p.videoTitles.map { t -> t.copy(settings = updatedSettings) }
                )
            }
            Toast.makeText(requireContext(), "DVD-Video settings applied", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<Button>(R.id.btn_vs_save_preset).setOnClickListener {
            val input = EditText(requireContext()).apply { hint = "Preset name (e.g. Cinema 16:9 HQ)" }
            AlertDialog.Builder(requireContext())
                .setTitle("Save Conversion Preset")
                .setView(input)
                .setPositiveButton("Save") { _, _ ->
                    val name = input.text.toString().trim().ifEmpty { "Custom Preset" }
                    val settings = collectSettingsFromUi(app.project.value.videoDefaults).copy(presetName = name)
                    app.repository.saveConversionPreset(SavedConversionPreset(name = name, settings = settings))
                    Toast.makeText(requireContext(), "Saved preset '$name'", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }

        view.findViewById<Button>(R.id.btn_vs_load_preset).setOnClickListener {
            val saved = app.repository.getSavedPresets()
            if (saved.isEmpty()) {
                Toast.makeText(requireContext(), "No saved conversion presets yet.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val names = saved.map { it.name }.toTypedArray()
            AlertDialog.Builder(requireContext())
                .setTitle("Load Saved Preset")
                .setItems(names) { _, idx ->
                    val chosen = saved[idx].settings
                    app.updateProject { p ->
                        p.copy(videoDefaults = chosen, videoTitles = p.videoTitles.map { it.copy(settings = chosen) })
                    }
                    Toast.makeText(requireContext(), "Loaded '${names[idx]}'", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                val d = proj.videoDefaults
                spCap.setSelection(proj.capacityPreset.ordinal)
                spOutMode.setSelection(proj.outputMode.ordinal)
                spStd.setSelection(d.standard.code)
                rgAspect.check(if (d.aspectRatio.startsWith("4:3")) R.id.rb_vs_4_3 else R.id.rb_vs_16_9)
                spRes.setSelection(d.resolutionProfile.ordinal)
                cbAutoFit.isChecked = d.autoFitBitrate
                if (!etVideoKbps.hasFocus()) etVideoKbps.setText(d.videoBitrateKbps.toString())
                cbTwoPass.isChecked = d.twoPass
                spRateMode.setSelection(if (d.rateControlMode.equals("CBR", ignoreCase = true)) 1 else 0)
                spScan.setSelection(
                    when {
                        d.scanMode.contains("TFF", ignoreCase = true) -> 1
                        d.scanMode.contains("BFF", ignoreCase = true) -> 2
                        else -> 0
                    }
                )
                cbDeint.isChecked = d.deinterlace
                updateInterlaceInfo()
                cbPulldown.isChecked = d.pulldown23976
                cbPalSpeedup.isChecked = d.palSpeedup4Pct
                cbRemux.isChecked = d.preferRemux
                spAudCodec.setSelection(d.audioCodecCode())
                spAudCh.setSelection(
                    when {
                        d.audioChannelLayout.contains("Mono") -> 1
                        d.audioChannelLayout.contains("5.1") -> 2
                        else -> 0
                    }
                )
                updateAudioUiVisibility(preferredKbps = d.audioBitrateKbps)
                cbAudNorm.isChecked = d.audioNormalize

                val totalSec = proj.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(0.0) }
                val est = DvdCore.calculateCapacity(
                    proj.capacityPreset.coreCode,
                    proj.customCapacityBytes,
                    totalSec,
                    d.effectiveAudioBitrateKbps(),
                    if (proj.subtitles.isNotEmpty()) 32 else 0,
                    0L,
                    if (d.autoFitBitrate) 0 else d.videoBitrateKbps
                )
                val pct = (est.fillRatio * 100.0).toInt().coerceIn(0, 100)
                pbCap.progress = pct
                tvCap.text = "Est: ${Formatters.formatBytes(est.estimatedBytes)} / ${Formatters.formatBytes(est.discBytes)} ($pct%) · Auto bitrate: ${est.recommendedVideoKbps} kbps"
            }
        }
    }
}
