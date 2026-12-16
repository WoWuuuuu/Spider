package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.ProxyEntity

/**
 * 从节点名猜地区码 —— Spider 的数据模型里没有国家字段，只能从名字取。
 * 只用于列表上的地区牌和「地区筛选」，猜不出就返回 ""，不影响任何功能。
 */
object NodeRegion {

    private val rules = listOf(
        "香港" to "HK", "hk" to "HK", "hongkong" to "HK", "hong kong" to "HK",
        "日本" to "JP", "jp" to "JP", "japan" to "JP", "东京" to "JP", "tokyo" to "JP",
        "美国" to "US", "us" to "US", "usa" to "US", "洛杉矶" to "US", "la" to "US",
        "新加坡" to "SG", "sg" to "SG", "singapore" to "SG",
        "台湾" to "TW", "tw" to "TW", "taiwan" to "TW",
        "韩国" to "KR", "kr" to "KR", "korea" to "KR", "首尔" to "KR", "seoul" to "KR",
        "英国" to "UK", "uk" to "UK", "london" to "UK", "伦敦" to "UK",
        "德国" to "DE", "de" to "DE", "germany" to "DE", "法兰克福" to "DE",
        "法国" to "FR", "fr" to "FR", "france" to "FR", "巴黎" to "FR",
        "俄罗斯" to "RU", "ru" to "RU", "russia" to "RU", "莫斯科" to "RU",
        "澳大利亚" to "AU", "au" to "AU", "australia" to "AU", "悉尼" to "AU",
        "加拿大" to "CA", "ca" to "CA", "canada" to "CA",
        "印度" to "IN", "in" to "IN", "india" to "IN", "孟买" to "IN",
        "土耳其" to "TR", "伊斯坦布尔" to "TR", "turkey" to "TR", "istanbul" to "TR",
        "瑞典" to "SE", "斯德哥尔摩" to "SE", "sweden" to "SE", "stockholm" to "SE",
        "波兰" to "PL", "华沙" to "PL", "poland" to "PL", "warsaw" to "PL",
        "荷兰" to "NL", "阿姆斯特丹" to "NL", "netherlands" to "NL", "amsterdam" to "NL",
        "瑞士" to "CH", "苏黎世" to "CH", "switzerland" to "CH", "zurich" to "CH",
        "意大利" to "IT", "米兰" to "IT", "italy" to "IT",
        "西班牙" to "ES", "马德里" to "ES", "spain" to "ES",
        "葡萄牙" to "PT", "里斯本" to "PT", "portugal" to "PT",
        "奥地利" to "AT", "维也纳" to "AT", "austria" to "AT",
        "比利时" to "BE", "布鲁塞尔" to "BE", "belgium" to "BE",
        "爱尔兰" to "IE", "都柏林" to "IE", "ireland" to "IE",
        "芬兰" to "FI", "赫尔辛基" to "FI", "finland" to "FI",
        "挪威" to "NO", "奥斯陆" to "NO", "norway" to "NO",
        "丹麦" to "DK", "哥本哈根" to "DK", "denmark" to "DK",
        "捷克" to "CZ", "布拉格" to "CZ", "czech" to "CZ",
        "乌克兰" to "UA", "基辅" to "UA", "ukraine" to "UA",
        "以色列" to "IL", "特拉维夫" to "IL", "israel" to "IL",
        "阿联酋" to "AE", "迪拜" to "AE", "dubai" to "AE",
        "沙特" to "SA", "saudi" to "SA",
        "埃及" to "EG", "egypt" to "EG",
        "巴西" to "BR", "圣保罗" to "BR", "brazil" to "BR",
        "阿根廷" to "AR", "argentina" to "AR",
        "墨西哥" to "MX", "mexico" to "MX",
        "泰国" to "TH", "曼谷" to "TH", "thailand" to "TH", "bangkok" to "TH",
        "越南" to "VN", "胡志明" to "VN", "vietnam" to "VN",
        "马来西亚" to "MY", "吉隆坡" to "MY", "malaysia" to "MY",
        "菲律宾" to "PH", "马尼拉" to "PH", "philippines" to "PH",
        "印度尼西亚" to "ID", "印尼" to "ID", "雅加达" to "ID", "indonesia" to "ID",
        "柬埔寨" to "KH", "金边" to "KH", "cambodia" to "KH",
        "澳门" to "MO", "mongolia" to "MN", "蒙古" to "MN",
        "哈萨克" to "KZ", "kazakhstan" to "KZ",
        "巴基斯坦" to "PK", "pakistan" to "PK",
        "孟加拉" to "BD", "bangladesh" to "BD",
        "南非" to "ZA", "south africa" to "ZA",
        "新西兰" to "NZ", "new zealand" to "NZ", "奥克兰" to "NZ",
        "罗马尼亚" to "RO", "romania" to "RO",
        "匈牙利" to "HU", "hungary" to "HU",
        "希腊" to "GR", "greece" to "GR",
        "冰岛" to "IS", "iceland" to "IS",
        "卢森堡" to "LU", "luxembourg" to "LU",
        "保加利亚" to "BG", "bulgaria" to "BG",
        "塞尔维亚" to "RS", "serbia" to "RS",
        "克罗地亚" to "HR", "croatia" to "HR",
        "斯洛伐克" to "SK", "slovakia" to "SK",
        "斯洛文尼亚" to "SI", "slovenia" to "SI",
        "立陶宛" to "LT", "lithuania" to "LT",
        "拉脱维亚" to "LV", "latvia" to "LV",
        "爱沙尼亚" to "EE", "estonia" to "EE",
        "摩尔多瓦" to "MD", "moldova" to "MD",
        "亚美尼亚" to "AM", "armenia" to "AM",
        "格鲁吉亚" to "GE", "georgia" to "GE",
        "阿塞拜疆" to "AZ", "azerbaijan" to "AZ",
        "悉尼" to "AU", "墨尔本" to "AU", "sydney" to "AU",
        "多伦多" to "CA", "温哥华" to "CA", "toronto" to "CA", "vancouver" to "CA",
        "圣何塞" to "US", "硅谷" to "US", "纽约" to "US", "西雅图" to "US", "芝加哥" to "US", "达拉斯" to "US",
        "洛杉矶" to "US", "new york" to "US", "seattle" to "US", "chicago" to "US", "dallas" to "US",
        "新加坡" to "SG", "狮城" to "SG",
    )

    fun codeOf(entity: ProxyEntity): String {
        val name = runCatching { entity.displayName() }.getOrDefault("").lowercase()
        // 英文短码用词边界，避免 "us" 命中 "plus"；中文按包含。
        for ((key, code) in rules) {
            if (key.length <= 2 && key.first().isAsciiLetter()) {
                if (Regex("\\b$key\\b").containsMatchIn(name)) return code
            } else if (name.contains(key)) {
                return code
            }
        }
        return ""
    }

    private fun Char.isAsciiLetter() = this in 'a'..'z'

    /** 地区码 → 国旗 emoji（UK 用 GB 的旗帜），猜不出给个地球。 */
    fun flagOf(code: String): String {
        if (code.isBlank()) return "🌐"
        val iso = when (code.uppercase()) {
            "UK" -> "GB"
            else -> code.uppercase()
        }
        if (iso.length != 2 || iso.any { it !in 'A'..'Z' }) return "🌐"
        val sb = StringBuilder()
        for (c in iso) sb.appendCodePoint(0x1F1E6 + (c - 'A'))
        return sb.toString()
    }
}
