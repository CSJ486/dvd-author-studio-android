package com.example.ui.fragments

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.data.MenuAndSubtitleRenderer
import com.example.domain.MenuButton
import com.example.ui.UiHelpers
import com.example.ui.views.MenuCanvasView
import kotlinx.coroutines.launch

class VideoMenuTabFragment : Fragment() {

    private val app get() = (requireActivity() as MainActivity).container
    private var focusedIndex: Int = 0

    private val pickBgImage =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            app.updateProject { p -> p.copy(menuConfig = p.menuConfig.copy(backgroundImageUri = uri.toString())) }
            renderPreview()
        }

    private val pickBgMusic =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            app.updateProject { p -> p.copy(menuConfig = p.menuConfig.copy(backgroundMusicUri = uri.toString())) }
            Toast.makeText(requireContext(), "Menu music selected", Toast.LENGTH_SHORT).show()
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.tab_video_menu, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val swMenuEnabled = view.findViewById<SwitchCompat>(R.id.sw_menu_enabled)
        val tvMenuModeStatus = view.findViewById<TextView>(R.id.tv_menu_mode_status)
        val menuEditorContainer = view.findViewById<LinearLayout>(R.id.menu_editor_container)
        val spTemplate = view.findViewById<Spinner>(R.id.sp_menu_template)
        val etTitle = view.findViewById<EditText>(R.id.et_menu_title)
        val etSub = view.findViewById<EditText>(R.id.et_menu_subtitle)
        val cbShowSpu = view.findViewById<CheckBox>(R.id.cb_show_spu_overlay)

        UiHelpers.bindSpinner(spTemplate, R.array.menu_templates)

        swMenuEnabled.setOnCheckedChangeListener { _, checked ->
            if (app.project.value.menuConfig.enabled != checked) {
                app.updateProject { p -> p.copy(menuConfig = p.menuConfig.copy(enabled = checked)) }
            }
            menuEditorContainer.visibility = if (checked) View.VISIBLE else View.GONE
            tvMenuModeStatus.setText(if (checked) R.string.menu_mode_enabled_desc else R.string.menu_mode_disabled_desc)
            if (checked) renderPreview()
        }

        view.findViewById<Button>(R.id.btn_menu_pick_bg).setOnClickListener {
            pickBgImage.launch(arrayOf("image/*"))
        }
        view.findViewById<Button>(R.id.btn_menu_pick_music).setOnClickListener {
            pickBgMusic.launch(arrayOf("audio/*"))
        }

        view.findViewById<Button>(R.id.btn_remote_up).setOnClickListener {
            val count = app.project.value.menuConfig.buttons.size
            if (count > 0) {
                focusedIndex = (focusedIndex - 1 + count) % count
                renderPreview()
            }
        }
        view.findViewById<Button>(R.id.btn_remote_down).setOnClickListener {
            val count = app.project.value.menuConfig.buttons.size
            if (count > 0) {
                focusedIndex = (focusedIndex + 1) % count
                renderPreview()
            }
        }
        view.findViewById<Button>(R.id.btn_remote_ok).setOnClickListener {
            val btn = app.project.value.menuConfig.buttons.getOrNull(focusedIndex)
            if (btn != null) {
                Toast.makeText(
                    requireContext(),
                    "Remote OK: '${btn.label}' -> jump ${btn.targetType.lowercase()} ${btn.targetIndex}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        cbShowSpu.setOnCheckedChangeListener { _, _ -> renderPreview() }

        view.findViewById<Button>(R.id.btn_menu_apply).setOnClickListener {
            app.updateProject { p ->
                p.copy(
                    menuConfig = p.menuConfig.copy(
                        templateName = spTemplate.selectedItem?.toString() ?: p.menuConfig.templateName,
                        backgroundTitle = etTitle.text.toString().ifBlank { p.name },
                        backgroundSubtitle = etSub.text.toString()
                    )
                )
            }
            renderPreview()
        }

        view.findViewById<Button>(R.id.btn_menu_add_btn).setOnClickListener {
            val curBtns = app.project.value.menuConfig.buttons
            if (curBtns.size >= 8) {
                Toast.makeText(requireContext(), "Keep <= 8 buttons per menu page for clear TV navigation.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nextIdx = curBtns.size + 1
            val yPct = (36 + curBtns.size * 10).coerceAtMost(84)
            app.updateProject { p ->
                p.copy(
                    menuConfig = p.menuConfig.copy(
                        buttons = p.menuConfig.buttons + MenuButton(
                            label = "Play Title $nextIdx",
                            targetType = "TITLE",
                            targetIndex = nextIdx.coerceAtMost(p.videoTitles.size.coerceAtLeast(1)),
                            xPercent = 12,
                            yPercent = yPct
                        )
                    )
                )
            }
        }

        viewLifecycleOwner.lifecycleScope.launchWhenStarted {
            app.project.collect { proj ->
                val enabled = proj.menuConfig.enabled
                if (swMenuEnabled.isChecked != enabled) {
                    swMenuEnabled.isChecked = enabled
                }
                menuEditorContainer.visibility = if (enabled) View.VISIBLE else View.GONE
                tvMenuModeStatus.setText(if (enabled) R.string.menu_mode_enabled_desc else R.string.menu_mode_disabled_desc)
                if (!etTitle.hasFocus() && etTitle.text.toString() != proj.menuConfig.backgroundTitle) {
                    etTitle.setText(proj.menuConfig.backgroundTitle)
                }
                if (!etSub.hasFocus() && etSub.text.toString() != proj.menuConfig.backgroundSubtitle) {
                    etSub.setText(proj.menuConfig.backgroundSubtitle)
                }
                refreshButtonsList(proj.menuConfig.buttons)
                if (enabled) renderPreview()
            }
        }
    }

    private fun refreshButtonsList(buttons: List<MenuButton>) {
        val list = view?.findViewById<LinearLayout>(R.id.menu_buttons_list) ?: return
        list.removeAllViews()
        buttons.forEachIndexed { idx, btn ->
            val row = layoutInflater.inflate(R.layout.item_media_row, list, false)
            row.findViewById<TextView>(R.id.item_title_text).text = "${idx + 1}. ${btn.label}"
            row.findViewById<TextView>(R.id.item_subtitle_text).text =
                "Action: jump ${btn.targetType.lowercase()} ${btn.targetIndex} (X=${btn.xPercent}%, Y=${btn.yPercent}%)"
            row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                app.updateProject { p ->
                    p.copy(menuConfig = p.menuConfig.copy(buttons = p.menuConfig.buttons.filterNot { it.id == btn.id }))
                }
            }
            list.addView(row)
        }
    }

    private fun renderPreview() {
        val root = view ?: return
        val canvasView = root.findViewById<MenuCanvasView>(R.id.menu_canvas_view)
        val tvSpu = root.findViewById<TextView>(R.id.tv_menu_spu_info)
        val showSpu = root.findViewById<CheckBox>(R.id.cb_show_spu_overlay).isChecked

        val proj = app.project.value
        val std = proj.videoDefaults.standard
        val w = MenuAndSubtitleRenderer.frameWidth(std)
        val h = MenuAndSubtitleRenderer.frameHeight(std)
        val rects = MenuAndSubtitleRenderer.computeMenuButtonRects(proj.menuConfig, w, h)
        val bgBmp = MenuAndSubtitleRenderer.renderMenuBackgroundBitmap(requireContext(), proj.menuConfig, w, h, rects)
        val hlColor = runCatching { Color.parseColor(proj.menuConfig.highlightColorHex) }.getOrDefault(Color.YELLOW)
        val spuBmp = MenuAndSubtitleRenderer.renderSpuMaskBitmap(w, h, rects, hlColor)
        val uniqueColors = MenuAndSubtitleRenderer.countUniqueColors(spuBmp)
        tvSpu.text = "SPU overlay: $uniqueColors colors (<=4 non-anti-aliased required) · ${w}×${h} ${std.name}"

        canvasView.updatePreview(bgBmp, spuBmp, rects, w, h, focusedIndex, showSpu)
    }
}
