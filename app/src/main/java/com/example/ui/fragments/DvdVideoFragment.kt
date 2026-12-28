package com.example.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.example.MainActivity
import com.example.R
import com.google.android.material.tabs.TabLayout

class DvdVideoFragment : Fragment() {

    private var selectedTabIndex: Int = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_dvd_video, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val tabs = view.findViewById<TabLayout>(R.id.dvd_video_tabs)
        tabs.addTab(tabs.newTab().setText(R.string.tab_titles))
        tabs.addTab(tabs.newTab().setText(R.string.tab_menu))
        tabs.addTab(tabs.newTab().setText(R.string.tab_settings))
        tabs.addTab(tabs.newTab().setText(R.string.tab_build))

        val app = (requireActivity() as MainActivity).container
        selectedTabIndex = savedInstanceState?.getInt(KEY_TAB) ?: app.session.value.lastVideoTabIndex.coerceIn(0, 3)
        tabs.getTabAt(selectedTabIndex)?.select()
        showTab(selectedTabIndex)

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedTabIndex = tab.position
                app.updateSession { it.copy(lastVideoTabIndex = selectedTabIndex) }
                showTab(selectedTabIndex)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, selectedTabIndex)
    }

    private fun showTab(index: Int) {
        val frag: Fragment = when (index) {
            1 -> VideoMenuTabFragment()
            2 -> VideoSettingsTabFragment()
            3 -> VideoBuildTabFragment()
            else -> VideoTitlesTabFragment()
        }
        childFragmentManager.beginTransaction()
            .replace(R.id.dvd_video_tab_container, frag)
            .commit()
    }

    companion object {
        private const val KEY_TAB = "dvd_video_tab_index"
    }
}
