import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;
import java.util.Set;

public class Main {
    public static void main(String[] args) throws Exception {
        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd");
        Path currentDirectory = Path.of("").toAbsolutePath();
        
        Scanner scanner = new Scanner(System.in);
        while (true) {
            System.out.print("$ ");
            System.out.flush();
            if (!scanner.hasNextLine()) break;
            String input = scanner.nextLine();
            if (input.trim().isEmpty()) continue;
            
            // Basic Parsing: Separate the command from its arguments
            String[] parts = input.split(" ", 2);
            String command = parts[0];
            String arguments = parts.length > 1 ? parts[1] : "";

            // Routing
            if (command.equals("exit")) {
                System.exit(0);
            } else if (command.equals("echo")) {
                System.out.println(arguments);
            } else if (command.equals("pwd")) {
                System.out.println(currentDirectory.toString());
            } else if (command.equals("cd")) {
                // Tilde Expansion
                if (arguments.startsWith("~")) {
                    String homeDir = System.getenv("HOME");
                    if (homeDir != null) {
                        arguments = homeDir + arguments.substring(1);
                    }
                }

                Path targetPath = Path.of(arguments);
                Path resolvedPath;
                if (targetPath.isAbsolute()) {
                    resolvedPath = targetPath.normalize();
                } else {
                    // Attach the relative path to our state and collapse any "." or ".."
                    resolvedPath = currentDirectory.resolve(targetPath).normalize();
                }

                if (Files.exists(resolvedPath) && Files.isDirectory(resolvedPath)) {
                    currentDirectory = resolvedPath;
                } else {
                    System.out.println("cd: " + arguments + ": No such file or directory");
                }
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
                // External Command Execution
                List<String> commandParts = Arrays.asList(input.split("\\s+"));
                executeExternalCommand(commandParts, currentDirectory);
            }
        }
    }

    private static void executeExternalCommand(List<String> commandParts, Path currentDirectory) {
        String commandName = commandParts.get(0);
        String execPath = findExecutable(commandName);
        if (execPath != null) {
            try {
                ProcessBuilder processBuilder = new ProcessBuilder(commandParts);
                // Ensure the external process runs in the shell's current working directory
                processBuilder.directory(currentDirectory.toFile());
                processBuilder.inheritIO();
                Process process = processBuilder.start();
                process.waitFor();
            } catch (Exception e) {
                // Safely catch interrupted exceptions or I/O issues so the shell doesn't crash
            }
        } else {
            System.out.println(commandName + ": command not found");
        }
    }

    private static String findExecutable(String commandName) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) {
            return null;
        }
        // Split using the OS-specific path separator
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
