package server;

import chess.ChessMove;
import chess.ChessPosition;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import dataaccess.DataAccessException;
import io.javalin.websocket.WsCloseContext;
import io.javalin.websocket.WsMessageContext;
import model.GameData;
import org.eclipse.jetty.websocket.api.Session;
import service.ChessService;
import service.ChessService.GameConnection;
import service.ChessService.MoveResult;
import service.ServiceException;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

final class WebSocketHandler {
    private final ChessService service;
    private final Gson gson = new Gson();
    private final Map<Session, Subscription> subscriptions = new HashMap<>();

    WebSocketHandler(ChessService service) {
        this.service = service;
    }

    void onMessage(WsMessageContext context) {
        try {
            JsonObject payload = gson.fromJson(context.message(), JsonObject.class);
            UserGameCommand command = gson.fromJson(payload, UserGameCommand.class);
            if (command == null || command.getCommandType() == null || command.getGameID() == null) {
                throw new ServiceException(400, "bad request");
            }

            switch (command.getCommandType()) {
                case CONNECT -> connect(context.session, command);
                case LEAVE -> leave(context.session, command);
                case MAKE_MOVE -> makeMove(context.session, readMoveCommand(payload));
                case RESIGN -> resign(context.session, command);
            }
        } catch (JsonParseException ex) {
            sendError(context.session, "Error: bad request");
        } catch (ServiceException ex) {
            sendError(context.session, ex.getMessage());
        } catch (DataAccessException ex) {
            sendError(context.session, "Error: internal server error");
        }
    }

    synchronized void onClose(WsCloseContext context) {
        subscriptions.remove(context.session);
    }

    private synchronized void connect(Session session, UserGameCommand command)
            throws ServiceException, DataAccessException {
        GameConnection connection = service.connectToGame(command.getAuthToken(), command.getGameID());
        GameData game = connection.game();
        if (!send(session, gson.toJson(new LoadGameMessage(game.game())))) {
            subscriptions.remove(session);
            return;
        }

        subscriptions.put(session, new Subscription(game.gameID(), connection.username()));
        broadcast(game.gameID(), session, new NotificationMessage(joinMessage(connection.username(), game)));
    }

    private synchronized void leave(Session session, UserGameCommand command)
            throws ServiceException, DataAccessException {
        Subscription subscription = requireSubscription(session, command.getGameID());
        service.leaveGame(command.getAuthToken(), subscription.gameID(), subscription.username());
        subscriptions.remove(session);
        broadcast(subscription.gameID(), session, new NotificationMessage(subscription.username() + " left the game."));
    }

    private synchronized void makeMove(Session session, MakeMoveCommand command)
            throws ServiceException, DataAccessException {
        Subscription subscription = requireSubscription(session, command.getGameID());
        ChessMove move = command.getMove();
        int gameID = subscription.gameID();
        MoveResult result = service.makeMove(command.getAuthToken(), gameID, subscription.username(), move);
        broadcast(gameID, null, new LoadGameMessage(result.game()));
        String notice = "%s moved from %s to %s.".formatted(subscription.username(),
                squareName(move.getStartPosition()), squareName(move.getEndPosition()));
        broadcast(gameID, session, new NotificationMessage(notice));
        if (result.notification() != null) {
            broadcast(gameID, null, new NotificationMessage(result.notification()));
        }
    }

    private synchronized void resign(Session session, UserGameCommand command)
            throws ServiceException, DataAccessException {
        Subscription subscription = requireSubscription(session, command.getGameID());
        service.resignGame(command.getAuthToken(), subscription.gameID(), subscription.username());
        broadcast(subscription.gameID(), null, new NotificationMessage(subscription.username() + " resigned. Game over."));
    }

    private MakeMoveCommand readMoveCommand(JsonObject payload) throws ServiceException {
        MakeMoveCommand command = gson.fromJson(payload, MakeMoveCommand.class);
        if (command.getMove() != null && command.getMove().getPromotionPiece() == null) {
            JsonElement promotion = payload.getAsJsonObject("move").get("promotionPiece");
            if (promotion != null && !promotion.isJsonNull()) {
                throw new ServiceException(400, "invalid promotion piece");
            }
        }
        return command;
    }

    private Subscription requireSubscription(Session session, int gameID) throws ServiceException {
        Subscription subscription = subscriptions.get(session);
        if (subscription == null || subscription.gameID() != gameID) {
            throw new ServiceException(400, "not connected to this game");
        }
        return subscription;
    }

    private void broadcast(int gameID, Session excluded, ServerMessage message) {
        String payload = gson.toJson(message);
        var subscribers = subscriptions.entrySet().iterator();
        while (subscribers.hasNext()) {
            var subscriber = subscribers.next();
            if (subscriber.getValue().gameID() == gameID && !subscriber.getKey().equals(excluded)
                    && !send(subscriber.getKey(), payload)) {
                subscribers.remove();
            }
        }
    }

    private String squareName(ChessPosition position) {
        return "%c%d".formatted('a' + position.getColumn() - 1, position.getRow());
    }

    private String joinMessage(String username, GameData game) {
        boolean white = username.equals(game.whiteUsername());
        boolean black = username.equals(game.blackUsername());
        String role;
        if (white && black) {
            role = "both white and black";
        } else if (white) {
            role = "the white player";
        } else if (black) {
            role = "the black player";
        } else {
            role = "an observer";
        }
        return username + " connected as " + role + ".";
    }

    private synchronized void sendError(Session session, String message) {
        if (!send(session, gson.toJson(new ErrorMessage(message)))) {
            subscriptions.remove(session);
        }
    }

    private boolean send(Session session, String message) {
        if (!session.isOpen()) {
            return false;
        }
        try {
            session.getRemote().sendString(message);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    private record Subscription(int gameID, String username) {
    }
}
