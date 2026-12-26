package com.example

import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import android.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.domain.NavItem
import com.example.domain.ProjectMode
import com.example.nativebridge.NativeDvdEngine
import com.example.ui.DrawerAdapter
import com.example.ui.fragments.*
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var toolbar: Toolbar
    private lateinit var drawerAdapter: DrawerAdapter
    private var currentScreenId: String = SCREEN_HOME

    val container: AppContainer
        get() = (application as DvdAuthorApplication).container

    private val navItems = listOf(
        NavItem(SCREEN_HOME, R.string.nav_home, R.drawable.ic_home),
        NavItem(SCREEN_VIDEO, R.string.nav_dvd_video, R.drawable.ic_movie),
        NavItem(SCREEN_AUDIO, R.string.nav_dvd_audio, R.drawable.ic_audiotrack),
        NavItem(SCREEN_CHAPTERS, R.string.nav_chapters, R.drawable.ic_chapters),
        NavItem(SCREEN_MENUS, R.string.nav_menus, R.drawable.ic_menu_edit),
        NavItem(SCREEN_SUBTITLES, R.string.nav_subtitles, R.drawable.ic_subtitles),
        NavItem(SCREEN_CONVERTER, R.string.nav_converter, R.drawable.ic_convert),
        NavItem(SCREEN_MANAGER, R.string.nav_disc_manager, R.drawable.ic_disc),
        NavItem(SCREEN_QUEUE, R.string.nav_build_queue, R.drawable.ic_queue),
        NavItem(SCREEN_SETTINGS, R.string.nav_settings, R.drawable.ic_settings)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply Classic Material Design 1 Light or Dark theme BEFORE super.onCreate
        val useDark = (application as DvdAuthorApplication).container.repository.isDarkTheme()
        setTheme(if (useDark) R.style.AppTheme_Dark else R.style.AppTheme)

        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawer_layout)
        toolbar = findViewById(R.id.toolbar)
        val statusBarSpacer = findViewById<View>(R.id.status_bar_spacer)
        val navBarSpacer = findViewById<View>(R.id.nav_bar_spacer)
        val drawerHeader = findViewById<View>(R.id.drawer_header)
        val drawerFooter = findViewById<TextView>(R.id.drawer_footer_status)
        val drawerSubtitle = findViewById<TextView>(R.id.drawer_project_subtitle)

        // Safe edge-to-edge WindowInsets handling on Android 15+/API 36-37
        ViewCompat.setOnApplyWindowInsetsListener(drawerLayout) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            statusBarSpacer.layoutParams = statusBarSpacer.layoutParams.apply { height = bars.top }
            navBarSpacer.layoutParams = navBarSpacer.layoutParams.apply { height = bars.bottom }
            drawerHeader.setPadding(
                drawerHeader.paddingLeft,
                bars.top + resources.getDimensionPixelSize(R.dimen.grid_2),
                drawerHeader.paddingRight,
                resources.getDimensionPixelSize(R.dimen.grid_2)
            )
            drawerFooter.setPadding(
                drawerFooter.paddingLeft,
                resources.getDimensionPixelSize(R.dimen.grid_1),
                drawerFooter.paddingRight,
                bars.bottom + resources.getDimensionPixelSize(R.dimen.grid_2)
            )
            insets
        }

        toolbar.setNavigationOnClickListener {
            if (drawerLayout.isDrawerOpen(Gravity.START)) {
                drawerLayout.closeDrawer(Gravity.START)
            } else {
                drawerLayout.openDrawer(Gravity.START)
            }
        }

        toolbar.menu.add(0, MENU_SAVE_ID, 0, R.string.cd_save_project).apply {
            setIcon(R.drawable.ic_save)
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == MENU_SAVE_ID) {
                val file = container.repository.saveProjectLocal(container.project.value)
                Toast.makeText(this, "Saved ${file.name}", Toast.LENGTH_SHORT).show()
                true
            } else false
        }

        val drawerRecycler = findViewById<RecyclerView>(R.id.drawer_recycler)
        drawerRecycler.layoutManager = LinearLayoutManager(this)
        currentScreenId = savedInstanceState?.getString(KEY_SCREEN) ?: SCREEN_HOME
        drawerAdapter = DrawerAdapter(navItems, currentScreenId) { item ->
            navigateTo(item.id)
            drawerLayout.closeDrawer(Gravity.START)
        }
        drawerRecycler.adapter = drawerAdapter

        drawerFooter.text = "v1.0.0 · ABI: ${NativeDvdEngine.getPrimaryAbi()}"

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.project.collect { proj ->
                    drawerSubtitle.text = "${proj.name} · ${proj.mode.label}"
                }
            }
        }

        if (savedInstanceState == null) {
            navigateTo(SCREEN_HOME, addToBackStack = false)
        } else {
            updateToolbarTitle(currentScreenId)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SCREEN, currentScreenId)
    }

    fun navigateTo(screenId: String, addToBackStack: Boolean = false) {
        currentScreenId = screenId
        drawerAdapter.setSelected(screenId)
        updateToolbarTitle(screenId)
        val frag: Fragment = when (screenId) {
            SCREEN_VIDEO -> DvdVideoFragment()
            SCREEN_AUDIO -> DvdAudioFragment()
            SCREEN_CHAPTERS -> ChaptersFragment()
            SCREEN_MENUS -> MenuEditorFragment()
            SCREEN_SUBTITLES -> SubtitlesFragment()
            SCREEN_CONVERTER -> ConverterFragment()
            SCREEN_MANAGER -> DiscManagerFragment()
            SCREEN_QUEUE -> BuildQueueFragment()
            SCREEN_SETTINGS -> SettingsFragment()
            else -> HomeFragment()
        }
        val tx = supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, frag, screenId)
        if (addToBackStack) tx.addToBackStack(screenId)
        tx.commit()
    }

    private fun updateToolbarTitle(screenId: String) {
        val item = navItems.firstOrNull { it.id == screenId }
        toolbar.title = if (screenId == SCREEN_HOME) {
            getString(R.string.app_name)
        } else {
            item?.let { getString(it.titleRes) } ?: getString(R.string.app_name)
        }
    }

    fun showNewProjectDialog() {
        val input = EditText(this).apply {
            hint = "MyDVDProject"
            setText("DVD_Project_${(System.currentTimeMillis() / 1000) % 1000}")
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val modes = arrayOf("DVD-Video (VIDEO_TS)", "DVD-Audio (AUDIO_TS)", "Hybrid (VIDEO_TS + AUDIO_TS)")
        var chosenMode = 0
        AlertDialog.Builder(this)
            .setTitle("New DVD Project")
            .setView(input)
            .setSingleChoiceItems(modes, 0) { _, which -> chosenMode = which }
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "MyDVDProject" }
                val mode = when (chosenMode) {
                    1 -> ProjectMode.DVD_AUDIO
                    2 -> ProjectMode.HYBRID
                    else -> ProjectMode.DVD_VIDEO
                }
                val newProj = com.example.domain.DvdProject(
                    name = name,
                    discLabel = name.uppercase().take(32),
                    mode = mode
                )
                container.replaceProject(newProj)
                container.repository.saveProjectLocal(newProj)
                Toast.makeText(this, "Created $name.dvdproject", Toast.LENGTH_SHORT).show()
                when (mode) {
                    ProjectMode.DVD_VIDEO -> navigateTo(SCREEN_VIDEO)
                    ProjectMode.DVD_AUDIO -> navigateTo(SCREEN_AUDIO)
                    ProjectMode.HYBRID -> navigateTo(SCREEN_MANAGER)
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerLayout.isDrawerOpen(Gravity.START)) {
            drawerLayout.closeDrawer(Gravity.START)
        } else if (currentScreenId != SCREEN_HOME) {
            navigateTo(SCREEN_HOME)
        } else {
            super.onBackPressed()
        }
    }

    companion object {
        const val SCREEN_HOME = "home"
        const val SCREEN_VIDEO = "dvd_video"
        const val SCREEN_AUDIO = "dvd_audio"
        const val SCREEN_CHAPTERS = "chapters"
        const val SCREEN_MENUS = "menus"
        const val SCREEN_SUBTITLES = "subtitles"
        const val SCREEN_CONVERTER = "converter"
        const val SCREEN_MANAGER = "disc_manager"
        const val SCREEN_QUEUE = "build_queue"
        const val SCREEN_SETTINGS = "settings"
        private const val MENU_SAVE_ID = 1001
        private const val KEY_SCREEN = "current_screen_id"
    }
}
