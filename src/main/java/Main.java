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
    private static Path currentDirectory = Path.of("").toAbsolutePath();

    private static int allocateJobId() {
        if (jobs.isEmpty()) return 1;
        return jobs.stream().mapToInt(job -> job.jobId).max().orElse(0) + 1;
    }

    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);
        while (true) {
            refreshJobStatuses();
            printAndReapJobs(false, System.out);
            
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
                executePipeline(leftTokens, rightTokens);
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

            java.io.OutputStream outStream = System.out;
            java.io.OutputStream errStream = System.err;
            
            if (redirInfo.stdoutFile != null) {
                Path outPath = Path.of(redirInfo.stdoutFile);
                if (!outPath.isAbsolute()) outPath = currentDirectory.resolve(redirInfo.stdoutFile).normalize();
                if (outPath.getParent() != null) Files.createDirectories(outPath.getParent());
                outStream = Files.newOutputStream(outPath, StandardOpenOption.CREATE, redirInfo.appendStdout ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING);
            }
            if (redirInfo.stderrFile != null) {
                Path errPath = Path.of(redirInfo.stderrFile);
                if (!errPath.isAbsolute()) errPath = currentDirectory.resolve(redirInfo.stderrFile).normalize();
                if (errPath.getParent() != null) Files.createDirectories(errPath.getParent());
                errStream = Files.newOutputStream(errPath, StandardOpenOption.CREATE, redirInfo.appendStderr ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING);
            }

            // Try executing as a builtin
            if (executeBuiltin(commandParts, System.in, outStream, errStream)) {
                if (outStream != System.out) outStream.close();
                if (errStream != System.err) errStream.close();
            } else {
                if (outStream != System.out) outStream.close();
                if (errStream != System.err) errStream.close();
                executeExternalCommand(commandParts, redirInfo, background, input);
            }
        }
    }

    private static boolean executeBuiltin(List<String> commandParts, java.io.InputStream in, java.io.OutputStream out, java.io.OutputStream err) {
        if (commandParts.isEmpty()) return false;
        String command = commandParts.get(0);
        String arguments = commandParts.size() > 1 ? String.join(" ", commandParts.subList(1, commandParts.size())) : "";
        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd", "jobs");
        
        if (!builtins.contains(command)) return false;
        
        try {
            if (command.equals("echo")) {
                out.write((arguments + "\n").getBytes());
                out.flush();
            } else if (command.equals("pwd")) {
                out.write((currentDirectory.toString() + "\n").getBytes());
                out.flush();
            } else if (command.equals("type")) {
                if (builtins.contains(arguments)) {
                    out.write((arguments + " is a shell builtin\n").getBytes());
                } else {
                    String execPath = findExecutable(arguments);
                    if (execPath != null) {
                        out.write((arguments + " is " + execPath + "\n").getBytes());
                    } else {
                        out.write((arguments + ": not found\n").getBytes());
                    }
                }
                out.flush();
            } else if (command.equals("exit")) {
                System.exit(0);
            } else if (command.equals("cd")) {
                if (arguments.startsWith("~")) {
                    String homeDir = System.getenv("HOME");
                    if (homeDir != null) arguments = homeDir + arguments.substring(1);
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
                    err.write(("cd: " + arguments + ": No such file or directory\n").getBytes());
                    err.flush();
                }
            } else if (command.equals("jobs")) {
                refreshJobStatuses();
                printAndReapJobs(true, out);
            }
        } catch (Exception ignored) {}
        
        return true;
    }

    private static void executePipeline(List<String> leftTokens, List<String> rightTokens) {
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) return;
        
        String leftCmd = leftTokens.get(0);
        String rightCmd = rightTokens.get(0);
        
        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd", "jobs");
        boolean leftIsBuiltin = builtins.contains(leftCmd);
        boolean rightIsBuiltin = builtins.contains(rightCmd);
        
        String leftExec = leftIsBuiltin ? null : findExecutable(leftCmd);
        String rightExec = rightIsBuiltin ? null : findExecutable(rightCmd);
        
        if (!leftIsBuiltin && leftExec == null) {
            System.out.println(leftCmd + ": command not found");
            return;
        }
        if (!rightIsBuiltin && rightExec == null) {
            System.out.println(rightCmd + ": command not found");
            return;
        }
        
        try {
            if (!leftIsBuiltin && !rightIsBuiltin) {
                // 1. external | external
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
                if (leftProcess.isAlive()) leftProcess.destroy();
                outThread.join();

            } else if (leftIsBuiltin && !rightIsBuiltin) {
                // 2. builtin | external
                java.io.PipedOutputStream pos = new java.io.PipedOutputStream();
                java.io.PipedInputStream pis = new java.io.PipedInputStream(pos);

                ProcessBuilder rightPB = new ProcessBuilder(rightTokens);
                rightPB.directory(currentDirectory.toFile());
                Process rightProcess = rightPB.start();

                Thread pipeThread = new Thread(() -> {
                    try (
                        java.io.InputStream in = pis;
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

                Thread builtinThread = new Thread(() -> {
                    executeBuiltin(leftTokens, System.in, pos, System.err);
                    try { pos.close(); } catch (Exception ignored) {}
                });
                builtinThread.start();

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

                Thread errThread = new Thread(() -> {
                    try (java.io.InputStream in = rightProcess.getErrorStream()) {
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            System.err.write(buffer, 0, n);
                            System.err.flush();
                        }
                    } catch (java.io.IOException ignored) {}
                });
                errThread.start();

                rightProcess.waitFor();
                outThread.join();

            } else if (!leftIsBuiltin && rightIsBuiltin) {
                // 3. external | builtin
                ProcessBuilder leftPB = new ProcessBuilder(leftTokens);
                leftPB.directory(currentDirectory.toFile());
                Process leftProcess = leftPB.start();

                java.io.InputStream externalStdout = leftProcess.getInputStream();

                Thread drainThread = new Thread(() -> {
                    try {
                        byte[] buffer = new byte[8192];
                        while (externalStdout.read(buffer) != -1) {}
                    } catch (Exception ignored) {}
                });
                drainThread.start();

                Thread builtinThread = new Thread(() -> {
                    executeBuiltin(rightTokens, externalStdout, System.out, System.err);
                });
                builtinThread.start();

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

                builtinThread.join();
                leftProcess.waitFor();

            } else {
                // 4. builtin | builtin
                java.io.PipedOutputStream pos = new java.io.PipedOutputStream();
                java.io.PipedInputStream pis = new java.io.PipedInputStream(pos);

                Thread leftBuiltinThread = new Thread(() -> {
                    executeBuiltin(leftTokens, System.in, pos, System.err);
                    try { pos.close(); } catch (Exception ignored) {}
                });

                Thread rightBuiltinThread = new Thread(() -> {
                    executeBuiltin(rightTokens, pis, System.out, System.err);
                });

                leftBuiltinThread.start();
                rightBuiltinThread.start();

                leftBuiltinThread.join();
                rightBuiltinThread.join();
            }

        } catch (Exception e) {}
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

    private static void printAndReapJobs(boolean printRunning, java.io.OutputStream out) {
        List<Job> completedJobs = jobs.stream()
                .filter(job -> job.status == JobStatus.DONE)
                .collect(java.util.stream.Collectors.toList());

        if (!printRunning && completedJobs.isEmpty()) return;

        List<Job> displayJobs = new ArrayList<>(jobs);
        Job currentJob = displayJobs.isEmpty() ? null : displayJobs.get(displayJobs.size() - 1);
        Job previousJob = displayJobs.size() > 1 ? displayJobs.get(displayJobs.size() - 2) : null;

        try {
            for (Job job : displayJobs) {
                char marker = ' ';
                if (job == currentJob) marker = '+';
                else if (job == previousJob) marker = '-';

                if (job.status == JobStatus.DONE) {
                    out.write(String.format("[%d]%c  %-24s%s%n", job.jobId, marker, "Done", formatDoneCommand(job)).getBytes());
                } else if (printRunning) {
                    out.write(String.format("[%d]%c  %-24s%s%n", job.jobId, marker, "Running", job.commandLine).getBytes());
                }
            }
            out.flush();
        } catch (Exception ignored) {}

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
                    i--;
                }
            } else if (token.equals(">>") || token.equals("1>>")) {
                if (i + 1 < tokens.size()) {
                    stdoutFile = tokens.get(i + 1);
                    appendStdout = true;
                    tokens.remove(i);
                    tokens.remove(i);
                    i--;
                }
            } else if (token.equals("2>")) {
                if (i + 1 < tokens.size()) {
                    stderrFile = tokens.get(i + 1);
                    appendStderr = false;
                    tokens.remove(i);
                    tokens.remove(i);
                    i--;
                }
            } else if (token.equals("2>>")) {
                if (i + 1 < tokens.size()) {
                    stderrFile = tokens.get(i + 1);
                    appendStderr = true;
                    tokens.remove(i);
                    tokens.remove(i);
                    i--;
                }
            }
        }
        
        return new RedirectionInfo(tokens, stdoutFile, appendStdout, stderrFile, appendStderr);
    }

    private static void printStandardError(String output, String errorFile, boolean append, Path currentDirectory) {
        if (errorFile != null) {
            Path errPath = Path.of(errorFile);
            if (!errPath.isAbsolute()) {
                errPath = currentDirectory.resolve(errorFile).normalize();
            }
            try {
                if (errPath.getParent() != null) Files.createDirectories(errPath.getParent());
                if (append) {
                    Files.writeString(errPath, output + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } else {
                    Files.writeString(errPath, output + "\n", StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                }
            } catch (Exception e) {}
        } else {
            System.err.println(output);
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

    private static void executeExternalCommand(List<String> commandParts, RedirectionInfo redirInfo, boolean background, String originalInput) {
        String commandName = commandParts.get(0);
        String execPath = findExecutable(commandName);
        if (execPath != null) {
            try {
                ProcessBuilder processBuilder = new ProcessBuilder(commandParts);
                processBuilder.directory(currentDirectory.toFile());
                
                processBuilder.redirectInput(ProcessBuilder.Redirect.INHERIT);
                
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
            } catch (Exception e) {}
        } else {
            printStandardError(commandName + ": command not found", redirInfo.stderrFile, redirInfo.appendStderr, currentDirectory);
        }
    }

    private static String findExecutable(String commandName) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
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
