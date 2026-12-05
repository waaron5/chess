package ui;

import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessPiece;
import chess.ChessPosition;

import java.util.Set;

import static chess.ChessBoard.BOARD_SIZE;
import static ui.EscapeSequences.*;

public class BoardRenderer {
    public static String render(ChessBoard board, ChessGame.TeamColor perspective) {
        return render(board, perspective, null, Set.of());
    }

    static String render(ChessBoard board, ChessGame.TeamColor perspective, ChessPosition selected,
                         Set<ChessPosition> destinations) {
        boolean whiteView = perspective == ChessGame.TeamColor.WHITE;
        StringBuilder out = new StringBuilder();

        appendColumnLabels(out, whiteView);
        for (int i = 0; i < BOARD_SIZE; i++) {
            int row = whiteView ? BOARD_SIZE - i : i + 1;
            out.append(" ").append(row).append(" ");
            for (int j = 0; j < BOARD_SIZE; j++) {
                int col = whiteView ? j + 1 : BOARD_SIZE - j;
                ChessPosition square = new ChessPosition(row, col);
                out.append(squareColor(square, selected, destinations));
                out.append(pieceText(board.getPiece(square)));
            }
            out.append(RESET_BG_COLOR).append(RESET_TEXT_COLOR);
            out.append(" ").append(row).append("\n");
        }
        appendColumnLabels(out, whiteView);
        return out.toString();
    }

    private static void appendColumnLabels(StringBuilder out, boolean whiteView) {
        out.append("   ");
        for (int j = 0; j < BOARD_SIZE; j++) {
            char letter = (char) (whiteView ? 'a' + j : 'h' - j);
            out.append(" ").append(letter).append(" ");
        }
        out.append("\n");
    }

    private static String squareColor(ChessPosition square, ChessPosition selected, Set<ChessPosition> destinations) {
        if (square.equals(selected)) {
            return SET_BG_COLOR_YELLOW;
        }
        if (destinations.contains(square)) {
            return SET_BG_COLOR_GREEN;
        }
        boolean light = (square.getRow() + square.getColumn()) % 2 == 1;
        return light ? SET_BG_COLOR_WHITE : SET_BG_COLOR_DARK_GREY;
    }

    private static String pieceText(ChessPiece piece) {
        if (piece == null) {
            return "   ";
        }
        String color = piece.getTeamColor() == ChessGame.TeamColor.WHITE ? SET_TEXT_COLOR_RED : SET_TEXT_COLOR_BLUE;
        return color + " " + pieceLetter(piece.getPieceType()) + " ";
    }

    private static char pieceLetter(ChessPiece.PieceType type) {
        return switch (type) {
            case KING -> 'K';
            case QUEEN -> 'Q';
            case BISHOP -> 'B';
            case KNIGHT -> 'N';
            case ROOK -> 'R';
            case PAWN -> 'P';
        };
    }
}
