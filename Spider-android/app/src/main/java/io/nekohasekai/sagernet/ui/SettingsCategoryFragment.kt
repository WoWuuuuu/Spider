package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import io.nekohasekai.sagernet.R

/**
 * 设置主页某个分组的独立页面：自己的标题 + 返回键 + 只显示该组的真实设置项。
 *
 * 复用 [SettingsPreferenceFragment] 的全部监听逻辑，不另造一套 Preference；
 * 只通过 [SettingsPreferenceFragment.ARG_CATEGORIES] / [ARG_KEYS] 过滤可见项。
 */
class SettingsCategoryFragment : ToolbarFragment(R.layout.layout_settings_category) {

    companion object {
        const val ARG_TITLE = "title"
        const val ARG_CATEGORIES = "categories"
        const val ARG_KEYS = "keys"
    }

    private val categories: Array<String>
        get() = arguments?.getStringArray(ARG_CATEGORIES) ?: emptyArray()

    private val keys: Array<String>?
        get() = arguments?.getStringArray(ARG_KEYS)?.takeIf { it.isNotEmpty() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        toolbar.setTitle(arguments?.getString(ARG_TITLE) ?: getString(R.string.settings))

        if (savedInstanceState == null) {
            val child = SettingsPreferenceFragment().apply {
                arguments = Bundle().apply {
                    putStringArray(SettingsPreferenceFragment.ARG_CATEGORIES, categories)
                    keys?.let { putStringArray(SettingsPreferenceFragment.ARG_KEYS, it) }
                }
            }
            childFragmentManager.beginTransaction()
                .replace(R.id.settings_preference_host, child as Fragment)
                .commit()
        }
    }
}
