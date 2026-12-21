package app.twinkmapper.core

/** Ракурсы ёлки в тексте: первая строка - число светодиодов, дальше «v ширина высота» и точки «led x y вид». */
object TreeViews {
    fun encode(ledCount: Int, views: List<TreeView>): String = buildString {
        appendLine(ledCount)
        views.forEach { v ->
            appendLine("v ${v.width} ${v.height}")
            v.anchors.forEach { appendLine("${it.led} ${it.x} ${it.y} ${it.kind}") }
        }
    }

    /** null - файл повреждён. */
    fun decode(text: String): Pair<Int, List<TreeView>>? = runCatching {
        val lines = text.lines().filter { it.isNotBlank() }.map { it.trim().split(' ') }
        val views = ArrayList<TreeView>()
        var size: Pair<Int, Int>? = null
        var points = ArrayList<Anchor>()
        fun close() {
            size?.let { views.add(TreeView(it.first, it.second, points)) }
            points = ArrayList()
        }
        lines.drop(1).forEach {
            if (it[0] == "v") {
                close()
                size = it[1].toInt() to it[2].toInt()
            } else {
                points.add(Anchor(it[0].toInt(), it[1].toFloat(), it[2].toFloat(), it[3].toInt()))
            }
        }
        close()
        lines[0][0].toInt() to views
    }.getOrNull()
}
