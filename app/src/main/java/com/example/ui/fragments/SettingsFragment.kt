package com.example.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.example.MainActivity
import com.example.R
import com.example.domain.Formatters
import com.example.nativebridge.NativeDvdEngine

class SettingsFragment : Fragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val repo = act.container.repository

        val swDark = view.findViewById<Switch>(R.id.sw_dark_theme)
        val tvStorage = view.findViewById<TextView>(R.id.tv_settings_storage)
        val tvEngine = view.findViewById<TextView>(R.id.tv_settings_engine)
        val tvFfmpeg = view.findViewById<TextView>(R.id.tv_settings_ffmpeg)
        val tvAbi = view.findViewById<TextView>(R.id.tv_settings_abi)

        swDark.isChecked = repo.isDarkTheme()
        swDark.setOnCheckedChangeListener { _, isChecked ->
            repo.setDarkTheme(isChecked)
            act.recreate()
        }

        fun refreshStorage() {
            val tempSz = repo.getFolderSizeBytes(repo.tempDir)
            val outSz = repo.getFolderSizeBytes(repo.outputDir)
            val avail = repo.getAvailableBytes()
            tvStorage.text = "Output: ${repo.outputDir.absolutePath}\n" +
                "Temp: ${repo.tempDir.absolutePath}\n" +
                "Output Usage: ${Formatters.formatBytes(outSz)} | Temp Usage: ${Formatters.formatBytes(tempSz)}\n" +
                "Available Space: ${Formatters.formatBytes(avail)}"
        }
        refreshStorage()

        view.findViewById<View>(R.id.btn_settings_cleanup).setOnClickListener {
            val freed = repo.clearTempFiles()
            Toast.makeText(act, "Cleaned ${Formatters.formatBytes(freed)} of temp files", Toast.LENGTH_SHORT).show()
            refreshStorage()
        }

        tvEngine.text = NativeDvdEngine.getEngineInfo()
        tvFfmpeg.text = "FFmpeg: ${NativeDvdEngine.getFfmpegVersionInfo()}"
        tvAbi.text = "Primary ABI: ${NativeDvdEngine.getPrimaryAbi()}\nSupported ABIs: ${NativeDvdEngine.getSupportedAbis()}"
    }
}
