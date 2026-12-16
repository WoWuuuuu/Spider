package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.RuleEntity

/**
 * 根据规则名 / 域名 / 出口类型挑一个矢量图标。
 * 只做「看一眼就知道这条规则大概干嘛」的语义提示，不影响匹配逻辑。
 */
object RuleIconMapper {

    fun iconFor(rule: RuleEntity): Int {
        val text = (rule.name + " " + rule.domains + " " + rule.config).lowercase()
        return when {
            // 中文直接包含即可；英文短词用分词边界，避免 "ad" 命中 "upload"。
            containsCn(text, "广告", "拦截", "屏蔽", "追踪") || containsToken(text, "ad", "ads", "block", "reject", "tracker") ->
                R.drawable.ic_baseline_warning_24
            containsCn(text, "国内", "直连", "中国", "本地", "局域网") || containsToken(text, "direct", "cn", "china", "local", "lan") ->
                R.drawable.ic_baseline_domain_24
            containsCn(text, "流媒体", "视频", "媒体") || containsToken(text, "stream", "video", "netflix", "youtube", "spotify", "disney", "hbo") ->
                R.drawable.ic_baseline_stream_24
            containsToken(text, "dns") -> R.drawable.ic_action_dns
            containsCn(text, "搜索", "学习") || containsToken(text, "google", "search", "learn") ->
                R.drawable.ic_baseline_manage_search_24
            rule.outbound == -2L -> R.drawable.ic_baseline_warning_24
            rule.outbound == -1L -> R.drawable.ic_baseline_domain_24
            else -> R.drawable.ic_baseline_rule_folder_24
        }
    }

    private fun containsCn(text: String, vararg keys: String) = keys.any { text.contains(it) }

    private fun containsToken(text: String, vararg keys: String): Boolean {
        val tokens = text.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        return keys.any { tokens.contains(it) }
    }
}
