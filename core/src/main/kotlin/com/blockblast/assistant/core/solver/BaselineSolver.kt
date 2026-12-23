package com.blockblast.assistant.core.solver

import com.blockblast.assistant.core.model.Board
import com.blockblast.assistant.core.model.Piece
import com.blockblast.assistant.core.rules.Placement
import com.blockblast.assistant.core.rules.RulesEngine

class CancellationToken {
    @Volatile
    var isCancelled: Boolean = false
        private set

    fun cancel() { isCancelled = true }
}

/** [maxMillis] = null disables the wall-clock limit, which makes a run fully deterministic. */
data class SearchBudget(val maxNodes: Long = 200_000L, val maxMillis: Long? = 1_000L)

data class Move(
    val pieceIndex: Int,
    val piece: Piece,
    val x: Int,
    val y: Int,
    val rowsCleared: Int,
    val colsCleared: Int,
)

/**
 * One candidate first move with the best continuation found for it.
 * [heuristicScore] is an internal search value: NOT the game score, and NOT a guarantee of optimality.
 */
data class RankedMove(
    val first: Move,
    val sequence: List<Move>,
    val heuristicScore: Double,
)

data class SearchResult(
    val ranked: List<RankedMove>,
    val nodesExplored: Long,
    /** False when the budget ran out or the search was cancelled; scores of cut-off branches are then approximate. */
    val completed: Boolean,
    val cancelled: Boolean,
    val elapsedMillis: Long,
)

/**
 * Combo-only ranking, in order of weight:
 *  1. every visible piece still fits (EvalWeights.unplacedPiece),
 *  2. the combo is never dropped (no [STREAK_LIMIT] placements in a row without a clear),
 *  3. more clearing placements, and a good chance the NEXT pieces can keep the combo going,
 *  4. room for whatever shape comes next,
 *  5. board shape, only to separate near-equal positions.
 * Multi-line clears get a small bonus only: two separate clears extend a combo further than one double.
 * A clear may be held back for a later piece in the same tray when that leaves a longer window.
 */
private const val STREAK_LIMIT = 3
private const val BROKEN = -1e11
/** Larger than every board-quality term together (at most about 6.5e9), so a clear always beats a tidier board. */
private const val PER_CLEAR = 2e10
private const val PER_EXTRA_LINE = 3e7
private const val KEEP_GOING = 3e9
private const val ROOM = 2e9
/** Per placement still left before the combo drops. */
private const val WINDOW = 5e8
private const val SHAPE = 1e6
/** Keeps a move the budget never finished exploring below the ones that were checked. */
private const val UNSEARCHED = -5e10

private fun gapAfter(gap: Int, lines: Int): Int = if (lines > 0) 0 else minOf(gap + 1, STREAK_LIMIT)

private fun moveValue(gap: Int, lines: Int): Double = when {
    lines > 0 -> PER_CLEAR + PER_EXTRA_LINE * (lines - 1)
    gap == STREAK_LIMIT - 1 -> BROKEN
    else -> 0.0
}

private fun endValue(board: Board, gap: Int): Double {
    val outlook = ComboOutlook.of(board)
    // Rough chance of another clear in time: each placement left in the window is a try with up to 3 pieces.
    // A combo already lost counts as a fresh window for starting the next one.
    val tries = 3 * (if (gap >= STREAK_LIMIT) STREAK_LIMIT else STREAK_LIMIT - gap)
    val keepGoing = 1.0 - Math.pow(1.0 - outlook.clearing, tries.toDouble())
    return WINDOW * (STREAK_LIMIT - gap) + KEEP_GOING * keepGoing + ROOM * outlook.fitting * outlook.fitting
}

/**
 * Stage B baseline: exhaustive depth-first search over every ordering and placement of the visible pieces,
 * with no pruning; repeated positions are solved once (same results, less work).
 *
 * Every legal first move is always returned, even when the budget expires or the search is cancelled;
 * in that case unexplored continuations are scored by evaluating the board as it stands.
 * Pieces that are equal in shape are searched once (duplicate orderings are skipped).
 */
class BaselineSolver(
    private val rules: RulesEngine = RulesEngine(),
    private val evaluator: BoardEvaluator = BoardEvaluator(),
) {
    fun search(
        board: Board,
        pieces: List<Piece>,
        budget: SearchBudget = SearchBudget(),
        token: CancellationToken = CancellationToken(),
        /** Placements made since the last line clear, carried over from earlier trays. */
        sinceClear: Int = 0,
    ): SearchResult {
        require(pieces.isNotEmpty()) { "At least one piece is required" }
        return Run(board, pieces, budget, token, sinceClear.coerceIn(0, STREAK_LIMIT)).execute()
    }

    private data class Key(val bits: Long, val remaining: Int, val gap: Int)

    private class Outcome(val value: Double, val moves: List<Move>)

    private inner class Run(
        private val board: Board,
        private val pieces: List<Piece>,
        private val budget: SearchBudget,
        private val token: CancellationToken,
        private val startGap: Int,
    ) {
        private var nodes = 0L
        private var stopped = false
        private var cancelled = false
        /** Different move orders often reach the same position; solve each one once. */
        private val seen = HashMap<Key, Outcome>()
        private val leaves = HashMap<Key, Double>()
        private val startNs = System.nanoTime()
        private val deadlineNs: Long? = budget.maxMillis?.let { startNs + it * 1_000_000L }

        fun execute(): SearchResult {
            val ranked = ArrayList<RankedMove>()
            val tried = ArrayList<Piece>()
            for (i in pieces.indices) {
                val piece = pieces[i]
                if (tried.contains(piece)) continue
                tried.add(piece)
                val rest = pieces.indices.filter { it != i }
                for (pl in promisingFirst(board, piece)) {
                    val r = rules.place(board, piece, pl.x, pl.y) ?: continue
                    val move = Move(i, piece, pl.x, pl.y, r.rowsCleared, r.colsCleared)
                    val tail = dfs(r.board, rest, gapAfter(startGap, r.linesCleared))
                    val value = moveValue(startGap, r.linesCleared) + tail.value
                    ranked.add(RankedMove(move, listOf(move) + tail.moves, value))
                }
            }
            ranked.sortWith(
                compareByDescending<RankedMove> { it.heuristicScore }
                    .thenBy { it.first.pieceIndex }
                    .thenBy { it.first.y }
                    .thenBy { it.first.x },
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            return SearchResult(ranked, nodes, completed = !stopped, cancelled = cancelled, elapsedMillis = elapsedMs)
        }

        /** Placements that clear, then those that fill busy lines, so a cut-off search has seen the likely ones. */
        private fun promisingFirst(b: Board, piece: Piece): List<Placement> {
            val placements = rules.legalPlacements(b, piece)
            // Score each placement once, not again on every comparison of the sort.
            val scores = IntArray(placements.size) { i ->
                val mask = piece.maskAt(placements[i].x, placements[i].y)
                val placed = b.bits or mask
                var score = 0
                for (line in allLines) {
                    if ((line and mask) == 0L) continue
                    val filled = java.lang.Long.bitCount(placed and line)
                    score += if (filled == Board.SIZE) 1000 else filled
                }
                score
            }
            return placements.indices.sortedByDescending { scores[it] }.map { placements[it] }
        }

        private val allLines: LongArray = Board.ROW_MASKS + Board.COL_MASKS

        private fun leafValue(b: Board, gap: Int): Double =
            leaves.getOrPut(Key(b.bits, 0, gap)) { SHAPE * evaluator.evaluate(b, 0, 0) + endValue(b, gap) }

        private fun shouldStop(): Boolean {
            if (stopped) return true
            if (token.isCancelled) { stopped = true; cancelled = true; return true }
            if (nodes >= budget.maxNodes) { stopped = true; return true }
            val deadline = deadlineNs
            if (deadline != null && (nodes and 255L) == 0L && System.nanoTime() >= deadline) {
                stopped = true
                return true
            }
            return false
        }

        private fun dfs(b: Board, remaining: List<Int>, gap: Int): Outcome {
            if (remaining.isEmpty() || shouldStop()) {
                val unsearched = if (remaining.isEmpty()) 0.0 else UNSEARCHED
                return Outcome(leafValue(b, gap) + unsearched, emptyList())
            }
            val key = Key(b.bits, remaining.fold(0) { m, i -> m or (1 shl i) }, gap)
            seen[key]?.let { return it }
            nodes++
            var best: Outcome? = null
            val tried = ArrayList<Piece>()
            for (idx in remaining) {
                val piece = pieces[idx]
                if (tried.contains(piece)) continue
                tried.add(piece)
                val placements = promisingFirst(b, piece)
                if (placements.isEmpty()) continue
                val rest = remaining.filter { it != idx }
                for (pl in placements) {
                    val r = rules.place(b, piece, pl.x, pl.y) ?: continue
                    val move = Move(idx, piece, pl.x, pl.y, r.rowsCleared, r.colsCleared)
                    val tail = dfs(r.board, rest, gapAfter(gap, r.linesCleared))
                    val value = moveValue(gap, r.linesCleared) + tail.value
                    val current = best
                    if (current == null || value > current.value) {
                        best = Outcome(value, listOf(move) + tail.moves)
                    }
                }
            }
            // No remaining piece can be placed: genuine dead end, penalised per unplaced piece.
            val outcome = best
                ?: Outcome(SHAPE * evaluator.evaluate(b, 0, 0) + endValue(b, gap) +
                    evaluator.weights.unplacedPiece * remaining.size, emptyList())
            if (!stopped) seen[key] = outcome // never keep a result from a cut-off branch
            return outcome
        }
    }
}
