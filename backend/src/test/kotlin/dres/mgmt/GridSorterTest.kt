package dres.mgmt

import dev.dres.mgmt.map.AssignmentSolver
import dev.dres.mgmt.map.GridSorter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

/**
 * Tests for [GridSorter], which arranges vectors on a grid so that similar vectors are close to each other, and for
 * the [AssignmentSolver] it uses.
 */
class GridSorterTest {

    /**
     * How well a grid is sorted: the mean squared distance of the vectors in neighbouring cells, divided by the mean
     * squared distance of any two vectors. About 1 for a random arrangement; the smaller, the better.
     */
    private fun neighbourRatio(order: IntArray, columns: Int, dimensions: Int, vectors: FloatArray): Double {
        val count = order.size
        fun distance(a: Int, b: Int): Double {
            var sum = 0.0
            for (k in 0 until dimensions) {
                val difference = vectors[a * dimensions + k] - vectors[b * dimensions + k]
                sum += difference * difference
            }
            return sum
        }
        var neighbours = 0.0
        var pairs = 0
        for (cell in 0 until count) {
            if (cell % columns + 1 < columns && cell + 1 < count) {
                neighbours += distance(order[cell], order[cell + 1])
                pairs++
            }
            if (cell + columns < count) {
                neighbours += distance(order[cell], order[cell + columns])
                pairs++
            }
        }
        var all = 0.0
        var samples = 0
        val random = Random(99)
        repeat(20_000) {
            val a = random.nextInt(count)
            val b = random.nextInt(count)
            if (a != b) {
                all += distance(a, b)
                samples++
            }
        }
        return (neighbours / pairs) / (all / samples)
    }

    private fun isRearrangement(order: IntArray, count: Int) = order.size == count && order.toSet() == (0 until count).toSet()

    @Test
    fun `the solver finds the cheapest assignment`() {
        val random = Random(5)
        val solver = AssignmentSolver(9)
        repeat(500) {
            val n = 1 + random.nextInt(7)
            val cost = DoubleArray(n * n) { random.nextDouble() * 10 }
            val result = IntArray(n)
            solver.solve(cost, n, result)
            assertEquals((0 until n).toSet(), result.toSet(), "Every column is given to one row")
            val found = (0 until n).sumOf { cost[it * n + result[it]] }

            /* All assignments, one after the other. */
            var best = Double.MAX_VALUE
            val columns = IntArray(n) { it }
            fun search(row: Int, sum: Double) {
                if (row == n) {
                    best = minOf(best, sum)
                    return
                }
                for (j in row until n) {
                    val swapped = columns[row]
                    columns[row] = columns[j]
                    columns[j] = swapped
                    search(row + 1, sum + cost[row * n + columns[row]])
                    columns[j] = columns[row]
                    columns[row] = swapped
                }
            }
            search(0, 0.0)
            assertEquals(best, found, 1e-9)
        }
        /* Rows that all prefer the same column: the one that loses least by giving way gets the other one. */
        val result = IntArray(2)
        solver.solve(doubleArrayOf(1.0, 2.0, 1.0, 5.0), 2, result)
        assertEquals(listOf(1, 0), result.toList())
        assertThrows(IllegalArgumentException::class.java) { AssignmentSolver(2).solve(DoubleArray(9), 3, IntArray(3)) }
    }

    @Test
    fun `random colours end up next to similar colours`() {
        val random = Random(1)
        val count = 1024
        val colours = FloatArray(count * 3) { random.nextFloat() }
        val unsorted = neighbourRatio(IntArray(count) { it }, 32, 3, colours)
        assertTrue(unsorted > 0.8, "Unsorted, neighbours are as different as any two colours: $unsorted")

        val sorter = GridSorter(32, 32, count, 3, colours)
        val reported = ArrayList<Int>()
        val order = sorter.sort({ reported.add(it) })
        assertTrue(isRearrangement(order, count), "Every colour has exactly one cell")
        assertEquals((1..sorter.passes).toList(), reported, "Every pass is reported")
        val sorted = neighbourRatio(order, 32, 3, colours)
        assertTrue(sorted < 0.08, "Sorted, neighbours are far more alike than any two colours: $sorted")
    }

    @Test
    fun `the same seed gives the same arrangement, another seed another one`() {
        val random = Random(2)
        val vectors = FloatArray(300 * 5) { random.nextFloat() }
        val first = GridSorter(18, 17, 300, 5, vectors, seed = 42).sort()
        val second = GridSorter(18, 17, 300, 5, vectors, seed = 42).sort()
        val other = GridSorter(18, 17, 300, 5, vectors, seed = 43).sort()
        assertEquals(first.toList(), second.toList())
        assertTrue(first.toList() != other.toList())
        assertTrue(isRearrangement(other, 300))
    }

    @Test
    fun `a grid whose last row is filled in part keeps its empty cells at the end`() {
        /* 27 vectors of two kinds on a grid of 6 x 5: three cells stay empty. */
        val random = Random(3)
        val count = 27
        val vectors = FloatArray(count * 2) { index -> (if ((index / 2) % 2 == 0) 0f else 10f) + random.nextFloat() }
        val order = GridSorter(6, 5, count, 2, vectors).sort()
        assertTrue(isRearrangement(order, count))
        /* The two kinds are apart: few neighbours are of different kinds (in the order of their numbers, every second pair in a row is). */
        var mixed = 0
        for (cell in 0 until count) {
            if (cell % 6 + 1 < 6 && cell + 1 < count && order[cell] % 2 != order[cell + 1] % 2) mixed++
            if (cell + 6 < count && order[cell] % 2 != order[cell + 6] % 2) mixed++
        }
        assertTrue(mixed <= 9, "Neighbours of different kinds: $mixed")
    }

    @Test
    fun `clusters of vectors with many values stay together`() {
        /* Four kinds of vectors with 39 values, as the colours of thumbnails have. */
        val random = Random(4)
        val count = 400
        val centres = Array(4) { FloatArray(39) { random.nextFloat() * 100 } }
        val vectors = FloatArray(count * 39) { index -> centres[(index / 39) % 4][index % 39] + random.nextFloat() * 5 }
        val order = GridSorter(20, 20, count, 39, vectors).sort()
        assertTrue(isRearrangement(order, count))
        var mixed = 0
        var pairs = 0
        for (cell in 0 until count) {
            if (cell % 20 + 1 < 20) {
                pairs++
                if (order[cell] % 4 != order[cell + 1] % 4) mixed++
            }
            if (cell + 20 < count) {
                pairs++
                if (order[cell] % 4 != order[cell + 20] % 4) mixed++
            }
        }
        assertTrue(mixed < pairs / 6, "Of $pairs pairs of neighbours, $mixed are of different kinds")
    }

    @Test
    fun `grids of every shape are sorted`() {
        val random = Random(6)
        for ((columns, rows, count) in listOf(Triple(1, 1, 1), Triple(1, 1, 0), Triple(2, 1, 2), Triple(1, 7, 7), Triple(9, 1, 8), Triple(3, 2, 5), Triple(2, 2, 3), Triple(40, 3, 118))) {
            val vectors = FloatArray(count * 3) { random.nextFloat() }
            val sorter = GridSorter(columns, rows, count, 3, vectors)
            var passes = 0
            val order = sorter.sort({ passes = it })
            assertTrue(isRearrangement(order, count), "$columns x $rows with $count vectors")
            assertEquals(sorter.passes, passes, "$columns x $rows with $count vectors")
        }
        assertThrows(IllegalArgumentException::class.java) { GridSorter(2, 2, 5, 3, FloatArray(15)) }
        assertThrows(IllegalArgumentException::class.java) { GridSorter(2, 2, 4, 3, FloatArray(11)) }
        assertThrows(IllegalArgumentException::class.java) { GridSorter(0, 2, 0, 3, FloatArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { GridSorter(2, 2, 4, 3, FloatArray(12), decay = 1.0) }
    }

    @Test
    fun `sorting stops when it is cancelled`() {
        val random = Random(7)
        val vectors = FloatArray(900 * 3) { random.nextFloat() }
        var passes = 0
        assertThrows(GridSorter.CancelledException::class.java) {
            GridSorter(30, 30, 900, 3, vectors).sort({ passes = it }, { passes >= 3 })
        }
        assertEquals(3, passes)
    }
}
