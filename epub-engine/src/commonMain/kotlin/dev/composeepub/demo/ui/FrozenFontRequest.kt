package dev.composeepub.demo.ui

/** 沿用原有追加规则并兼容多看字体；书内 face 已匹配的声明不再映射。 */
internal class FrozenFontRequest(
    names: List<String>, private val bookFamilies: Set<String> = emptySet(), localPrimary: String? = null,
) {
    private fun mapped(name: String) = if (name.lowercase() in bookFamilies) name else mappedFamily(name)
    // Songti 是具体字体名。有后续候选时保留原名，避免用内置宋体抢在作者指定的后备族之前。
    private val declared = names.mapIndexed { index, name ->
        if (index < names.lastIndex && name.equals("Songti", true)) name else mapped(name)
    }
    val primary = declared.firstOrNull()
    private val bookPrimary = names.firstOrNull()?.lowercase() in bookFamilies
    val fallback = declared.drop(1).toMutableList().apply {
        // 书内 face 对应独立 native 族，即使 CSS 名与 builtin 相同也不能去掉应用默认项。
        val existing = declared.filterIndexed { i, _ -> i > 0 && names[i].lowercase() !in bookFamilies }.toMutableSet()
        (if (localPrimary == "builtin_hei" || primary == "builtin_hei" && !bookPrimary) sansChain else defaultChain).forEach { family ->
            if ((family != primary || bookPrimary) && existing.add(family)) add(family)
        }
    }.toList()
    val sequence = listOfNotNull(primary) + fallback

    companion object {
        val defaultChain = listOf("builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC")
        val sansChain = listOf(
            "PingFang SC", "Heiti SC", "Noto Sans CJK SC", "Source Han Sans SC", "Microsoft YaHei", "builtin_hei",
        )
        private val aliases = buildMap {
            listOf(
                "宋体", "simsun", "songti", "st", "song", "serif", "思源宋体", "sourcehanserif", "sourcehanserifsc",
                "sourcehanserifcn", "sourcehanseriftc", "notoserifcjksc", "notoserifcjk", "dk-songti", "dk-xiaobiaosong", "dk-serif", "仿宋",
                "fangsong", "dk-fangsong", "stfangsong", "华文仿宋",
            ).forEach { put(it, "builtin_song") }
            listOf("楷体", "kaiti", "kt", "stkaiti", "kai", "dk-kaiti").forEach { put(it, "builtin_kai") }
            listOf(
                "dk-heiti", "dk-xiheiti", "黑体", "simhei", "heiti", "sans-serif", "微软雅黑", "microsoftyahei", "yahei", "苹方", "pingfang",
                "pingfangsc", "思源黑体", "sourcehansans", "sourcehansanssc", "sourcehansanscn", "sourcehansanstc",
                "notosanscjksc", "notosanscjk",
            ).forEach { put(it, "builtin_hei") }
        }
        private val approximateAliases = setOf(
            "仿宋", "fangsong", "dk-fangsong", "stfangsong", "华文仿宋", "dk-xiaobiaosong", "小标宋",
        )
        private val whitespace = Regex("\\s+|[\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff]+")

        private fun mappedFamily(name: String): String = when (name.lowercase()) {
            // 缺少旗黑时按黑体族回退，不能让 local() 误报命中而跳过书内字体文件。
            "ht", "汉仪旗黑50s", "hyqihei-50s" -> "builtin_hei"
            "dk-code" -> "monospace"
            "dk-symbol" -> "Symbol"
            else -> localAlias(name) ?: name
        }

        /** 仅输入别名可命中；canonical 输出名和未知系统名不是 local 来源。 */
        fun localAlias(name: String): String? {
            val raw = name.trim { it.isWhitespace() || it == '\ufeff' }
            val lower = raw.lowercase()
            return aliases[raw] ?: aliases[lower] ?: aliases[lower.replace(whitespace, "")]
        }

        /** 仿宋和小标宋只能作为宋体回退，不能冒充同名 local 字面量阻断作者随书字体。 */
        fun approximateLocalAlias(name: String): Boolean {
            val normalized = name.trim { it.isWhitespace() || it == '\ufeff' }.lowercase().replace(whitespace, "")
            return normalized in approximateAliases
        }
    }
}
