package app.yunxia.feature.browser

import app.yunxia.core.data.FileItem
import app.yunxia.core.data.fake.FakeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GridRhythmTest {
    private fun files(kinds: String): List<FileItem> =
        kinds.mapIndexed { i, c -> FakeData.file("$i." + if (c == 'p') "jpg" else "pdf", 1) }

    private fun rows(sizes: List<CellSize>): List<List<CellSize>> {
        val rows = mutableListOf(mutableListOf<CellSize>())
        for (size in sizes) {
            if (rows.last().sumOf { it.span } + size.span > GRID_UNITS) rows += mutableListOf<CellSize>()
            rows.last() += size
        }
        return rows
    }

    @Test fun photosAlternateBetweenFeatureRowsAndThreeSquares() {
        val rows = rows(gridRhythm(files("p".repeat(16))))
        assertEquals(listOf(CellSize.Large, CellSize.Tall), rows[0])
        assertEquals(List(3) { CellSize.Square }, rows[1])
        assertEquals(List(3) { CellSize.Square }, rows[2])
        assertEquals(listOf(CellSize.Tall, CellSize.Large), rows[3])
    }

    @Test fun everyFullRowUsesItsWholeWidthAndEveryFileHasACell() {
        for (kinds in listOf("", "p", "pd", "dp", "ppd", "pdpdpdpdpp", "ddddppppddpp", "p".repeat(41))) {
            val sizes = gridRhythm(files(kinds))
            assertEquals(kinds.length, sizes.size)
            rows(sizes).dropLast(1).forEach { row -> assertEquals(kinds, GRID_UNITS, row.sumOf { it.span }) }
        }
    }

    @Test fun onlyPhotosAreEnlarged() {
        val kinds = "dppdppppdpdpppp"
        gridRhythm(files(kinds)).forEachIndexed { i, size -> if (size != CellSize.Square) assertEquals('p', kinds[i]) }
    }

    @Test fun loadingMoreKeepsEveryFinishedRow() {
        val all = "ppdpppppdppppppdpp"
        val whole = gridRhythm(files(all))
        for (n in 1..all.length) {
            val part = gridRhythm(files(all.take(n)))
            val finished = rows(part).dropLast(1).sumOf { it.size }
            assertTrue(part.take(finished) == whole.take(finished))
        }
    }
}
