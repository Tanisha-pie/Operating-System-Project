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
    static class RedirectionInfo {
        List<String> commandTokens;
        String stdoutFile;
        boolean appendStdout;
        String stderrFile;
        boolean appendStderr;

        RedirectionInfo(List<String> commandTokens, String stdoutFile, boolean appendStdout, String stderrFile, boolean appendStderr) {
            this.commandTokens = commandTokens;
            this.stdoutFile = stdoutFile;
            this.appendStdout = appendStdout;
            this.stderrFile = stderrFile;
            this.appendStderr = appendStderr;
        }
    }

    enum JobStatus {
        RUNNING,
        DONE
    }

    static class Job {
        int jobId;
        Process process;
        List<String> commandTokens;
        String commandLine;
        JobStatus status;

        Job(int jobId, Process process, List<String> commandTokens, String commandLine) {
            this.jobId = jobId;
            this.process = process;
            this.commandTokens = commandTokens;
            this.commandLine = commandLine;
            this.status = JobStatus.RUNNING;
        }
    }

    private static List<Job> jobs = new ArrayList<>();

    private static int allocateJobId() {
        if (jobs.isEmpty()) return 1;
        return jobs.stream().mapToInt(job -> job.jobId).max().orElse(0) + 1;
    }

    public static void main(String[] args) throws Exception {
        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd", "jobs");
        Path currentDirectory = Path.of("").toAbsolutePath();
        
        Scanner scanner = new Scanner(System.in);
        while (true) {
            refreshJobStatuses();
            printAndReapJobs(false);
            
            System.out.print("$ ");
            System.out.flush();
            if (!scanner.hasNextLine()) break;
            String input = scanner.nextLine();
            if (input.trim().isEmpty()) continue;
            
            List<String> initialTokens = tokenize(input);
            if (initialTokens.isEmpty()) continue;

            int pipeIndex = initialTokens.indexOf("|");
            if (pipeIndex != -1) {
                List<String> leftTokens = initialTokens.subList(0, pipeIndex);
                List<String> rightTokens = initialTokens.subList(pipeIndex + 1, initialTokens.size());
                executePipeline(leftTokens, rightTokens, currentDirectory);
                continue;
            }

            // Parse for Output Redirection (Stdout & Stderr)
            RedirectionInfo redirInfo = extractRedirection(initialTokens);
            List<String> commandParts = redirInfo.commandTokens;

            if (commandParts.isEmpty()) continue;

            // Parse for Background Execution
            boolean background = false;
            if (commandParts.get(commandParts.size() - 1).equals("&")) {
                background = true;
                commandParts.remove(commandParts.size() - 1);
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
                printStandardOutput(arguments, redirInfo.stdoutFile, redirInfo.appendStdout, currentDirectory);
                if (redirInfo.stderrFile != null) {
                    createEmptyFile(redirInfo.stderrFile, redirInfo.appendStderr, currentDirectory);
                }
            } else if (command.equals("pwd")) {
                printStandardOutput(currentDirectory.toString(), redirInfo.stdoutFile, redirInfo.appendStdout, currentDirectory);
                if (redirInfo.stderrFile != null) createEmptyFile(redirInfo.stderrFile, redirInfo.appendStderr, currentDirectory);
            } else if (command.equals("jobs")) {
                refreshJobStatuses();
                printAndReapJobs(true);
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
                    if (redirInfo.stderrFile != null) createEmptyFile(redirInfo.stderrFile, redirInfo.appendStderr, currentDirectory);
                } else {
                    printStandardError("cd: " + arguments + ": No such file or directory", redirInfo.stderrFile, redirInfo.appendStderr, currentDirectory);
                }
                
                if (redirInfo.stdoutFile != null) createEmptyFile(redirInfo.stdoutFile, redirInfo.appendStdout, currentDirectory);
            } else if (command.equals("type")) {
                if (builtins.contains(arguments)) {
                    printStandardOutput(arguments + " is a shell builtin", redirInfo.stdoutFile, redirInfo.appendStdout, currentDirectory);
                } else {
                    String execPath = findExecutable(arguments);
                    if (execPath != null) {
                        printStandardOutput(arguments + " is " + execPath, redirInfo.stdoutFile, redirInfo.appendStdout, currentDirectory);
                    } else {
                        System.out.println(arguments + ": not found"); 
                    }
                }
                if (redirInfo.stderrFile != null) createEmptyFile(redirInfo.stderrFile, redirInfo.appendStderr, currentDirectory);
            } else {
                // External Command Execution receives the original raw input string to save to the job list
                executeExternalCommand(commandParts, currentDirectory, redirInfo, background, input);
            }
        }
    }

    private static void refreshJobStatuses() {
        for (Job job : jobs) {
            if (!job.process.isAlive()) {
                job.status = JobStatus.DONE;
            } else {
                job.status = JobStatus.RUNNING;
            }
        }
    }

    private static void printAndReapJobs(boolean printRunning) {
        List<Job> completedJobs = jobs.stream()
                .filter(job -> job.status == JobStatus.DONE)
                .collect(java.util.stream.Collectors.toList());

        if (!printRunning && completedJobs.isEmpty()) return;

        List<Job> displayJobs = new ArrayList<>(jobs);
        Job currentJob = displayJobs.isEmpty() ? null : displayJobs.get(displayJobs.size() - 1);
        Job previousJob = displayJobs.size() > 1 ? displayJobs.get(displayJobs.size() - 2) : null;

        for (Job job : displayJobs) {
            char marker = ' ';
            if (job == currentJob) marker = '+';
            else if (job == previousJob) marker = '-';

            if (job.status == JobStatus.DONE) {
                System.out.printf("[%d]%c  %-24s%s%n", job.jobId, marker, "Done", formatDoneCommand(job));
            } else if (printRunning) {
                System.out.printf("[%d]%c  %-24s%s%n", job.jobId, marker, "Running", job.commandLine);
            }
        }

        jobs.removeAll(completedJobs);
    }

    private static String formatDoneCommand(Job job) {
        String cmd = job.commandLine;
        if (cmd.endsWith("&")) {
            cmd = cmd.substring(0, cmd.lastIndexOf('&')).trim();
        }
        return cmd;
    }

    private static RedirectionInfo extractRedirection(List<String> tokens) {
        String stdoutFile = null;
        boolean appendStdout = false;
        String stderrFile = null;
        boolean appendStderr = false;
        
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (token.equals(">") || token.equals("1>")) {
                if (i + 1 < tokens.size()) {
                    stdoutFile = tokens.get(i + 1);
                    appendStdout = false;
                    tokens.remove(i);
                    tokens.remove(i);
                    i--; // adjust loop index
                }
            } else if (token.equals(">>") || token.equals("1>>")) {
                if (i + 1 < tokens.size()) {
                    stdoutFile = tokens.get(i + 1);
                    appendStdout = true;
                    tokens.remove(i);
                    tokens.remove(i);
                    i--; // adjust loop index
                }
            } else if (token.equals("2>")) {
                if (i + 1 < tokens.size()) {
                    stderrFile = tokens.get(i + 1);
                    appendStderr = false;
                    tokens.remove(i);
                    tokens.remove(i);
                    i--; // adjust loop index
                }
            } else if (token.equals("2>>")) {
                if (i + 1 < tokens.size()) {
                    stderrFile = tokens.get(i + 1);
                    appendStderr = true;
                    tokens.remove(i);
                    tokens.remove(i);
                    i--; // adjust loop index
                }
            }
        }
        
        return new RedirectionInfo(tokens, stdoutFile, appendStdout, stderrFile, appendStderr);
    }

    private static void createEmptyFile(String file, boolean append, Path currentDirectory) {
        try {
            Path outPath = Path.of(file);
            if (!outPath.isAbsolute()) outPath = currentDirectory.resolve(file).normalize();
            if (outPath.getParent() != null) Files.createDirectories(outPath.getParent());
            if (append) {
                if (!Files.exists(outPath)) {
                    Files.createFile(outPath);
                }
            } else {
                Files.writeString(outPath, "", StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            }
        } catch (Exception e) {}
    }

    private static void printStandardOutput(String output, String outputFile, boolean append, Path currentDirectory) {
        if (outputFile != null) {
            Path outPath = Path.of(outputFile);
            if (!outPath.isAbsolute()) {
                outPath = currentDirectory.resolve(outputFile).normalize();
            }
            try {
                if (outPath.getParent() != null) {
                    Files.createDirectories(outPath.getParent());
                }
                if (append) {
                    Files.writeString(outPath, output + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } else {
                    Files.writeString(outPath, output + "\n", StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                }
            } catch (Exception e) {
                System.out.println("shell: " + e.getMessage());
            }
        } else {
            System.out.println(output);
        }
    }

    private static void printStandardError(String output, String errorFile, boolean append, Path currentDirectory) {
        if (errorFile != null) {
            Path errPath = Path.of(errorFile);
            if (!errPath.isAbsolute()) {
                errPath = currentDirectory.resolve(errorFile).normalize();
            }
            try {
                if (errPath.getParent() != null) {
                    Files.createDirectories(errPath.getParent());
                }
                if (append) {
                    Files.writeString(errPath, output + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } else {
                    Files.writeString(errPath, output + "\n", StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                }
            } catch (Exception e) {
                System.out.println("shell: " + e.getMessage());
            }
        } else {
            System.out.println(output);
        }
    }

    private static void executePipeline(List<String> leftTokens, List<String> rightTokens, Path currentDirectory) {
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) return;
        
        String leftCmd = leftTokens.get(0);
        String rightCmd = rightTokens.get(0);
        String leftExec = findExecutable(leftCmd);
        String rightExec = findExecutable(rightCmd);
        
        if (leftExec == null) {
            System.out.println(leftCmd + ": command not found");
            return;
        }
        if (rightExec == null) {
            System.out.println(rightCmd + ": command not found");
            return;
        }
        
        try {
            ProcessBuilder leftPB = new ProcessBuilder(leftTokens);
            leftPB.directory(currentDirectory.toFile());
            
            Process leftProcess = leftPB.start();

            ProcessBuilder rightPB = new ProcessBuilder(rightTokens);
            rightPB.directory(currentDirectory.toFile());
            
            Process rightProcess = rightPB.start();

            Thread pipeThread = new Thread(() -> {
                try (
                    java.io.InputStream in = leftProcess.getInputStream();
                    java.io.OutputStream out = rightProcess.getOutputStream()
                ) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                        out.flush();
                    }
                } catch (java.io.IOException ignored) {}
            });
            pipeThread.start();

            Thread outThread = new Thread(() -> {
                try (java.io.InputStream in = rightProcess.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        System.out.write(buffer, 0, n);
                        System.out.flush();
                    }
                } catch (java.io.IOException ignored) {}
            });
            outThread.start();

            Thread rightErrThread = new Thread(() -> {
                try (java.io.InputStream in = rightProcess.getErrorStream()) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        System.err.write(buffer, 0, n);
                        System.err.flush();
                    }
                } catch (java.io.IOException ignored) {}
            });
            rightErrThread.start();

            Thread leftErrThread = new Thread(() -> {
                try (java.io.InputStream in = leftProcess.getErrorStream()) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        System.err.write(buffer, 0, n);
                        System.err.flush();
                    }
                } catch (java.io.IOException ignored) {}
            });
            leftErrThread.start();

            rightProcess.waitFor();
            
            if (leftProcess.isAlive()) {
                leftProcess.destroy();
            }
            
            outThread.join();
        } catch (Exception e) {
            // Ignore gracefully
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
                    currentToken.setLength(0);
                }
            } else {
                currentToken.append(c);
            }
        }
        
        if (escapingOutsideQuotes || escapingInsideDoubleQuotes) {
            currentToken.append('\\');
        }
        
        if (currentToken.length() > 0) {
            tokens.add(currentToken.toString());
        }
        
        return tokens;
    }

    private static void executeExternalCommand(List<String> commandParts, Path currentDirectory, RedirectionInfo redirInfo, boolean background, String originalInput) {
        String commandName = commandParts.get(0);
        String execPath = findExecutable(commandName);
        if (execPath != null) {
            try {
                ProcessBuilder processBuilder = new ProcessBuilder(commandParts);
                processBuilder.directory(currentDirectory.toFile());
                
                // STDIN
                processBuilder.redirectInput(ProcessBuilder.Redirect.INHERIT);
                
                // STDOUT
                if (redirInfo.stdoutFile != null) {
                    Path outPath = Path.of(redirInfo.stdoutFile);
                    if (!outPath.isAbsolute()) outPath = currentDirectory.resolve(redirInfo.stdoutFile).normalize();
                    if (outPath.getParent() != null) Files.createDirectories(outPath.getParent());
                    
                    if (redirInfo.appendStdout) {
                        processBuilder.redirectOutput(ProcessBuilder.Redirect.appendTo(outPath.toFile()));
                    } else {
                        processBuilder.redirectOutput(outPath.toFile());
                    }
                } else {
                    processBuilder.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                }

                // STDERR
                if (redirInfo.stderrFile != null) {
                    Path errPath = Path.of(redirInfo.stderrFile);
                    if (!errPath.isAbsolute()) errPath = currentDirectory.resolve(redirInfo.stderrFile).normalize();
                    if (errPath.getParent() != null) Files.createDirectories(errPath.getParent());
                    
                    if (redirInfo.appendStderr) {
                        processBuilder.redirectError(ProcessBuilder.Redirect.appendTo(errPath.toFile()));
                    } else {
                        processBuilder.redirectError(errPath.toFile());
                    }
                } else {
                    processBuilder.redirectError(ProcessBuilder.Redirect.INHERIT);
                }
                
                Process process = processBuilder.start();
                
                if (background) {
                    int jobId = allocateJobId();
                    jobs.add(new Job(jobId, process, new ArrayList<>(commandParts), originalInput));
                    System.out.println("[" + jobId + "] " + process.pid());
                } else {
                    process.waitFor();
                }
            } catch (Exception e) {
                // Ignore gracefully
            }
        } else {
            printStandardError(commandName + ": command not found", redirInfo.stderrFile, redirInfo.appendStderr, currentDirectory);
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
