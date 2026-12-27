package com.example.ui.fragments

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.example.R

class AboutFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_about, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val links = listOf(
            R.id.card_social_youtube to getString(R.string.about_youtube_url),
            R.id.card_social_discord to getString(R.string.about_discord_url),
            R.id.card_social_deviantart to getString(R.string.about_deviantart_url),
            R.id.card_social_archive to getString(R.string.about_archive_url),
            R.id.card_social_x to getString(R.string.about_x_url),
            R.id.card_social_github to getString(R.string.about_github_url)
        )

        links.forEach { (viewId, url) ->
            view.findViewById<View>(viewId).setOnClickListener {
                openExternalUrl(url)
            }
        }
    }

    private fun openExternalUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                requireContext(),
                getString(R.string.about_open_link_error, url),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
