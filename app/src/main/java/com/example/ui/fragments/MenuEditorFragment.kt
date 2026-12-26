package com.example.ui.fragments

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.MainActivity
import com.example.R
import com.example.domain.MenuButton
import com.example.ui.UiHelpers
import kotlinx.coroutines.launch

class MenuEditorFragment : Fragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_menu_editor, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val act = activity as? MainActivity ?: return
        val canvas = view.findViewById<FrameLayout>(R.id.menu_preview_canvas)
        val previewTitle = view.findViewById<TextView>(R.id.preview_menu_title)
        val previewSub = view.findViewById<TextView>(R.id.preview_menu_subtitle)
        val overlay = view.findViewById<FrameLayout>(R.id.preview_buttons_overlay)
        val spType = view.findViewById<Spinner>(R.id.sp_menu_type)
        val spTemplate = view.findViewById<Spinner>(R.id.sp_menu_template)
        val spAspect = view.findViewById<Spinner>(R.id.sp_menu_aspect)
        val etTitle = view.findViewById<EditText>(R.id.et_menu_title)
        val etSub = view.findViewById<EditText>(R.id.et_menu_subtitle)
        val cbMotion = view.findViewById<CheckBox>(R.id.cb_menu_motion_bg)
        val buttonsContainer = view.findViewById<LinearLayout>(R.id.menu_buttons_container)

        UiHelpers.bindSpinner(spType, R.array.menu_types, 0)
        UiHelpers.bindSpinner(spTemplate, R.array.menu_templates, 0)
        UiHelpers.bindSpinner(spAspect, R.array.aspect_ratios, 0)

        val currentMenu = act.container.project.value.menuConfig
        etTitle.setText(currentMenu.backgroundTitle)
        etSub.setText(currentMenu.backgroundSubtitle)
        cbMotion.isChecked = currentMenu.hasMotionBackground

        view.findViewById<View>(R.id.btn_menu_apply).setOnClickListener {
            val tmpl = spTemplate.selectedItem?.toString() ?: "Classic Indigo Title Menu"
            val aspect = if (spAspect.selectedItemPosition == 1) "4:3" else "16:9"
            act.container.updateProject { p ->
                p.copy(
                    menuConfig = p.menuConfig.copy(
                        menuType = spType.selectedItem?.toString() ?: "Main Menu",
                        templateName = tmpl,
                        aspectRatio = aspect,
                        backgroundTitle = etTitle.text.toString().trim().ifEmpty { "DVD Menu" },
                        backgroundSubtitle = etSub.text.toString().trim(),
                        hasMotionBackground = cbMotion.isChecked
                    )
                )
            }
            Toast.makeText(act, "Updated menu layout ($aspect)", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<View>(R.id.btn_menu_add_button).setOnClickListener {
            val input = EditText(act).apply { hint = "Button label (e.g. Title 2)" }
            AlertDialog.Builder(act)
                .setTitle("Add Menu Button")
                .setView(input)
                .setPositiveButton("Add") { _, _ ->
                    val label = input.text.toString().trim().ifEmpty { "Play Title" }
                    act.container.updateProject { p ->
                        val nextIdx = p.menuConfig.buttons.size + 1
                        val yPos = (40 + (p.menuConfig.buttons.size * 14)).coerceAtMost(82)
                        p.copy(
                            menuConfig = p.menuConfig.copy(
                                buttons = p.menuConfig.buttons + MenuButton(
                                    label = label,
                                    targetType = "TITLE",
                                    targetIndex = nextIdx,
                                    xPercent = 12,
                                    yPercent = yPos
                                )
                            )
                        )
                    }
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                act.container.project.collect { proj ->
                    val m = proj.menuConfig
                    val bgHex = when {
                        m.templateName.contains("Cinema Dark") -> "#212121"
                        m.templateName.contains("Chapter Grid") -> "#263238"
                        m.templateName.contains("Album Sleeve") -> "#4A148C"
                        else -> "#1A237E"
                    }
                    canvas.setBackgroundColor(Color.parseColor(bgHex))
                    previewTitle.text = m.backgroundTitle
                    previewSub.text = "${m.backgroundSubtitle}  [${m.aspectRatio} · ${m.menuType}]"

                    overlay.removeAllViews()
                    canvas.post {
                        val w = canvas.width.coerceAtLeast(300)
                        val h = canvas.height.coerceAtLeast(180)
                        m.buttons.forEach { btn ->
                            val chip = TextView(act).apply {
                                text = "▶  ${btn.label}"
                                setTextColor(Color.WHITE)
                                setBackgroundColor(Color.parseColor("#CCFF4081"))
                                textSize = 11f
                                setPadding(18, 6, 18, 6)
                            }
                            val lp = FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.WRAP_CONTENT,
                                FrameLayout.LayoutParams.WRAP_CONTENT
                            ).apply {
                                leftMargin = (w * btn.xPercent) / 100
                                topMargin = (h * btn.yPercent) / 100
                            }
                            overlay.addView(chip, lp)
                        }
                    }

                    buttonsContainer.removeAllViews()
                    val inflater = LayoutInflater.from(act)
                    m.buttons.forEach { btn ->
                        val row = inflater.inflate(R.layout.item_media_row, buttonsContainer, false)
                        row.findViewById<TextView>(R.id.item_title_text).text = btn.label
                        row.findViewById<TextView>(R.id.item_subtitle_text).text =
                            "Link: ${btn.targetType} #${btn.targetIndex} · Position: (${btn.xPercent}%, ${btn.yPercent}%)"
                        row.findViewById<ImageButton>(R.id.item_btn_delete).setOnClickListener {
                            act.container.updateProject { p ->
                                p.copy(menuConfig = p.menuConfig.copy(buttons = p.menuConfig.buttons.filterNot { it.id == btn.id }))
                            }
                        }
                        buttonsContainer.addView(row)
                    }
                }
            }
        }
    }
}
