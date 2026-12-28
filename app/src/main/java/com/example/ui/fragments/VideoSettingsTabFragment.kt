package com.example.ui.fragments

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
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
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.domain.*
import com.example.nativebridge.DvdCore
import com.example.nativebridge.FfmpegCapabilities
import com.example.ui.UiHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VideoSettingsTabFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var isUpdatingUi = false
    private var capabilities: FfmpegCapabilities = FfmpegCapabilities()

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
        val rb43 = view.findViewById<RadioButton>(R.id.rb_vs_4_3)
        val spFitMode = view.findViewById<Spinner>(R.id.sp_vs_fit_mode)
        val tvStretchWarn = view.findViewById<TextView>(R.id.tv_vs_stretch_warn)
        val spRes = view.findViewById<Spinner>(R.id.sp_vs_resolution)
        val cbAutoFit = view.findViewById<CheckBox>(R.id.cb_vs_autofit)
        val etVideoKbps = view.findViewById<EditText>(R.id.et_vs_video_kbps)
        val etMinKbps = view.findViewById<EditText>(R.id.et_vs_min_kbps)
        val etMaxKbps = view.findViewById<EditText>(R.id.et_vs_max_kbps)
        val tvBitrateHint = view.findViewById<TextView>(R.id.tv_vs_bitrate_hint)
        val spRateMode = view.findViewById<Spinner>(R.id.sp_vs_rate_mode)
        val cbTwoPass = view.findViewById<CheckBox>(R.id.cb_vs_twopass)
        val spScan = view.findViewById<Spinner>(R.id.sp_vs_scan_mode)
        val tvInterlaceInfo = view.findViewById<TextView>(R.id.tv_vs_interlace_info)
        val cbDeint = view.findViewById<CheckBox>(R.id.cb_vs_deinterlace)
        val cbPulldown = view.findViewById<CheckBox>(R.id.cb_vs_pulldown)
        val cbPalSpeedup = view.findViewById<CheckBox>(R.id.cb_vs_pal_speedup)
        val cbRemux = view.findViewById<CheckBox>(R.id.cb_vs_remux)
        val spAudPreset = view.findViewById<Spinner>(R.id.sp_vs_audio_preset)
        val spAudCodec = view.findViewById<Spinner>(R.id.sp_vs_audio_codec)
        val spAudCh = view.findViewById<Spinner>(R.id.sp_vs_audio_channels)
        val spAudKbps = view.findViewById<Spinner>(R.id.sp_vs_audio_kbps)
        val tvLpcmInfo = view.findViewById<TextView>(R.id.tv_vs_lpcm_info)
        val tvAudHint = view.findViewById<TextView>(R.id.tv_vs_audio_hint)
        val tvEncoderNote = view.findViewById<TextView>(R.id.tv_vs_encoder_note)
        val cbAudNorm = view.findViewById<CheckBox>(R.id.cb_vs_audio_norm)

        UiHelpers.bindStringListSpinner(spCap, DiscCapacityPreset.values().map { it.label })
        UiHelpers.bindStringListSpinner(spOutMode, BuildOutputMode.values().map { it.label })
        UiHelpers.bindSpinner(spStd, R.array.tv_standards)
        UiHelpers.bindStringListSpinner(spFitMode, VideoFitMode.values().map { it.label })
        UiHelpers.bindStringListSpinner(spRes, ResolutionProfile.values().map { it.label })
        UiHelpers.bindStringListSpinner(spRateMode, listOf("VBR (Variable)", "CBR (Constant)"))
        UiHelpers.bindSpinner(spScan, R.array.scan_modes)
        UiHelpers.bindStringListSpinner(spAudPreset, VideoAudioPreset.values().map { it.label })
        UiHelpers.bindStringListSpinner(spAudCodec, VideoAudioCodecOption.values().map { it.label })
        UiHelpers.bindSpinner(spAudCh, R.array.audio_channel_layouts)

        val stdAKbpsList = listOf(128, 192, 224, 256, 384, 448)
        val mp2AKbpsList = listOf(128, 192, 224, 256, 320, 384)
        val dcaKbpsList = listOf(384, 768, 1536)
        var currentAKbpsList = stdAKbpsList
        var activeAudioBitrateProfile = "ac3"
        UiHelpers.bindStringListSpinner(spAudKbps, stdAKbpsList.map { "$it kbps" })

        fun updateFitModeWarning() {
            val fit = VideoFitMode.values().getOrElse(spFitMode.selectedItemPosition) { VideoFitMode.PAD }
            tvStretchWarn.visibility = if (fit == VideoFitMode.STRETCH) View.VISIBLE else View.GONE
        }

        fun updateBitrateAndStandardControls() {
            val isPal = spStd.selectedItemPosition == 1
            val isCbr = spRateMode.selectedItemPosition == 1
            val autoFit = cbAutoFit.isChecked
            etVideoKbps.isEnabled = !autoFit
            etMinKbps.isEnabled = !isCbr
            etMaxKbps.isEnabled = !isCbr
            cbTwoPass.isEnabled = !isCbr
            cbPulldown.isEnabled = !isPal
            cbPalSpeedup.isEnabled = isPal

            val hints = mutableListOf<String>()
            if (autoFit) hints.add(getString(R.string.vs_autofit_bitrate_hint))
            if (isCbr) hints.add(getString(R.string.vs_cbr_twopass_note))
            val rawTarget = etVideoKbps.text.toString().toIntOrNull()
            val rawMin = etMinKbps.text.toString().toIntOrNull()
            val rawMax = etMaxKbps.text.toString().toIntOrNull()
            if (!autoFit && rawTarget != null && rawTarget > 9800) {
                hints.add("Error: Target bitrate ($rawTarget kbps) exceeds 9800 kbps DVD limit.")
            }
            if (!isCbr && rawMax != null && rawMax > 9800) {
                hints.add("Error: Max bitrate ($rawMax kbps) exceeds 9800 kbps DVD limit.")
            }
            if (!autoFit && !isCbr && rawTarget != null && rawMin != null && rawMin > rawTarget) {
                hints.add("Warning: Min bitrate ($rawMin kbps) exceeds target ($rawTarget kbps); will clamp.")
            }
            if (hints.isEmpty()) {
                tvBitrateHint.visibility = View.GONE
            } else {
                tvBitrateHint.visibility = View.VISIBLE
                tvBitrateHint.text = hints.joinToString("\n")
            }
        }

        fun updateEncoderAvailabilityNote() {
            val encs = capabilities.encoders
            val filters = capabilities.filters
            val notes = mutableListOf<String>()
            if (encs.isNotEmpty()) {
                val missing = mutableListOf<String>()
                if ("ac3" !in encs) missing.add("AC-3 (ac3)")
                if ("mp2" !in encs) missing.add("MP2 (mp2)")
                if ("pcm_dvd" !in encs) missing.add("LPCM (pcm_dvd)")
                if ("dca" !in encs) missing.add("DCA/DTS (dca)")
                if (missing.isNotEmpty()) {
                    notes.add(getString(R.string.vs_encoder_missing_note, missing.joinToString(", ")))
                }
            }
            if (filters.isNotEmpty()) {
                val missingFilters = listOf("loudnorm", "tinterlace", "bwdif", "surround").filter { it !in filters }
                if (missingFilters.isNotEmpty()) {
                    notes.add("Unavailable FFmpeg filter(s): ${missingFilters.joinToString(", ")}.")
                }
            }
            if (notes.isEmpty()) {
                tvEncoderNote.visibility = View.GONE
            } else {
                tvEncoderNote.visibility = View.VISIBLE
                tvEncoderNote.text = notes.joinToString("\n")
            }
        }

        fun updateAudioUiVisibility(preferredKbps: Int? = null) {
            val codec = VideoAudioCodecOption.values().getOrElse(spAudCodec.selectedItemPosition) { VideoAudioCodecOption.AC3 }
            val isLpcm = codec == VideoAudioCodecOption.LPCM
            val isMp2 = codec == VideoAudioCodecOption.MP2
            val isDca = codec == VideoAudioCodecOption.DCA
            spAudKbps.visibility = if (isLpcm) View.GONE else View.VISIBLE
            tvLpcmInfo.visibility = if (isLpcm) View.VISIBLE else View.GONE

            val targetProfile = when (codec) {
                VideoAudioCodecOption.DCA -> "dca"
                VideoAudioCodecOption.MP2 -> "mp2"
                else -> "ac3"
            }
            if (!isLpcm && targetProfile != activeAudioBitrateProfile) {
                activeAudioBitrateProfile = targetProfile
                currentAKbpsList = when (codec) {
                    VideoAudioCodecOption.DCA -> dcaKbpsList
                    VideoAudioCodecOption.MP2 -> mp2AKbpsList
                    else -> stdAKbpsList
                }
                val prevUpdating = isUpdatingUi
                isUpdatingUi = true
                try {
                    UiHelpers.bindStringListSpinner(spAudKbps, currentAKbpsList.map { "$it kbps" })
                    val target = preferredKbps ?: if (isDca) 768 else 224
                    val idx = currentAKbpsList.indexOf(target).takeIf { it >= 0 }
                        ?: currentAKbpsList.indexOfFirst { it >= target }.takeIf { it >= 0 }
                        ?: (currentAKbpsList.lastIndex)
                    spAudKbps.setSelection(idx.coerceAtLeast(0))
                } finally {
                    isUpdatingUi = prevUpdating
                }
            } else if (!isLpcm && preferredKbps != null) {
                val idx = currentAKbpsList.indexOf(preferredKbps)
                if (idx >= 0) {
                    val prevUpdating = isUpdatingUi
                    isUpdatingUi = true
                    try {
                        spAudKbps.setSelection(idx)
                    } finally {
                        isUpdatingUi = prevUpdating
                    }
                }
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
            val presetEnum = VideoAudioPreset.values().getOrElse(spAudPreset.selectedItemPosition) { VideoAudioPreset.CUSTOM }
            if (presetEnum != VideoAudioPreset.CUSTOM) hints.add(presetEnum.description)
            if (isDca) hints.add(getString(R.string.vs_dca_info))
            if ((isMp2 || isLpcm) && isSurround51) {
                hints.add("DVD-Video ${codec.label} supports mono/stereo only; output will be clamped to 2.0 channels.")
            }
            if ((codec == VideoAudioCodecOption.AC3 || isDca) && isSurround51) {
                hints.add(getString(R.string.vs_surround_upmix_info))
            }
            val ffmpegName = when (codec) {
                VideoAudioCodecOption.AC3 -> "ac3"
                VideoAudioCodecOption.MP2 -> "mp2"
                VideoAudioCodecOption.LPCM -> "pcm_dvd"
                VideoAudioCodecOption.DCA -> "dca"
            }
            if (capabilities.encoders.isNotEmpty() && ffmpegName !in capabilities.encoders) {
                hints.add("Warning: Encoder '$ffmpegName' was not reported by the installed FFmpeg binary.")
            }
            if (hints.isEmpty()) {
                tvAudHint.visibility = View.GONE
            } else {
                tvAudHint.visibility = View.VISIBLE
                tvAudHint.text = hints.joinToString("\n")
            }
        }

        fun updateInterlaceInfo() {
            val scanCode = spScan.selectedItemPosition.coerceIn(0, 3)
            val stdCode = if (spStd.selectedItemPosition == 1) 1 else 0
            val firstTitle = app.project.value.videoTitles.firstOrNull()
            val titleFps = firstTitle?.fps ?: if (stdCode == 1) 25.0 else 29.97
            val desc = DvdCore.describeInterlaceFilter(
                stdCode, titleFps, scanCode, cbDeint.isChecked, firstTitle?.fieldOrder.orEmpty()
            )
            val extras = mutableListOf<String>()
            if (desc.isNotBlank()) extras.add(desc)
            if (scanCode in 1..3 && firstTitle?.isSourceInterlaced == true && !cbDeint.isChecked) {
                extras.add("Warning: source appears interlaced (${firstTitle.fieldOrder}); enable Deinterlace (bwdif) to avoid double-interlacing.")
            }
            if (capabilities.tinterlaceModes.isNotEmpty()) {
                val neededMode = when (scanCode) {
                    1 -> "interleave_top"
                    2 -> "interleave_bottom"
                    3 -> "interlacex2"
                    else -> ""
                }
                if (neededMode.isNotEmpty() && neededMode !in capabilities.tinterlaceModes) {
                    extras.add("Error: FFmpeg tinterlace mode '$neededMode' is not supported by this binary.")
                }
            }
            if (extras.isEmpty()) {
                tvInterlaceInfo.visibility = View.GONE
            } else {
                tvInterlaceInfo.visibility = View.VISIBLE
                tvInterlaceInfo.text = extras.joinToString("\n")
            }
        }

        fun collectSettingsFromUi(base: VideoConversionSettings): VideoConversionSettings {
            val std = if (spStd.selectedItemPosition == 1) TvStandard.PAL else TvStandard.NTSC
            val fitMode = VideoFitMode.values().getOrElse(spFitMode.selectedItemPosition) { VideoFitMode.PAD }
            val res = ResolutionProfile.values().getOrElse(spRes.selectedItemPosition) { ResolutionProfile.FULL_D1 }
            val aCodec = VideoAudioCodecOption.values().getOrElse(spAudCodec.selectedItemPosition) { VideoAudioCodecOption.AC3 }
            val chLayout = spAudCh.selectedItem?.toString() ?: "Stereo (2.0)"
            val aKbps = if (aCodec == VideoAudioCodecOption.LPCM) {
                if (chLayout.contains("Mono")) 768 else 1536
            } else {
                val fallback = if (aCodec == VideoAudioCodecOption.DCA) 768 else 224
                currentAKbpsList.getOrElse(spAudKbps.selectedItemPosition) { fallback }
            }
            val presetEnum = VideoAudioPreset.values().getOrElse(spAudPreset.selectedItemPosition) { VideoAudioPreset.CUSTOM }
            val isCbr = spRateMode.selectedItemPosition == 1
            val vKbps = (etVideoKbps.text.toString().toIntOrNull() ?: base.videoBitrateKbps).coerceIn(1500, 9000)
            val minKbps = (etMinKbps.text.toString().toIntOrNull() ?: base.minBitrateKbps).coerceIn(0, vKbps)
            val maxKbps = (etMaxKbps.text.toString().toIntOrNull() ?: base.maxBitrateKbps).coerceIn(vKbps, 9800)
            val pulldown = if (std == TvStandard.NTSC) cbPulldown.isChecked else false
            val palSpeedup = if (std == TvStandard.PAL) cbPalSpeedup.isChecked else false
            val next = base.copy(
                standard = std,
                aspectRatio = if (rb43.isChecked) "4:3" else "16:9",
                fitMode = fitMode,
                scalingMode = fitMode.label,
                cropEnabled = fitMode == VideoFitMode.COVER,
                padEnabled = fitMode == VideoFitMode.PAD,
                resolutionProfile = res,
                autoFitBitrate = cbAutoFit.isChecked,
                videoBitrateKbps = vKbps,
                minBitrateKbps = if (isCbr) vKbps else minKbps,
                maxBitrateKbps = if (isCbr) vKbps else maxKbps,
                rateControlMode = if (isCbr) "CBR" else "VBR",
                twoPass = if (isCbr) false else cbTwoPass.isChecked,
                scanMode = spScan.selectedItem?.toString() ?: "Progressive",
                deinterlace = cbDeint.isChecked,
                pulldown23976 = pulldown,
                palSpeedup4Pct = palSpeedup,
                preferRemux = cbRemux.isChecked,
                audioPreset = presetEnum.name,
                audioCodec = aCodec.label,
                audioChannelLayout = chLayout,
                audioBitrateKbps = aKbps,
                audioNormalize = cbAudNorm.isChecked
            )
            return next.copy(frameRateLabel = next.effectiveFrameRateLabel())
        }

        fun persistSettingsFromUi(syncTitles: Boolean = true) {
            if (isUpdatingUi) return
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
                    menuConfig = p.menuConfig.copy(aspectRatio = updatedSettings.aspectRatio),
                    videoTitles = if (syncTitles) p.videoTitles.map { t -> t.copy(settings = updatedSettings) } else p.videoTitles
                )
            }
        }

        fun makePersistItemListener(onChanged: () -> Unit = {}) = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                onChanged()
                persistSettingsFromUi()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        fun switchPresetToCustom() {
            if (spAudPreset.selectedItemPosition != VideoAudioPreset.CUSTOM.ordinal) {
                val prev = isUpdatingUi
                isUpdatingUi = true
                try {
                    spAudPreset.setSelection(VideoAudioPreset.CUSTOM.ordinal)
                } finally {
                    isUpdatingUi = prev
                }
            }
        }

        spCap.onItemSelectedListener = makePersistItemListener {
            val preset = DiscCapacityPreset.values().getOrElse(spCap.selectedItemPosition) { DiscCapacityPreset.DVD_5 }
            etCustomMb.visibility = if (preset == DiscCapacityPreset.CUSTOM) View.VISIBLE else View.GONE
        }
        spOutMode.onItemSelectedListener = makePersistItemListener()
        spStd.onItemSelectedListener = makePersistItemListener {
            updateBitrateAndStandardControls()
            updateInterlaceInfo()
        }
        spFitMode.onItemSelectedListener = makePersistItemListener {
            updateFitModeWarning()
        }
        spRes.onItemSelectedListener = makePersistItemListener()
        spRateMode.onItemSelectedListener = makePersistItemListener {
            updateBitrateAndStandardControls()
        }
        spScan.onItemSelectedListener = makePersistItemListener {
            updateInterlaceInfo()
        }

        spAudPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (isUpdatingUi) return
                val preset = VideoAudioPreset.values().getOrElse(pos) { VideoAudioPreset.CUSTOM }
                if (preset != VideoAudioPreset.CUSTOM) {
                    isUpdatingUi = true
                    try {
                        spAudCodec.setSelection(preset.codec.ordinal)
                        val chIdx = when {
                            preset.channelLayout.contains("Mono") -> 1
                            preset.channelLayout.contains("5.1") -> 2
                            else -> 0
                        }
                        spAudCh.setSelection(chIdx)
                        updateAudioUiVisibility(preferredKbps = preset.bitrateKbps)
                    } finally {
                        isUpdatingUi = false
                    }
                } else {
                    updateAudioUiVisibility()
                }
                persistSettingsFromUi()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spAudCodec.onItemSelectedListener = makePersistItemListener {
            switchPresetToCustom()
            updateAudioUiVisibility()
        }
        spAudCh.onItemSelectedListener = makePersistItemListener {
            switchPresetToCustom()
            updateAudioUiVisibility()
        }
        spAudKbps.onItemSelectedListener = makePersistItemListener {
            switchPresetToCustom()
            updateAudioUiVisibility()
        }

        rgAspect.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) persistSettingsFromUi()
        }
        cbAutoFit.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) {
                updateBitrateAndStandardControls()
                persistSettingsFromUi()
            }
        }
        cbTwoPass.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) persistSettingsFromUi()
        }
        cbDeint.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) {
                updateInterlaceInfo()
                persistSettingsFromUi()
            }
        }
        cbPulldown.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) persistSettingsFromUi()
        }
        cbPalSpeedup.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) persistSettingsFromUi()
        }
        cbRemux.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) persistSettingsFromUi()
        }
        cbAudNorm.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) persistSettingsFromUi()
        }

        val numericWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingUi) return
                updateBitrateAndStandardControls()
                val text = s?.toString()?.trim().orEmpty()
                if (text == "0" || text.length >= 3) {
                    persistSettingsFromUi()
                }
            }
        }
        val persistOnFocusLost = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !isUpdatingUi) {
                updateBitrateAndStandardControls()
                persistSettingsFromUi()
            }
        }
        etCustomMb.addTextChangedListener(numericWatcher)
        etVideoKbps.addTextChangedListener(numericWatcher)
        etMinKbps.addTextChangedListener(numericWatcher)
        etMaxKbps.addTextChangedListener(numericWatcher)
        etCustomMb.onFocusChangeListener = persistOnFocusLost
        etVideoKbps.onFocusChangeListener = persistOnFocusLost
        etMinKbps.onFocusChangeListener = persistOnFocusLost
        etMaxKbps.onFocusChangeListener = persistOnFocusLost

        view.findViewById<Button>(R.id.btn_vs_apply).setOnClickListener {
            persistSettingsFromUi(syncTitles = true)
            Toast.makeText(requireContext(), "DVD-Video settings applied & saved", Toast.LENGTH_SHORT).show()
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
                        p.copy(
                            videoDefaults = chosen,
                            menuConfig = p.menuConfig.copy(aspectRatio = chosen.aspectRatio),
                            videoTitles = p.videoTitles.map { t -> t.copy(settings = chosen) }
                        )
                    }
                    Toast.makeText(requireContext(), "Loaded '${names[idx]}'", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val caps = withContext(Dispatchers.IO) { app.toolRunner.detectCapabilities() }
            capabilities = caps
            updateEncoderAvailabilityNote()
            updateInterlaceInfo()
            updateAudioUiVisibility()
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                val d = proj.videoDefaults
                isUpdatingUi = true
                try {
                    spCap.setSelection(proj.capacityPreset.ordinal)
                    etCustomMb.visibility = if (proj.capacityPreset == DiscCapacityPreset.CUSTOM) View.VISIBLE else View.GONE
                    if (!etCustomMb.hasFocus()) {
                        val mb = (proj.customCapacityBytes / (1024L * 1024L)).coerceAtLeast(700L)
                        etCustomMb.setText(mb.toString())
                    }
                    spOutMode.setSelection(proj.outputMode.ordinal)
                    spStd.setSelection(d.standard.code)
                    rgAspect.check(if (d.aspectRatio.startsWith("4:3")) R.id.rb_vs_4_3 else R.id.rb_vs_16_9)
                    spFitMode.setSelection(d.effectiveFitMode().ordinal)
                    updateFitModeWarning()
                    spRes.setSelection(d.resolutionProfile.ordinal)
                    cbAutoFit.isChecked = d.autoFitBitrate
                    if (!etVideoKbps.hasFocus()) etVideoKbps.setText(d.videoBitrateKbps.toString())
                    if (!etMinKbps.hasFocus()) etMinKbps.setText(d.minBitrateKbps.toString())
                    if (!etMaxKbps.hasFocus()) etMaxKbps.setText(d.maxBitrateKbps.toString())
                    cbTwoPass.isChecked = d.twoPass
                    spRateMode.setSelection(d.rateControlCode())
                    updateBitrateAndStandardControls()
                    spScan.setSelection(d.scanModeCode().coerceIn(0, 3))
                    cbDeint.isChecked = d.deinterlace
                    updateInterlaceInfo()
                    cbPulldown.isChecked = d.pulldown23976
                    cbPalSpeedup.isChecked = d.palSpeedup4Pct
                    cbRemux.isChecked = d.preferRemux
                    val presetIdx = VideoAudioPreset.values().indexOfFirst {
                        it.name == d.audioPreset || it.label == d.audioPreset
                    }.takeIf { it >= 0 } ?: VideoAudioPreset.CUSTOM.ordinal
                    spAudPreset.setSelection(presetIdx)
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
                } finally {
                    isUpdatingUi = false
                }

                val totalSec = proj.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(0.0) }
                val totalAudioKbps = proj.videoTitles.maxOfOrNull { t ->
                    if (t.audioStreams.isEmpty()) d.effectiveAudioBitrateKbps()
                    else t.audioStreams.sumOf { it.effectiveBitrateKbps() }
                } ?: d.effectiveAudioBitrateKbps()
                val menuOverhead = if (proj.menuConfig.enabled && proj.menuConfig.buttons.isNotEmpty()) {
                    ProjectValidator.ESTIMATED_MENU_OVERHEAD_BYTES
                } else 0L
                val est = DvdCore.calculateCapacity(
                    proj.capacityPreset.coreCode,
                    proj.customCapacityBytes,
                    totalSec,
                    totalAudioKbps,
                    if (proj.subtitles.isNotEmpty()) proj.subtitles.size.coerceAtMost(32) * 16 else 0,
                    menuOverhead,
                    if (d.autoFitBitrate) 0 else d.videoBitrateKbps
                )
                val pct = (est.fillRatio * 100.0).toInt().coerceIn(0, 100)
                pbCap.progress = pct
                val outModeNote = when (proj.outputMode) {
                    BuildOutputMode.DISC_FOLDER -> "Folder only (no ISO)"
                    BuildOutputMode.ISO_IMAGE -> "ISO only (temp folder removed)"
                    BuildOutputMode.BOTH -> "Folder + ISO"
                }
                tvCap.text = "Est: ${Formatters.formatBytes(est.estimatedBytes)} / ${Formatters.formatBytes(est.discBytes)} ($pct%) · Auto bitrate: ${est.recommendedVideoKbps} kbps · Output: $outModeNote\n${getString(R.string.capacity_estimate_disclaimer)}"
            }
        }
    }
}
