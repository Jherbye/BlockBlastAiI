package com.blockblast.assistant.core.solver

import com.blockblast.assistant.core.model.Board

/**
 * Weights for the HEURISTIC score. This is a search guide, not the game's score, and it carries no
 * claim about future pieces. Values are starting points to be tuned by benchmark (Stage C).
 */
data class EvalWeights(
    val lineCleared: Double = 10.0,
    val occupiedCell: Double = -1.0,
    val isolatedEmptyCell: Double = -4.0,
    val extraEmptyRegion: Double = -2.0,
    val unplacedPiece: Double = -1e12,
    /** Per filled cell beyond 4 in an unfinished row or column: sets up the next clear. */
    val nearLineCell: Double = 1.5,
)

class BoardEvaluator(val weights: EvalWeights = EvalWeights()) {
    fun evaluate(board: Board, linesCleared: Int, unplacedPieces: Int): Double {
        val extraRegions = maxOf(0, board.emptyRegionCount() - 1)
        var nearCells = 0
        for (mask in Board.ROW_MASKS + Board.COL_MASKS) {
            nearCells += maxOf(0, java.lang.Long.bitCount(board.bits and mask) - 4)
        }
        return weights.lineCleared * linesCleared +
            weights.nearLineCell * nearCells +
            weights.occupiedCell * board.occupiedCount +
            weights.isolatedEmptyCell * board.isolatedEmptyCellCount() +
            weights.extraEmptyRegion * extraRegions +
            weights.unplacedPiece * unplacedPieces
    }
}
