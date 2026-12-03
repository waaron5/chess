package client;

import chess.ChessGame;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.io.IOException;
import java.net.URI;
import java.util.function.Consumer;

/** A gameplay connection that delivers messages on the WebSocket callback thread. */
public final class GameplaySocket implements AutoCloseable {
    private final Gson gson = new Gson();
    private final Session session;

    GameplaySocket(URI uri, Consumer<ServerMessage> onMessage) throws ResponseException {
        Endpoint endpoint = new Endpoint() {
            @Override
            public void onOpen(Session openedSession, EndpointConfig config) {
                openedSession.addMessageHandler(String.class, text -> onMessage.accept(decode(text)));
            }

            @Override
            public void onError(Session failedSession, Throwable error) {
                onMessage.accept(new ErrorMessage("Error: gameplay connection failed"));
            }
        };
        try {
            var config = ClientEndpointConfig.Builder.create().build();
            session = ContainerProvider.getWebSocketContainer().connectToServer(endpoint, config, uri);
        } catch (DeploymentException | IOException e) {
            throw new ResponseException(ResponseException.UNREACHABLE, "Unable to open gameplay connection");
        }
    }

    public synchronized void send(UserGameCommand command) throws ResponseException {
        try {
            session.getBasicRemote().sendText(gson.toJson(command));
        } catch (IOException | IllegalStateException e) {
            throw new ResponseException(ResponseException.UNREACHABLE, "Unable to send gameplay command");
        }
    }

    @Override
    public synchronized void close() throws ResponseException {
        try {
            session.close();
        } catch (IOException e) {
            throw new ResponseException(ResponseException.UNREACHABLE, "Unable to close gameplay connection");
        }
    }

    private ServerMessage decode(String text) {
        try {
            JsonObject json = gson.fromJson(text, JsonObject.class);
            ServerMessage header = gson.fromJson(json, ServerMessage.class);
            if (header == null || header.getServerMessageType() == null) {
                return new ErrorMessage("Error: unknown gameplay message type");
            }
            return switch (header.getServerMessageType()) {
                case LOAD_GAME -> new LoadGameMessage(readPayload(json, "game", ChessGame.class));
                case NOTIFICATION -> new NotificationMessage(readPayload(json, "message", String.class));
                case ERROR -> new ErrorMessage(readPayload(json, "errorMessage", String.class));
            };
        } catch (JsonParseException e) {
            return new ErrorMessage("Error: invalid gameplay message");
        }
    }

    private <T> T readPayload(JsonObject json, String field, Class<T> type) {
        T value = gson.fromJson(json.get(field), type);
        if (value == null) {
            throw new JsonParseException("Missing gameplay payload: " + field);
        }
        return value;
    }
}
