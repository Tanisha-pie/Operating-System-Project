import java.util.Scanner;
import java.util.Set;

public class Main {
    public static void main(String[] args) throws Exception {
        Set<String> builtins = Set.of("echo", "exit", "type");
        Scanner scanner = new Scanner(System.in);
        while (true) {
            System.out.print("$ ");
            System.out.flush();
            if (!scanner.hasNextLine()) break;
            String input = scanner.nextLine();
            
            String[] parts = input.split(" ", 2);
            String command = parts[0];
            String arguments = parts.length > 1 ? parts[1] : "";

            if (command.equals("exit")) {
                System.exit(0);
            } else if (command.equals("echo")) {
                System.out.println(arguments);
            } else if (command.equals("type")) {
                if (builtins.contains(arguments)) {
                    System.out.println(arguments + " is a shell builtin");
                } else {
                    System.out.println(arguments + ": not found");
                }
            } else {
                System.out.println(input + ": command not found");
            }
        }
    }
}
