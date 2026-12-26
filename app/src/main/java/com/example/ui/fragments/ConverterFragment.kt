package com.example.ui.fragments

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.example.MainActivity
import com.example.R
import com.example.data.DvdXmlGenerator
import com.example.domain.TvStandard
import com.example.domain.VideoConversionSettings
import com.example.domain.VideoTitle
import com.example.ui.UiHelpers

class ConverterFragment : Fragment() {

    private var sourceName: String = "input.mp4"

    private val pickSourceLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val act = activity as? MainActivity ?: return@registerForActivityResult
        val info = act.container.repository.probeMediaUri(uri)
        sourceName = info.displayName
        view?.findViewById<TextView>(R.id.tv_converter_source)?.text =
            "Selected: ${info.displayName} (${info.width}×${info.height}, ${info.durationMs / 1000}s)"
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_converter, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val spIn = view.findViewById<Spinner>(R.id.sp_conv_input_fmt)
        val spTarget = view.findViewById<Spinner>(R.id.sp_conv_target_codec)
        val spStd = view.findViewById<Spinner>(R.id.sp_conv_standard)
        val etBr = view.findViewById<EditText>(R.id.et_conv_bitrate)
        val cbDeint = view.findViewById<CheckBox>(R.id.cb_conv_deinterlace)
        val cbNorm = view.findViewById<CheckBox>(R.id.cb_conv_normalize)
        val tvOut = view.findViewById<TextView>(R.id.tv_conv_command_output)

        UiHelpers.bindSpinner(spIn, R.array.converter_formats, 0)
        UiHelpers.bindSpinner(spTarget, R.array.target_codecs, 0)
        UiHelpers.bindSpinner(spStd, R.array.tv_standards, 0)

        view.findViewById<View>(R.id.btn_converter_pick_file).setOnClickListener {
            pickSourceLauncher.launch(arrayOf("video/*", "audio/*"))
        }

        view.findViewById<View>(R.id.btn_conv_generate_cmd).setOnClickListener {
            val std = if (spStd.selectedItemPosition == 1) TvStandard.PAL else TvStandard.NTSC
            val br = etBr.text.toString().toIntOrNull()?.coerceIn(1000, 9800) ?: 4500
            val settings = VideoConversionSettings(
                standard = std,
                videoBitrateKbps = br,
                maxBitrateKbps = (br + 2500).coerceAtMost(9800),
                deinterlace = cbDeint.isChecked,
                audioNormalize = cbNorm.isChecked
            )
            val dummyTitle = VideoTitle(
                titleNumber = 1,
                titleName = sourceName,
                fileName = sourceName,
                sourceUri = "",
                settings = settings
            )
            val cmd = DvdXmlGenerator.generateFfmpegCommand(dummyTitle)
            val profileNote = spTarget.selectedItem?.toString() ?: ""
            tvOut.text = "# Profile: $profileNote\n$cmd"
        }
    }
}
