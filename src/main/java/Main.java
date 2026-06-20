import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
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
            
            List<String> commandParts = tokenize(input);
            if (commandParts.isEmpty()) continue;

            // Parse for Output Redirection
            String outputFile = null;
            for (int i = 0; i < commandParts.size(); i++) {
                String token = commandParts.get(i);
                if (token.equals(">") || token.equals("1>")) {
                    if (i + 1 < commandParts.size()) {
                        outputFile = commandParts.get(i + 1);
                        commandParts.remove(i); // remove ">"
                        commandParts.remove(i); // remove the file name
                        break;
                    }
                }
            }

            if (commandParts.isEmpty()) continue;
            
            String command = commandParts.get(0);
            
            // Reconstruct arguments string for builtins that expect a single string
            String arguments = "";
            if (commandParts.size() > 1) {
                arguments = String.join(" ", commandParts.subList(1, commandParts.size()));
            }

            // Routing
            if (command.equals("exit")) {
                System.exit(0);
            } else if (command.equals("echo")) {
                printStandardOutput(arguments, outputFile, currentDirectory);
            } else if (command.equals("pwd")) {
                printStandardOutput(currentDirectory.toString(), outputFile, currentDirectory);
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
                    resolvedPath = currentDirectory.resolve(targetPath).normalize();
                }

                if (Files.exists(resolvedPath) && Files.isDirectory(resolvedPath)) {
                    currentDirectory = resolvedPath;
                } else {
                    System.out.println("cd: " + arguments + ": No such file or directory");
                }
            } else if (command.equals("type")) {
                if (builtins.contains(arguments)) {
                    printStandardOutput(arguments + " is a shell builtin", outputFile, currentDirectory);
                } else {
                    String execPath = findExecutable(arguments);
                    if (execPath != null) {
                        printStandardOutput(arguments + " is " + execPath, outputFile, currentDirectory);
                    } else {
                        System.out.println(arguments + ": not found");
                    }
                }
            } else {
                // External Command Execution receives the tokens directly
                executeExternalCommand(commandParts, currentDirectory, outputFile);
            }
        }
    }

    private static void printStandardOutput(String output, String outputFile, Path currentDirectory) {
        if (outputFile != null) {
            Path outPath = Path.of(outputFile);
            if (!outPath.isAbsolute()) {
                outPath = currentDirectory.resolve(outputFile).normalize();
            }
            try {
                if (outPath.getParent() != null) {
                    Files.createDirectories(outPath.getParent());
                }
                Files.writeString(outPath, output + "\n", StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } catch (Exception e) {
                System.out.println("Error writing to file: " + e.getMessage());
            }
        } else {
            System.out.println(output);
        }
    }

    private static List<String> tokenize(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder currentToken = new StringBuilder();
        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;
        boolean escapingOutsideQuotes = false;
        boolean escapingInsideDoubleQuotes = false;
        
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            
            if (escapingOutsideQuotes) {
                currentToken.append(c);
                escapingOutsideQuotes = false;
            } else if (escapingInsideDoubleQuotes) {
                if (c == '"' || c == '\\') {
                    currentToken.append(c);
                } else {
                    currentToken.append('\\');
                    currentToken.append(c);
                }
                escapingInsideDoubleQuotes = false;
            } else if (inDoubleQuotes && c == '\\') {
                escapingInsideDoubleQuotes = true;
            } else if (!inSingleQuotes && !inDoubleQuotes && c == '\\') {
                escapingOutsideQuotes = true;
            } else if (c == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes;
            } else if (c == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes;
            } else if (Character.isWhitespace(c) && !inSingleQuotes && !inDoubleQuotes) {
                if (currentToken.length() > 0) {
                    tokens.add(currentToken.toString());
                    currentToken.setLength(0); // clear the builder
                }
            } else {
                currentToken.append(c);
            }
        }
        
        // Append trailing backslashes if they were the last character
        if (escapingOutsideQuotes || escapingInsideDoubleQuotes) {
            currentToken.append('\\');
        }
        
        // Add the final token if it exists
        if (currentToken.length() > 0) {
            tokens.add(currentToken.toString());
        }
        
        return tokens;
    }

    private static void executeExternalCommand(List<String> commandParts, Path currentDirectory, String outputFile) {
        String commandName = commandParts.get(0);
        String execPath = findExecutable(commandName);
        if (execPath != null) {
            try {
                ProcessBuilder processBuilder = new ProcessBuilder(commandParts);
                processBuilder.directory(currentDirectory.toFile());
                
                if (outputFile != null) {
                    Path outPath = Path.of(outputFile);
                    if (!outPath.isAbsolute()) {
                        outPath = currentDirectory.resolve(outputFile).normalize();
                    }
                    if (outPath.getParent() != null) {
                        Files.createDirectories(outPath.getParent());
                    }
                    processBuilder.redirectOutput(outPath.toFile());
                    // Keep stderr pointing to the terminal
                    processBuilder.redirectError(ProcessBuilder.Redirect.INHERIT);
                } else {
                    processBuilder.inheritIO();
                }
                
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
