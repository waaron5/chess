package server;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import dataaccess.DataAccessException;
import io.javalin.websocket.WsCloseContext;
import io.javalin.websocket.WsMessageContext;
import model.GameData;
import org.eclipse.jetty.websocket.api.Session;
import service.ChessService;
import service.ChessService.GameConnection;
import service.ServiceException;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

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
            UserGameCommand command = gson.fromJson(context.message(), UserGameCommand.class);
            if (command == null || command.getCommandType() == null || command.getGameID() == null) {
                throw new ServiceException(400, "bad request");
            }

            switch (command.getCommandType()) {
                case CONNECT -> connect(context.session, command);
                case LEAVE -> leave(context.session, command);
                default -> throw new ServiceException(400, "unsupported gameplay command");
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
        notifyOthers(game.gameID(), session, joinMessage(connection.username(), game));
    }

    private synchronized void leave(Session session, UserGameCommand command)
            throws ServiceException, DataAccessException {
        Subscription subscription = subscriptions.get(session);
        if (subscription == null || subscription.gameID() != command.getGameID()) {
            throw new ServiceException(400, "not connected to this game");
        }

        service.leaveGame(command.getAuthToken(), subscription.gameID(), subscription.username());
        subscriptions.remove(session);
        notifyOthers(subscription.gameID(), session, subscription.username() + " left the game.");
    }

    private void notifyOthers(int gameID, Session sender, String message) {
        String notification = gson.toJson(new NotificationMessage(message));
        var subscribers = subscriptions.entrySet().iterator();
        while (subscribers.hasNext()) {
            var subscriber = subscribers.next();
            if (subscriber.getValue().gameID() == gameID && !sender.equals(subscriber.getKey())
                    && !send(subscriber.getKey(), notification)) {
                subscribers.remove();
            }
        }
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
