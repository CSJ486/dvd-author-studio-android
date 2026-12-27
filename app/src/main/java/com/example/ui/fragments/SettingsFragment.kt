package com.example.ui.fragments

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.example.MainActivity
import com.example.R
import com.example.domain.Formatters

class SettingsFragment : PreferenceFragmentCompat() {

    private val app get() = (requireActivity() as MainActivity).container

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        findPreference<SwitchPreferenceCompat>("pref_dark_theme")?.setOnPreferenceChangeListener { _, newVal ->
            val enabled = (newVal as? Boolean) ?: false
            app.repository.setDarkTheme(enabled)
            requireActivity().recreate()
            true
        }

        findPreference<Preference>("pref_clear_temp")?.setOnPreferenceClickListener {
            val freed = app.repository.clearTempFiles()
            Toast.makeText(
                requireContext(),
                "Cleared ${Formatters.formatBytes(freed)} from temp build cache",
                Toast.LENGTH_SHORT
            ).show()
            true
        }

        findPreference<Preference>("pref_open_source_licenses")?.setOnPreferenceClickListener {
            showLicensesDialog()
            true
        }

        findPreference<Preference>("pref_about")?.setOnPreferenceClickListener {
            (requireActivity() as MainActivity).navigateTo(MainActivity.SCREEN_ABOUT)
            true
        }
    }

    private fun showLicensesDialog() {
        val noticesText = runCatching {
            requireContext().assets.open("notices.txt").bufferedReader().use { it.readText() }
        }.getOrElse {
            "DVD Video/Audio Author is licensed under GPL-3.0-or-later.\nSee THIRD_PARTY_NOTICES.md for full component attribution."
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.btn_licenses)
            .setMessage(noticesText)
            .setPositiveButton("Close", null)
            .show()
    }
}
