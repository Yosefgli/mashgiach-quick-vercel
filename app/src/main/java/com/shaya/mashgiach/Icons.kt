package com.shaya.mashgiach

/** Small picture on each restaurant button, picked by the restaurant's name. */
object Icons {
    fun forName(name: String): Int? {
        val n = name.replace("'", "").replace("׳", "")
        return when {
            n.contains("פיסטוק") -> R.drawable.icon_pistachio
            n.contains("זעתר") -> R.drawable.icon_zaatar
            n.contains("פיצה") || n.contains("שמש") -> R.drawable.icon_pizza
            n.contains("קריספי") -> R.drawable.icon_crispy
            n.contains("באבי") -> R.drawable.icon_babi
            n.contains("פניקו") -> R.drawable.icon_sushi
            else -> null
        }
    }
}
