package server;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import dataaccess.DataAccessException;
import io.javalin.websocket.WsMessageContext;
import model.GameData;
import service.ChessService;
import service.ServiceException;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.ServerMessage;

final class WebSocketHandler {
    private final ChessService service;
    private final Gson gson = new Gson();

    WebSocketHandler(ChessService service) {
        this.service = service;
    }

    void onMessage(WsMessageContext context) {
        context.send(gson.toJson(responseFor(context.message())));
    }

    private ServerMessage responseFor(String message) {
        try {
            UserGameCommand command = gson.fromJson(message, UserGameCommand.class);
            if (command == null || command.getCommandType() != UserGameCommand.CommandType.CONNECT
                    || command.getGameID() == null) {
                return new ErrorMessage("Error: expected CONNECT with a game ID");
            }

            GameData game = service.getGame(command.getAuthToken(), command.getGameID());
            return new LoadGameMessage(game.game());
        } catch (JsonParseException ex) {
            return new ErrorMessage("Error: bad request");
        } catch (ServiceException ex) {
            return new ErrorMessage(ex.getMessage());
        } catch (DataAccessException ex) {
            return new ErrorMessage("Error: internal server error");
        }
    }
}
