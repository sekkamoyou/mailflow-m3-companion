package dev.mailflow.m3

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** Keep the original table around. Editing a cell must not reconstruct its neighbours. */
// Quick table sizes insert immediately, like the web table popover, with a header row.
internal val COMPOSE_TABLE_PRESETS = listOf(2 to 2, 3 to 3, 3 to 4, 4 to 4)

internal fun newTableMarkup(rows: Int, columns: Int): String {
    val r = rows.coerceIn(1, ComposerTable.MAX_ROWS)
    val c = columns.coerceIn(1, ComposerTable.MAX_COLUMNS)
    return ComposerTable.blank(r, c).render(r, c, emptyMap())
}

internal data class ComposerTable(
    val cells: List<List<String>>,
    val markup: String? = null,
    val canResize: Boolean = true,
    val canEdit: Boolean = true,
    val formats: Map<Pair<Int, Int>, Set<Format>> = emptyMap()
) {
    val columns = cells.maxOfOrNull { it.size } ?: 0

    fun render(
        rows: Int,
        columns: Int,
        changes: Map<Pair<Int, Int>, String>,
        cellFormats: Map<Pair<Int, Int>, Set<Format>> = emptyMap()
    ): String {
        require(canEdit && rows in 1..MAX_ROWS && columns in 1..MAX_COLUMNS)
        require(canResize || (rows == cells.size && columns == this.columns))
        val table = markup?.let { requireNotNull(composeDom(it).selectFirst("table")) }
            ?: Element("table").attr("cellpadding", "6").attr("border", "1").attr("style", "border-collapse:collapse")
        val originals = table.select("tr").toList()
        originals.drop(rows).forEach { it.remove() }
        val container = table.selectFirst("tbody") ?: table.appendElement("tbody")
        repeat(rows) { r ->
            val row = originals.getOrNull(r) ?: container.appendElement("tr")
            val existing = row.children().toList()
            existing.drop(columns).forEach { it.remove() }
            val width = if (canResize) columns else existing.size
            for (c in 0 until width) {
                val key = r to c
                val oldText = cells.getOrNull(r)?.getOrNull(c).orEmpty()
                val text = changes[key] ?: oldText
                val explicitFormats = cellFormats.containsKey(key)
                val targetFormats = if (explicitFormats) cellFormats[key].orEmpty() else formats[key].orEmpty()
                val originalFormats = formats[key].orEmpty()
                val formatsChanged = explicitFormats && targetFormats != originalFormats
                val originalCell = existing.getOrNull(c)
                val tag = if (r == 0 && (markup == null || existing.firstOrNull()?.normalName() == "th")) "th" else "td"
                val cell = originalCell ?: row.appendElement(tag)
                if (originalCell == null) {
                    if (targetFormats.isNotEmpty()) cell.html(wrapCellText(text, targetFormats))
                    else if (text.isNotEmpty()) cell.text(text)
                } else if (text != oldText || formatsChanged) {
                    if (targetFormats.isNotEmpty()) cell.html(wrapCellText(text, targetFormats))
                    else cell.text(text)
                }
            }
        }
        return table.outerHtml()
    }

    companion object {
        const val MAX_ROWS = 100
        const val MAX_COLUMNS = 20
        const val MAX_PASTE_ROWS = 100
        const val MAX_PASTE_COLUMNS = 20
        fun blank(rows: Int = 2, columns: Int = 2) =
            ComposerTable(List(rows.coerceIn(1, MAX_ROWS)) { List(columns.coerceIn(1, MAX_COLUMNS)) { "" } })

        fun parse(markup: String): ComposerTable {
            val table = composeDom(markup).selectFirst("table")
                ?: return ComposerTable(emptyList(), markup, canResize = false, canEdit = false)
            val rows = table.select("tr").filter { it.parents().firstOrNull { parent -> parent.normalName() == "table" } === table }
            val columns = rows.maxOfOrNull { it.childrenSize() } ?: 0
            val editable = rows.size in 1..MAX_ROWS && columns in 1..MAX_COLUMNS &&
                table.selectFirst("td table,th table") == null && rows.all { row ->
                    row.childrenSize() > 0 && row.children().all { cell ->
                        cell.normalName() in setOf("th", "td") && cell.selectFirst("img") == null
                    }
                }
            // A merged/ragged grid keeps its original cell layout.
            val rectangular = editable && rows.all { it.childrenSize() == columns } &&
                table.selectFirst("[rowspan],[colspan],tfoot") == null
            val detectedFormats = mutableMapOf<Pair<Int, Int>, Set<Format>>()
            val grid = rows.take(MAX_ROWS).mapIndexed { r, row ->
                row.children().take(MAX_COLUMNS).mapIndexed { c, cell ->
                    val uniform = uniformCellFormats(cell)
                    if (uniform.isNotEmpty()) detectedFormats[r to c] = uniform
                    cell.wholeText()
                }
            }
            return ComposerTable(grid, markup, rectangular, editable, detectedFormats)
        }

        private fun wrapCellText(text: String, formats: Set<Format>): String {
            var value = htmlText(text)
            if (Format.BOLD in formats) value = "<strong>$value</strong>"
            if (Format.ITALIC in formats) value = "<em>$value</em>"
            if (Format.UNDERLINE in formats) value = "<u>$value</u>"
            return value
        }

        // Only uniform wrappers (<b>/<strong>, <i>/<em>, <u>) survive a plain text edit;
        // mixed inline runs stay untouched until edited and then fall back to plain text.
        private fun uniformCellFormats(cell: Element): Set<Format> {
            val formats = linkedSetOf<Format>()
            var node: Node = cell
            while (true) {
                val meaningful = node.childNodes().filterNot { it is TextNode && it.isBlank }
                if (meaningful.size != 1) return emptySet()
                val child = meaningful.single()
                if (child !is Element) return if (node === cell) emptySet() else formats
                val kind = when (child.normalName()) {
                    "b", "strong" -> Format.BOLD
                    "i", "em" -> Format.ITALIC
                    "u" -> Format.UNDERLINE
                    else -> return emptySet()
                }
                if (!formats.add(kind)) return emptySet()
                node = child
            }
        }

        // Spreadsheet copies carry both text/html and text/plain; the HTML table must win so
        // cell structure survives, while a plain TSV fallback keeps its existing 10x10 bound.
        fun clipboardGrid(html: String?, text: String?): List<List<String>>? {
            val markup = html.orEmpty()
            if (tableTag.containsMatchIn(markup)) {
                val table = JsoupTable.firstTable(markup) ?: return null
                val rows = table.select("tr").filter { row ->
                    row.parents().firstOrNull { it.normalName() == "table" } === table
                }
                if (rows.isEmpty()) return null
                val entries = rows.map { row ->
                    row.children().filter { it.normalName() in setOf("th", "td") }
                        .map { it.wholeText().trim() }
                }.filter { it.isNotEmpty() }
                if (entries.isEmpty()) return null
                val columns = entries.maxOf { it.size }
                if (entries.size > MAX_PASTE_ROWS || columns > MAX_PASTE_COLUMNS) return null
                return entries.map { row -> List(columns) { row.getOrElse(it) { "" } } }
            }
            return clipboardTable(text.orEmpty())
        }

        private val tableTag = Regex("""<table[\s>]""", RegexOption.IGNORE_CASE)
        private object JsoupTable {
            fun firstTable(html: String): Element? = composeDom(html).selectFirst("table")
        }
    }
}
