package ui;

import chess.ChessGame;
import client.GameplaySocket;
import client.ResponseException;
import client.ServerFacade;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class GameplayClient implements Client {
    private static final int BOARD_TIMEOUT_SECONDS = 5;

    private final ChessGame.TeamColor perspective;
    private final GameplaySocket socket;
    private final CompletableFuture<ServerMessage> initialReply = new CompletableFuture<>();
    private volatile ChessGame game;

    GameplayClient(ServerFacade facade, String authToken, int gameID, ChessGame.TeamColor perspective)
            throws ResponseException {
        this.perspective = perspective;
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
    public String eval(String input) {
        if ("redraw".equalsIgnoreCase(input.trim())) {
            return redraw();
        }
        return """
                help - show available commands
                redraw - redraw the chess board""";
    }

    @Override
    public Client nextClient() {
        return this;
    }

    @Override
    public void close() throws ResponseException {
        socket.close();
    }

    String redraw() {
        return BoardRenderer.render(game.getBoard(), perspective).stripTrailing();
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
