package dev.dres.mgmt.map

import java.util.SplittableRandom
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Solves small linear assignment problems: given the cost of every pairing of n rows with n columns, it finds the
 * pairing of all rows with all columns that costs least in total (Hungarian method with potentials, O(n³)).
 *
 * @param size The largest n this solver is used for.
 */
class AssignmentSolver(size: Int) {
    private val u = DoubleArray(size + 1)
    private val v = DoubleArray(size + 1)
    private val least = DoubleArray(size + 1)
    private val owner = IntArray(size + 1)
    private val way = IntArray(size + 1)
    private val used = BooleanArray(size + 1)

    /**
     * @param cost The cost of giving row i column j, at position i * n + j.
     * @param n The number of rows and of columns.
     * @param result Receives, for every row, the column it is given.
     */
    fun solve(cost: DoubleArray, n: Int, result: IntArray) {
        require(n < this.u.size) { "This solver is too small for $n rows." }
        java.util.Arrays.fill(this.u, 0, n + 1, 0.0)
        java.util.Arrays.fill(this.v, 0, n + 1, 0.0)
        java.util.Arrays.fill(this.owner, 0, n + 1, 0)
        /* Rows and columns are counted from 1 here; column 0 stands for "no column yet". */
        for (row in 1..n) {
            this.owner[0] = row
            var column = 0
            java.util.Arrays.fill(this.least, 0, n + 1, Double.POSITIVE_INFINITY)
            java.util.Arrays.fill(this.used, 0, n + 1, false)
            do {
                this.used[column] = true
                val current = this.owner[column]
                var delta = Double.POSITIVE_INFINITY
                var next = 0
                val base = (current - 1) * n - 1
                for (j in 1..n) {
                    if (!this.used[j]) {
                        val reduced = cost[base + j] - this.u[current] - this.v[j]
                        if (reduced < this.least[j]) {
                            this.least[j] = reduced
                            this.way[j] = column
                        }
                        if (this.least[j] < delta) {
                            delta = this.least[j]
                            next = j
                        }
                    }
                }
                for (j in 0..n) {
                    if (this.used[j]) {
                        this.u[this.owner[j]] += delta
                        this.v[j] -= delta
                    } else {
                        this.least[j] -= delta
                    }
                }
                column = next
            } while (this.owner[column] != 0)
            do {
                val previous = this.way[column]
                this.owner[column] = this.owner[previous]
                column = previous
            } while (column != 0)
        }
        for (j in 1..n) {
            result[this.owner[j] - 1] = j - 1
        }
    }
}

/**
 * Arranges vectors on a grid so that vectors that are similar end up close to each other - e.g., the colours of
 * thumbnails, so that a map of the thumbnails becomes a map of colours.
 *
 * The method is Fast Linear Assignment Sorting (FLAS) by K. U. Barthel, N. Hezel, K. Jung and K. Schall ("Improved
 * Evaluation and Generation of Grid Layouts using Distance Preservation Quality and Linear Assignment Sorting",
 * Computer Graphics Forum 42(1), 2023), implemented from the description in that paper:
 *
 * The vectors start at random cells. A copy of the grid is blurred with a box filter, so that every cell of the
 * copy holds the average of the vectors around it: what a vector should look like to fit in there. Then, many
 * times over, a handful of vectors from one neighbourhood are taken off the grid and put back in the way that fits
 * the blurred copy best, which is a small linear assignment problem. This is repeated with an ever smaller radius
 * of the blur and of the neighbourhoods: first the vectors find their region of the grid, in the end their cell.
 *
 * The time this takes grows with the number of vectors, not with its square, which makes the method usable for
 * tens of thousands of vectors and more. (Sorting with a learned permutation matrix, as in "Creating Sorted Grid
 * Layouts with Gradient-based Optimization" by the same group, 2024, reaches a somewhat better order for a few
 * hundred vectors, but needs a matrix with as many rows and columns as there are vectors.)
 *
 * The grid is filled row by row; if there are fewer vectors than cells, the last cells stay empty.
 *
 * @param columns The number of columns of the grid.
 * @param rows The number of rows of the grid.
 * @param count The number of vectors; at most columns * rows.
 * @param dimensions The number of values of a vector.
 * @param vectors The vectors, one after the other; similarity is the Euclidean distance.
 * @param seed The same seed gives the same arrangement for the same vectors.
 * @param candidates The number of vectors that are put back together (9 in the paper).
 * @param decay The factor by which the radius shrinks from pass to pass (0.93 in the paper); closer to 1 is slower
 * and gives a better order.
 * @param samples How many times per pass every vector is taken off the grid, on average.
 */
class GridSorter(
    private val columns: Int,
    private val rows: Int,
    private val count: Int,
    private val dimensions: Int,
    private val vectors: FloatArray,
    seed: Long = 1L,
    private val candidates: Int = 9,
    private val decay: Double = 0.93,
    private val samples: Double = 1.0
) {
    /** Thrown by [sort] when it has been cancelled. */
    class CancelledException : RuntimeException("Sorting has been cancelled.")

    private val cells = this.columns * this.rows
    private val random = SplittableRandom(seed)

    /** The vector at every cell (its number), or -1 for an empty cell. */
    private val grid = IntArray(this.cells) { if (it < this.count) it else -1 }

    /** The blurred copy of the grid. */
    private val blurred = FloatArray(this.cells * this.dimensions)

    private val rowSums = DoubleArray((this.columns + 1) * (this.dimensions + 1))
    private val columnSums = DoubleArray((this.rows + 1) * (this.dimensions + 1))
    /** The sums along the rows, per cell; single precision is enough for the sum of a window, and this is the largest array there is. */
    private val partial = FloatArray(this.cells * (this.dimensions + 1))

    private val solver = AssignmentSolver(this.candidates)
    private val chosen = IntArray(this.candidates)
    private val taken = IntArray(this.candidates)
    private val assignment = IntArray(this.candidates)
    private val cost = DoubleArray(this.candidates * this.candidates)

    init {
        require(this.columns > 0 && this.rows > 0) { "A grid has at least one cell." }
        require(this.count in 0..this.cells) { "There are more vectors than cells." }
        require(this.dimensions > 0 && this.vectors.size >= this.count * this.dimensions) { "There are fewer values than the vectors need." }
        require(this.candidates >= 2) { "At least two vectors have to be put back together." }
        require(this.decay > 0.0 && this.decay < 1.0) { "The radius has to shrink." }
        require(this.samples > 0.0) { "Every pass has to move something." }
    }

    /** The number of passes [sort] makes. */
    val passes: Int
        get() {
            val start = max(this.columns, this.rows) * 0.5
            return if (this.count < 2 || start <= 1.0) 1 else 1 + ceil(ln(start) / -ln(this.decay)).toInt()
        }

    /**
     * Arranges the vectors.
     *
     * @param progress Called after every pass with the number of passes done so far.
     * @param cancelled Asked before every pass; sorting stops with a [CancelledException] once it returns true.
     * @return For every cell that holds a vector (the cells 0 until [count], row by row), the number of that vector.
     */
    fun sort(progress: (Int) -> Unit = {}, cancelled: () -> Boolean = { false }): IntArray {
        /* A random start. */
        for (i in this.count - 1 downTo 1) {
            val j = this.random.nextInt(i + 1)
            val swapped = this.grid[i]
            this.grid[i] = this.grid[j]
            this.grid[j] = swapped
        }
        if (this.count >= 2) {
            var radius = max(this.columns, this.rows) * 0.5
            var done = 0
            while (true) {
                if (cancelled()) throw CancelledException()
                val reach = max(1, radius.roundToInt())
                blur(min(reach, max(1, this.columns / 2)), min(reach, max(1, this.rows / 2)))
                rearrange(reach)
                progress(++done)
                if (radius <= 1.0) break
                radius *= this.decay
            }
        } else {
            progress(1)
        }
        return this.grid.copyOf(this.count)
    }

    /**
     * Fills [blurred]: every cell gets the average of the vectors in the window of the given reach around it.
     * Empty cells and what lies beyond the edge of the grid do not count.
     */
    private fun blur(reachX: Int, reachY: Int) {
        val d = this.dimensions
        val width = d + 1 /* The values of a vector and, last, how many vectors have been added up. */

        /* Along the rows ... */
        for (y in 0 until this.rows) {
            java.util.Arrays.fill(this.rowSums, 0, width, 0.0)
            for (x in 0 until this.columns) {
                val vector = this.grid[y * this.columns + x]
                val from = x * width
                val to = from + width
                if (vector >= 0) {
                    val source = vector * d
                    for (k in 0 until d) this.rowSums[to + k] = this.rowSums[from + k] + this.vectors[source + k]
                    this.rowSums[to + d] = this.rowSums[from + d] + 1.0
                } else {
                    for (k in 0..d) this.rowSums[to + k] = this.rowSums[from + k]
                }
            }
            for (x in 0 until this.columns) {
                val low = max(0, x - reachX) * width
                val high = (min(this.columns - 1, x + reachX) + 1) * width
                val target = (y * this.columns + x) * width
                for (k in 0..d) this.partial[target + k] = (this.rowSums[high + k] - this.rowSums[low + k]).toFloat()
            }
        }

        /* ... and along the columns. */
        for (x in 0 until this.columns) {
            java.util.Arrays.fill(this.columnSums, 0, width, 0.0)
            for (y in 0 until this.rows) {
                val source = (y * this.columns + x) * width
                val from = y * width
                val to = from + width
                for (k in 0..d) this.columnSums[to + k] = this.columnSums[from + k] + this.partial[source + k]
            }
            for (y in 0 until this.rows) {
                val low = max(0, y - reachY) * width
                val high = (min(this.rows - 1, y + reachY) + 1) * width
                val target = (y * this.columns + x) * d
                val weight = this.columnSums[high + d] - this.columnSums[low + d]
                if (weight > 0.0) {
                    for (k in 0 until d) this.blurred[target + k] = ((this.columnSums[high + k] - this.columnSums[low + k]) / weight).toFloat()
                } else {
                    for (k in 0 until d) this.blurred[target + k] = 0f
                }
            }
        }
    }

    /** One pass: takes groups of vectors from neighbourhoods of the given reach off the grid and puts them back where they fit best. */
    private fun rearrange(reach: Int) {
        val windowWidth = min(2 * reach + 1, this.columns)
        val windowHeight = min(2 * reach + 1, this.rows)
        val area = windowWidth * windowHeight
        val iterations = max(1, (this.samples * this.cells / this.candidates).toInt())
        /* A small window is listed and shuffled; from a large one, cells are drawn until enough are found. */
        val listed = if (area <= 4 * this.candidates) IntArray(area) else null

        for (iteration in 0 until iterations) {
            val centre = this.random.nextInt(this.cells)
            val left = (centre % this.columns - windowWidth / 2).coerceIn(0, this.columns - windowWidth)
            val top = (centre / this.columns - windowHeight / 2).coerceIn(0, this.rows - windowHeight)

            var found = 0
            if (listed != null) {
                var available = 0
                for (dy in 0 until windowHeight) {
                    for (dx in 0 until windowWidth) {
                        val cell = (top + dy) * this.columns + left + dx
                        if (this.grid[cell] >= 0) listed[available++] = cell
                    }
                }
                while (found < this.candidates && available > 0) {
                    val pick = this.random.nextInt(available)
                    this.chosen[found++] = listed[pick]
                    listed[pick] = listed[--available]
                }
            } else {
                var attempts = 0
                while (found < this.candidates && attempts < 8 * this.candidates) {
                    attempts++
                    val cell = (top + this.random.nextInt(windowHeight)) * this.columns + left + this.random.nextInt(windowWidth)
                    if (this.grid[cell] < 0) continue
                    var known = false
                    for (i in 0 until found) {
                        if (this.chosen[i] == cell) {
                            known = true
                            break
                        }
                    }
                    if (!known) this.chosen[found++] = cell
                }
            }
            if (found < 2) continue

            /* What it costs to put each of the vectors at each of the cells: how far it is from what the blurred grid holds there. */
            val d = this.dimensions
            for (i in 0 until found) {
                val vector = this.grid[this.chosen[i]]
                this.taken[i] = vector
                val source = vector * d
                for (j in 0 until found) {
                    val target = this.chosen[j] * d
                    var sum = 0.0
                    for (k in 0 until d) {
                        val difference = this.vectors[source + k] - this.blurred[target + k]
                        sum += difference * difference
                    }
                    this.cost[i * found + j] = sum
                }
            }
            this.solver.solve(this.cost, found, this.assignment)
            for (i in 0 until found) {
                this.grid[this.chosen[this.assignment[i]]] = this.taken[i]
            }
        }
    }
}
