package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import io.nekohasekai.sagernet.R

/**
 * 设置主页里少数没有独立 Preference 分类的分组（目前是链式代理）。
 * 给它们一个真正独立的说明页，而不是全部落到同一份完整设置里。
 */
class SettingsInfoFragment : ToolbarFragment(R.layout.layout_settings_info) {

    companion object {
        const val ARG_TITLE = "title"
        const val ARG_DESC = "desc"
        const val ARG_ICON = "icon"
        const val ARG_ACTION = "action"
        const val ARG_ACTION_LABEL = "action_label"

        const val ACTION_CHAIN = "chain"
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val args = arguments ?: Bundle()
        toolbar.setTitle(args.getString(ARG_TITLE) ?: getString(R.string.settings))

        view.findViewById<TextView>(R.id.info_desc).text = args.getString(ARG_DESC).orEmpty()
        view.findViewById<ImageView>(R.id.info_icon)
            .setImageResource(args.getInt(ARG_ICON, R.drawable.ic_baseline_layers_24))

        view.findViewById<MaterialButton>(R.id.info_action).apply {
            text = args.getString(ARG_ACTION_LABEL).orEmpty()
            setOnClickListener {
                if (args.getString(ARG_ACTION) == ACTION_CHAIN) {
                    startActivity(Intent(requireContext(), ProfileSelectActivity::class.java))
                }
            }
        }
    }
}
