package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.domain.DvdProject
import com.example.domain.ProjectMode
import com.example.nativebridge.DvdCore
import com.example.ui.fragments.*
import com.google.android.material.navigation.NavigationView
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var toolbar: Toolbar
    private lateinit var navigationView: NavigationView
    private lateinit var drawerToggle: ActionBarDrawerToggle
    private var currentScreenId: String = SCREEN_MANAGER

    val container: AppContainer
        get() = (application as DvdAuthorApplication).container

    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                Toast.makeText(
                    this,
                    "Storage read permission denied; SAF file picker will copy selected media into app cache.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        val useDark = (application as DvdAuthorApplication).container.repository.isDarkTheme()
        setTheme(if (useDark) R.style.AppTheme_Dark else R.style.AppTheme)

        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawer_layout)
        toolbar = findViewById(R.id.toolbar)
        navigationView = findViewById(R.id.navigation_view)
        val statusBarSpacer = findViewById<View>(R.id.status_bar_spacer)
        val navBarSpacer = findViewById<View>(R.id.nav_bar_spacer)
        val drawerFooter = findViewById<TextView>(R.id.drawer_footer_status)
        val headerView = navigationView.getHeaderView(0)
        val drawerSubtitle = headerView.findViewById<TextView>(R.id.drawer_project_subtitle)

        setSupportActionBar(toolbar)
        drawerToggle = ActionBarDrawerToggle(
            this,
            drawerLayout,
            toolbar,
            R.string.cd_open_drawer,
            R.string.cd_close_drawer
        )
        drawerLayout.addDrawerListener(drawerToggle)
        drawerToggle.syncState()

        ViewCompat.setOnApplyWindowInsetsListener(drawerLayout) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            statusBarSpacer.layoutParams = statusBarSpacer.layoutParams.apply { height = bars.top }
            navBarSpacer.layoutParams = navBarSpacer.layoutParams.apply { height = bars.bottom }
            headerView.setPadding(
                headerView.paddingLeft,
                bars.top + resources.getDimensionPixelSize(R.dimen.grid_2),
                headerView.paddingRight,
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

        navigationView.setNavigationItemSelectedListener { item ->
            val targetScreen = when (item.itemId) {
                R.id.nav_item_video -> SCREEN_VIDEO
                R.id.nav_item_audio -> SCREEN_AUDIO
                R.id.nav_item_chapters -> SCREEN_CHAPTERS
                R.id.nav_item_subtitles -> SCREEN_SUBTITLES
                R.id.nav_item_slideshow -> SCREEN_SLIDESHOW
                R.id.nav_item_converter -> SCREEN_CONVERTER
                R.id.nav_item_settings -> SCREEN_SETTINGS
                else -> SCREEN_MANAGER
            }
            navigateTo(targetScreen)
            drawerLayout.closeDrawer(GravityCompat.START)
            true
        }

        drawerFooter.text = "v1.0.0 (GPL-3.0) · ABI: ${DvdCore.getPrimaryAbi()}"

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.project.collect { proj ->
                    drawerSubtitle.text = "${proj.name} · ${proj.mode.label}"
                }
            }
        }

        currentScreenId = savedInstanceState?.getString(KEY_SCREEN) ?: SCREEN_MANAGER
        if (savedInstanceState == null) {
            navigateTo(SCREEN_MANAGER, addToBackStack = false)
        } else {
            updateToolbarTitle(currentScreenId)
            syncNavigationMenuSelection(currentScreenId)
        }

        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.M..Build.VERSION_CODES.Q && !container.storage.hasReadPermission()) {
            storagePermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_SAVE_ID, 0, R.string.cd_save_project).apply {
            setIcon(R.drawable.ic_save)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == MENU_SAVE_ID) {
            val file = container.repository.saveProjectLocal(container.project.value)
            Toast.makeText(this, "Saved ${file.name}", Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SCREEN, currentScreenId)
    }

    fun navigateTo(screenId: String, addToBackStack: Boolean = false) {
        currentScreenId = screenId
        syncNavigationMenuSelection(screenId)
        updateToolbarTitle(screenId)
        val frag: Fragment = when (screenId) {
            SCREEN_VIDEO -> DvdVideoFragment()
            SCREEN_AUDIO -> DvdAudioFragment()
            SCREEN_CHAPTERS -> ChaptersFragment()
            SCREEN_SUBTITLES -> SubtitlesFragment()
            SCREEN_SLIDESHOW -> SlideshowFragment()
            SCREEN_CONVERTER -> ConverterFragment()
            SCREEN_SETTINGS -> SettingsFragment()
            else -> DvdManagerFragment()
        }
        val tx = supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, frag, screenId)
        if (addToBackStack) tx.addToBackStack(screenId)
        tx.commit()
    }

    private fun syncNavigationMenuSelection(screenId: String) {
        val menuId = when (screenId) {
            SCREEN_VIDEO -> R.id.nav_item_video
            SCREEN_AUDIO -> R.id.nav_item_audio
            SCREEN_CHAPTERS -> R.id.nav_item_chapters
            SCREEN_SUBTITLES -> R.id.nav_item_subtitles
            SCREEN_SLIDESHOW -> R.id.nav_item_slideshow
            SCREEN_CONVERTER -> R.id.nav_item_converter
            SCREEN_SETTINGS -> R.id.nav_item_settings
            else -> R.id.nav_item_manager
        }
        navigationView.setCheckedItem(menuId)
    }

    private fun updateToolbarTitle(screenId: String) {
        val titleRes = when (screenId) {
            SCREEN_VIDEO -> R.string.nav_dvd_video
            SCREEN_AUDIO -> R.string.nav_dvd_audio
            SCREEN_CHAPTERS -> R.string.nav_chapters
            SCREEN_SUBTITLES -> R.string.nav_subtitles
            SCREEN_SLIDESHOW -> R.string.nav_slideshow
            SCREEN_CONVERTER -> R.string.nav_converter
            SCREEN_SETTINGS -> R.string.nav_settings
            else -> R.string.app_name
        }
        supportActionBar?.setTitle(titleRes)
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
            .setTitle(R.string.action_new_project)
            .setView(input)
            .setSingleChoiceItems(modes, 0) { _, which -> chosenMode = which }
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "MyDVDProject" }
                val mode = when (chosenMode) {
                    1 -> ProjectMode.DVD_AUDIO
                    2 -> ProjectMode.HYBRID
                    else -> ProjectMode.DVD_VIDEO
                }
                val newProj = DvdProject(
                    name = name,
                    discLabel = name.uppercase().replace(Regex("[^A-Z0-9_]"), "_").take(32).ifEmpty { "DVD_DISC" },
                    mode = mode,
                    hybridVideoTs = (mode == ProjectMode.HYBRID)
                )
                container.replaceProject(newProj)
                container.repository.saveProjectLocal(newProj)
                Toast.makeText(this, "Created $name.dvdproject", Toast.LENGTH_SHORT).show()
                when (mode) {
                    ProjectMode.DVD_AUDIO -> navigateTo(SCREEN_AUDIO)
                    else -> navigateTo(SCREEN_VIDEO)
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
            drawerLayout.closeDrawer(GravityCompat.START)
        } else if (currentScreenId != SCREEN_MANAGER) {
            navigateTo(SCREEN_MANAGER)
        } else {
            super.onBackPressed()
        }
    }

    companion object {
        const val SCREEN_MANAGER = "manager"
        const val SCREEN_VIDEO = "dvd_video"
        const val SCREEN_AUDIO = "dvd_audio"
        const val SCREEN_CHAPTERS = "chapters"
        const val SCREEN_SUBTITLES = "subtitles"
        const val SCREEN_SLIDESHOW = "slideshow"
        const val SCREEN_CONVERTER = "converter"
        const val SCREEN_SETTINGS = "settings"
        private const val MENU_SAVE_ID = 1001
        private const val KEY_SCREEN = "current_screen_id"
    }
}
