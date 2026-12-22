package com.blockblast.assistant.core.solver

import com.blockblast.assistant.core.model.Board
import com.blockblast.assistant.core.model.Piece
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
 * Combo-first ranking. Each tier outweighs everything below it:
 *  1. every piece still fits (EvalWeights.unplacedPiece),
 *  2. the streak never reaches [STREAK_LIMIT] placements without a clear,
 *  3. the tray does not end with only one placement left to save the streak,
 *  4. the first move breaks a line,
 *  5. rows/columns are left nearly full for the next tray,
 *  6. multi-line clears,
 *  7. board shape.
 */
private const val STREAK_LIMIT = 3
private const val BROKEN = -1e11
private const val ON_THE_EDGE = -1e10
private const val CLEAR_NOW = 1e9
private const val READY_LINE = 1e6
private const val MULTI_LINE = 1e4

private fun gapAfter(gap: Int, lines: Int): Int = if (lines > 0) 0 else minOf(gap + 1, STREAK_LIMIT)

private fun moveValue(gap: Int, lines: Int): Double =
    (if (lines == 0 && gap == STREAK_LIMIT - 1) BROKEN else 0.0) + MULTI_LINE * lines * lines

private fun endValue(board: Board, gap: Int): Double {
    val ready = (Board.ROW_MASKS + Board.COL_MASKS).count { java.lang.Long.bitCount(board.bits and it) >= 6 }
    return (if (gap >= STREAK_LIMIT - 1) ON_THE_EDGE else 0.0) + READY_LINE * minOf(ready, 3)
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
                for (pl in rules.legalPlacements(board, piece)) {
                    val r = rules.place(board, piece, pl.x, pl.y) ?: continue
                    val move = Move(i, piece, pl.x, pl.y, r.rowsCleared, r.colsCleared)
                    val tail = dfs(r.board, rest, gapAfter(startGap, r.linesCleared))
                    val clearNow = if (r.linesCleared > 0) CLEAR_NOW else 0.0
                    val value = clearNow + moveValue(startGap, r.linesCleared) + tail.value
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
                return Outcome(evaluator.evaluate(b, 0, 0) + endValue(b, gap), emptyList())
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
                val placements = rules.legalPlacements(b, piece)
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
            val outcome = best ?: Outcome(evaluator.evaluate(b, 0, remaining.size) + endValue(b, gap), emptyList())
            if (!stopped) seen[key] = outcome // never keep a result from a cut-off branch
            return outcome
        }
    }
}
