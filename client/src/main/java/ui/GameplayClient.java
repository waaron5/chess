package ui;

import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import client.GameplaySocket;
import client.ResponseException;
import client.ServerFacade;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class GameplayClient implements Client {
    private static final int BOARD_TIMEOUT_SECONDS = 5;
    private static final String MOVE_SYNTAX = "move <FROM> <TO> [queen|rook|bishop|knight]";

    private final TeamColor playerColor;
    private final String authToken;
    private final int gameID;
    private final PostloginClient lobby;
    private final GameplaySocket socket;
    private final CompletableFuture<ServerMessage> initialReply = new CompletableFuture<>();
    private volatile ChessGame game;
    private Client next = this;
    private boolean awaitingResignation;

    GameplayClient(ServerFacade facade, String authToken, int gameID, TeamColor playerColor,
                   PostloginClient lobby) throws ResponseException {
        this.playerColor = playerColor;
        this.authToken = authToken;
        this.gameID = gameID;
        this.lobby = lobby;
        socket = facade.openGameplaySocket(this::onMessage);
        try {
            socket.send(new UserGameCommand(UserGameCommand.CommandType.CONNECT, authToken, gameID));
            awaitBoard();
        } catch (ResponseException e) {
            try {
                socket.close();
            } catch (ResponseException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    @Override
    public String eval(String input) throws ResponseException {
        String command = input.trim().toLowerCase(Locale.ROOT);
        if (awaitingResignation) {
            return confirmResignation(command);
        }

        String[] tokens = command.split("\\s+");
        return switch (tokens[0]) {
            case "redraw" -> tokens.length == 1 ? redraw() : help();
            case "leave" -> tokens.length == 1 ? leave() : help();
            case "highlight" -> highlight(tokens);
            case "move" -> move(tokens);
            case "resign" -> tokens.length == 1 ? requestResignation() : help();
            default -> help();
        };
    }

    @Override
    public Client nextClient() {
        return next;
    }

    @Override
    public void close() throws ResponseException {
        socket.close();
    }

    String redraw() {
        return BoardRenderer.render(game.getBoard(), perspective()).stripTrailing();
    }

    private TeamColor perspective() {
        return playerColor == null ? TeamColor.WHITE : playerColor;
    }

    private String highlight(String[] tokens) {
        if (tokens.length != 2) {
            return "Enter highlight <SQUARE>.";
        }
        ChessPosition selected = parseSquare(tokens[1]);
        if (selected == null) {
            return "Enter a board square from a1 to h8.";
        }

        ChessGame snapshot = new ChessGame(game);
        Collection<ChessMove> moves = snapshot.validMoves(selected);
        if (moves == null) {
            return "There is no piece at " + tokens[1] + ".";
        }

        Set<ChessPosition> destinations = new HashSet<>();
        for (ChessMove move : moves) {
            destinations.add(move.getEndPosition());
        }
        return BoardRenderer.render(snapshot.getBoard(), perspective(), selected, destinations).stripTrailing();
    }

    private String move(String[] tokens) throws ResponseException {
        if (playerColor == null) {
            return "Only players can move pieces.";
        }
        if (tokens.length < 3 || tokens.length > 4) {
            return "Enter " + MOVE_SYNTAX + ".";
        }

        ChessPosition from = parseSquare(tokens[1]);
        ChessPosition to = parseSquare(tokens[2]);
        if (from == null || to == null) {
            return "Enter board squares from a1 to h8, such as e2 e4.";
        }

        PieceType promotion = null;
        if (tokens.length == 4) {
            promotion = promotionChoice(tokens[3]);
            if (promotion == null) {
                return "Choose queen, rook, bishop, or knight for promotion.";
            }
        } else if (requiresPromotion(from, to)) {
            return "Choose a promotion piece. Enter " + MOVE_SYNTAX + ".";
        }

        socket.send(new MakeMoveCommand(authToken, gameID, new ChessMove(from, to, promotion)));
        return "";
    }

    private ChessPosition parseSquare(String square) {
        if (!square.matches("[a-h][1-8]")) {
            return null;
        }
        return new ChessPosition(square.charAt(1) - '0', square.charAt(0) - 'a' + 1);
    }

    private PieceType promotionChoice(String choice) {
        return switch (choice) {
            case "queen", "q" -> PieceType.QUEEN;
            case "rook", "r" -> PieceType.ROOK;
            case "bishop", "b" -> PieceType.BISHOP;
            case "knight", "n" -> PieceType.KNIGHT;
            default -> null;
        };
    }

    private boolean requiresPromotion(ChessPosition from, ChessPosition to) {
        ChessPiece piece = game.getBoard().getPiece(from);
        return piece != null && piece.getPieceType() == PieceType.PAWN
                && to.getRow() == (piece.getTeamColor() == TeamColor.WHITE ? ChessBoard.BOARD_SIZE : 1);
    }

    private String help() {
        String commands = """
                help - show available commands
                redraw - redraw the chess board
                highlight <SQUARE> - highlight a piece and its legal moves
                leave - return to the lobby""";
        return playerColor == null ? commands : commands + "\n" + MOVE_SYNTAX
                + " - move a piece\nresign - forfeit the game";
    }

    private String requestResignation() {
        if (playerColor == null) {
            return "Only players can resign.";
        }
        awaitingResignation = true;
        return "Resign this game? Enter yes or no.";
    }

    private String confirmResignation(String reply) throws ResponseException {
        return switch (reply) {
            case "yes", "y" -> {
                awaitingResignation = false;
                socket.send(new UserGameCommand(UserGameCommand.CommandType.RESIGN, authToken, gameID));
                yield "";
            }
            case "no", "n" -> {
                awaitingResignation = false;
                yield "Resignation canceled.";
            }
            default -> "Enter yes or no.";
        };
    }

    private String leave() throws ResponseException {
        socket.send(new UserGameCommand(UserGameCommand.CommandType.LEAVE, authToken, gameID));
        try {
            socket.closeAfterPendingMessages();
            return "Returned to the lobby.";
        } finally {
            next = lobby.resume();
        }
    }

    private void awaitBoard() throws ResponseException {
        try {
            ServerMessage reply = initialReply.get(BOARD_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (reply instanceof ErrorMessage error) {
                throw new ResponseException(400, error.getErrorMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseException(ResponseException.UNREACHABLE, "Interrupted while waiting for the game board.");
        } catch (TimeoutException | ExecutionException e) {
            throw new ResponseException(ResponseException.UNREACHABLE, "Unable to load the game board.");
        }
    }

    private void onMessage(ServerMessage message) {
        if (message instanceof LoadGameMessage load) {
            game = load.getGame();
            if (!initialReply.complete(load)) {
                System.out.println("\n" + redraw());
            }
        } else if (message instanceof ErrorMessage error) {
            if (!initialReply.complete(error)) {
                System.out.println("\n" + error.getErrorMessage());
            }
        } else if (message instanceof NotificationMessage notification) {
            System.out.println("\n" + notification.getMessage());
        }
    }
}
