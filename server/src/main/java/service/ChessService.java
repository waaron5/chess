package service;

import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPosition;
import chess.InvalidMoveException;
import dataaccess.DataAccess;
import dataaccess.DataAccessException;
import model.AuthData;
import model.GameData;
import model.UserData;
import org.mindrot.jbcrypt.BCrypt;

import java.util.Collection;
import java.util.Locale;
import java.util.UUID;

public class ChessService {
    private final DataAccess dataAccess;

    public ChessService(DataAccess dataAccess) {
        this.dataAccess = dataAccess;
    }

    public void clear() throws DataAccessException {
        dataAccess.clear();
    }

    public AuthData register(UserData user) throws ServiceException, DataAccessException {
        if (user == null || isMissing(user.username()) || isMissing(user.password()) || isMissing(user.email())) {
            throw new ServiceException(400, "bad request");
        }
        if (dataAccess.getUser(user.username()) != null) {
            throw new ServiceException(403, "already taken");
        }
        String hashedPassword = BCrypt.hashpw(user.password(), BCrypt.gensalt());
        dataAccess.createUser(new UserData(user.username(), hashedPassword, user.email()));
        return createAuth(user.username());
    }

    public AuthData login(UserData request) throws ServiceException, DataAccessException {
        if (request == null || isMissing(request.username()) || isMissing(request.password())) {
            throw new ServiceException(400, "bad request");
        }
        UserData user = dataAccess.getUser(request.username());
        if (user == null || !BCrypt.checkpw(request.password(), user.password())) {
            throw new ServiceException(401, "unauthorized");
        }
        return createAuth(user.username());
    }

    public void logout(String authToken) throws ServiceException, DataAccessException {
        authenticate(authToken);
        dataAccess.deleteAuth(authToken);
    }

    public Collection<GameData> listGames(String authToken) throws ServiceException, DataAccessException {
        authenticate(authToken);
        return dataAccess.listGames();
    }

    public GameData createGame(String authToken, String gameName) throws ServiceException, DataAccessException {
        authenticate(authToken);
        if (isMissing(gameName)) {
            throw new ServiceException(400, "bad request");
        }
        return dataAccess.createGame(gameName);
    }

    public GameConnection connectToGame(String authToken, int gameID) throws ServiceException, DataAccessException {
        AuthData auth = authenticate(authToken);
        return new GameConnection(auth.username(), requireGame(gameID));
    }

    // Serialize game updates because updateGame writes the full game record.
    public synchronized void joinGame(String authToken, TeamColor playerColor, int gameID)
            throws ServiceException, DataAccessException {
        AuthData auth = authenticate(authToken);
        GameData game = dataAccess.getGame(gameID);
        if (playerColor == null || game == null) {
            throw new ServiceException(400, "bad request");
        }

        String whiteUsername = game.whiteUsername();
        String blackUsername = game.blackUsername();
        if (playerColor == TeamColor.WHITE) {
            if (whiteUsername != null) {
                throw new ServiceException(403, "already taken");
            }
            whiteUsername = auth.username();
        } else {
            if (blackUsername != null) {
                throw new ServiceException(403, "already taken");
            }
            blackUsername = auth.username();
        }
        dataAccess.updateGame(new GameData(gameID, whiteUsername, blackUsername, game.gameName(), game.game()));
    }

    public synchronized void leaveGame(String authToken, int gameID, String connectedUsername)
            throws ServiceException, DataAccessException {
        String username = authenticateConnectedUser(authToken, connectedUsername);
        GameData game = requireGame(gameID);
        boolean leavingWhite = username.equals(game.whiteUsername());
        boolean leavingBlack = username.equals(game.blackUsername());
        if (leavingWhite || leavingBlack) {
            String whiteUsername = leavingWhite ? null : game.whiteUsername();
            String blackUsername = leavingBlack ? null : game.blackUsername();
            dataAccess.updateGame(new GameData(gameID, whiteUsername, blackUsername, game.gameName(), game.game()));
        }
    }

    public synchronized MoveResult makeMove(String authToken, int gameID, String connectedUsername, ChessMove move)
            throws ServiceException, DataAccessException {
        String username = authenticateConnectedUser(authToken, connectedUsername);
        GameData game = requireActiveGame(gameID);
        String playerToMove = playerForColor(game, game.game().getTeamTurn());
        if (!username.equals(playerToMove)) {
            throw new ServiceException(403, "only the player whose turn it is can move");
        }
        if (move == null || !isOnBoard(move.getStartPosition()) || !isOnBoard(move.getEndPosition())) {
            throw new ServiceException(400, "invalid move");
        }

        ChessGame updated = new ChessGame(game.game());
        try {
            updated.makeMove(move);
        } catch (InvalidMoveException ex) {
            throw new ServiceException(400, "invalid move");
        }
        String notification = finishMove(game, updated);
        saveGameState(game, updated);
        return new MoveResult(updated, notification);
    }

    public synchronized void resignGame(String authToken, int gameID, String connectedUsername)
            throws ServiceException, DataAccessException {
        String username = authenticateConnectedUser(authToken, connectedUsername);
        GameData game = requireActiveGame(gameID);
        if (!username.equals(game.whiteUsername()) && !username.equals(game.blackUsername())) {
            throw new ServiceException(403, "only players can resign");
        }

        ChessGame updated = new ChessGame(game.game());
        TeamColor turn = updated.getTeamTurn();
        // Older saved games may have reached a terminal position without a game-over flag.
        if (updated.isInCheckmate(turn) || updated.isInStalemate(turn)) {
            throw new ServiceException(400, "game is over");
        }
        updated.endGame();
        saveGameState(game, updated);
    }

    private void saveGameState(GameData game, ChessGame updated) throws DataAccessException {
        dataAccess.updateGame(new GameData(game.gameID(), game.whiteUsername(), game.blackUsername(),
                game.gameName(), updated));
    }

    private String finishMove(GameData game, ChessGame updated) {
        TeamColor turn = updated.getTeamTurn();
        String player = playerForColor(game, turn);
        String name = player != null ? player : "The " + turn.name().toLowerCase(Locale.ROOT) + " player";
        if (updated.isInCheck(turn)) {
            if (updated.isInCheckmate(turn)) {
                updated.endGame();
                return name + " is in checkmate. Game over.";
            }
            return name + " is in check.";
        }
        if (updated.isInStalemate(turn)) {
            updated.endGame();
            return "Stalemate. " + name + " has no legal moves. The game is a draw.";
        }
        return null;
    }

    private String playerForColor(GameData game, TeamColor color) {
        return color == TeamColor.WHITE ? game.whiteUsername() : game.blackUsername();
    }

    private boolean isOnBoard(ChessPosition position) {
        return position != null
                && position.getRow() >= 1 && position.getRow() <= ChessBoard.BOARD_SIZE
                && position.getColumn() >= 1 && position.getColumn() <= ChessBoard.BOARD_SIZE;
    }

    private GameData requireGame(int gameID) throws ServiceException, DataAccessException {
        GameData game = dataAccess.getGame(gameID);
        if (game == null) {
            throw new ServiceException(404, "game not found");
        }
        return game;
    }

    private GameData requireActiveGame(int gameID) throws ServiceException, DataAccessException {
        GameData game = requireGame(gameID);
        if (game.game().isGameOver()) {
            throw new ServiceException(400, "game is over");
        }
        return game;
    }

    private AuthData authenticate(String authToken) throws ServiceException, DataAccessException {
        AuthData auth = dataAccess.getAuth(authToken);
        if (auth == null) {
            throw new ServiceException(401, "unauthorized");
        }
        return auth;
    }

    private String authenticateConnectedUser(String authToken, String connectedUsername)
            throws ServiceException, DataAccessException {
        String username = authenticate(authToken).username();
        if (!username.equals(connectedUsername)) {
            throw new ServiceException(401, "unauthorized");
        }
        return username;
    }

    private AuthData createAuth(String username) throws DataAccessException {
        AuthData auth = new AuthData(UUID.randomUUID().toString(), username);
        dataAccess.createAuth(auth);
        return auth;
    }

    private boolean isMissing(String value) {
        return value == null || value.isBlank();
    }

    public record GameConnection(String username, GameData game) {
    }

    public record MoveResult(ChessGame game, String notification) {
    }
}
