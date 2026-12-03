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
    private final Map<Session, Integer> gameBySession = new HashMap<>();

    WebSocketHandler(ChessService service) {
        this.service = service;
    }

    void onMessage(WsMessageContext context) {
        try {
            UserGameCommand command = gson.fromJson(context.message(), UserGameCommand.class);
            if (command == null || command.getCommandType() != UserGameCommand.CommandType.CONNECT
                    || command.getGameID() == null) {
                sendError(context.session, "Error: expected CONNECT with a game ID");
                return;
            }

            GameConnection connection = service.connectToGame(command.getAuthToken(), command.getGameID());
            connect(context.session, connection);
        } catch (JsonParseException ex) {
            sendError(context.session, "Error: bad request");
        } catch (ServiceException ex) {
            sendError(context.session, ex.getMessage());
        } catch (DataAccessException ex) {
            sendError(context.session, "Error: internal server error");
        }
    }

    synchronized void onClose(WsCloseContext context) {
        gameBySession.remove(context.session);
    }

    private synchronized void connect(Session session, GameConnection connection) {
        GameData game = connection.game();
        if (!send(session, gson.toJson(new LoadGameMessage(game.game())))) {
            gameBySession.remove(session);
            return;
        }

        gameBySession.put(session, game.gameID());
        String notification = gson.toJson(new NotificationMessage(joinMessage(connection.username(), game)));
        var subscribers = gameBySession.entrySet().iterator();
        while (subscribers.hasNext()) {
            var subscriber = subscribers.next();
            if (subscriber.getValue() == game.gameID() && !session.equals(subscriber.getKey())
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
            gameBySession.remove(session);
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
}
