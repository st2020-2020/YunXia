package app.yunxia.feature.browser

import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind

/** Size of one file in the grid, in sixths of a row. Both cells of a feature row share the tall height. */
internal enum class CellSize(val span: Int) { Square(2), Large(4), Tall(2), Half(3) }

internal const val GRID_UNITS = 6

/**
 * Rows of three squares. Every third row shows two photos instead, one large and one tall, and the large one
 * changes sides. Only photos are enlarged; a row never depends on files after it, so loading more never moves
 * what is already on screen (except in an unfinished last row).
 */
internal fun gridRhythm(files: List<FileItem>): List<CellSize> {
    val out = ArrayList<CellSize>(files.size)
    var row = 0
    while (out.size < files.size) {
        val i = out.size
        if (row % 3 == 0 && isPhoto(files[i]) && files.getOrNull(i + 1)?.let(::isPhoto) == true) {
            if (row % 6 == 0) {
                out += CellSize.Large; out += CellSize.Tall
            } else {
                out += CellSize.Tall; out += CellSize.Large
            }
        } else repeat(minOf(3, files.size - i)) { out += CellSize.Square }
        row++
    }
    return out
}

private fun isPhoto(item: FileItem) = item is FileItem.File && item.kind == FileKind.Image
