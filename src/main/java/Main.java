import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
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
            
            // Basic Parsing: Separate the command from its arguments
            String[] parts = input.split(" ", 2);
            String command = parts[0];
            String arguments = parts.length > 1 ? parts[1] : "";

            // Routing
            if (command.equals("exit")) {
                System.exit(0);
            } else if (command.equals("echo")) {
                System.out.println(arguments);
            } else if (command.equals("type")) {
                if (builtins.contains(arguments)) {
                    System.out.println(arguments + " is a shell builtin");
                } else {
                    String execPath = findExecutable(arguments);
                    if (execPath != null) {
                        System.out.println(arguments + " is " + execPath);
                    } else {
                        System.out.println(arguments + ": not found");
                    }
                }
            } else {
                System.out.println(input + ": command not found");
            }
        }
    }

    private static String findExecutable(String commandName) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) {
            return null;
        }
        String[] directories = pathEnv.split(File.pathSeparator);
        for (String dir : directories) {
            Path path = Path.of(dir, commandName);
            if (Files.exists(path) && Files.isExecutable(path)) {
                return path.toAbsolutePath().toString();
            }
        }
        return null;
    }
}
