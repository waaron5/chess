package ui;

import client.ResponseException;

import java.util.Scanner;

public class Repl {
    private Client client;

    public Repl(Client client) {
        this.client = client;
    }

    public void run() {
        System.out.println("♕ Welcome to 240 Chess. Type help to get started.");
        Scanner scanner = new Scanner(System.in);
        while (client != null) {
            System.out.print("\n>>> ");
            if (!scanner.hasNextLine()) {
                try {
                    client.close();
                } catch (ResponseException e) {
                    System.out.println(e.getMessage());
                }
                return;
            }
            String line = scanner.nextLine();
            try {
                String output = client.eval(line);
                if (!output.isEmpty()) {
                    System.out.println(output);
                }
            } catch (ResponseException e) {
                System.out.println(e.getStatusCode() == ResponseException.UNREACHABLE
                        ? "Unable to reach the server. Please try again later."
                        : "Something went wrong. Please try again.");
            } catch (Exception e) {
                System.out.println("Something went wrong. Please try again.");
            }
            client = client.nextClient();
        }
    }
}
