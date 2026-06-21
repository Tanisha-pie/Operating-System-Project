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

            if (initialTokens.contains("|")) {
                List<List<String>> stages = new ArrayList<>();
                List<String> currentStage = new ArrayList<>();
                for (String token : initialTokens) {
                    if (token.equals("|")) {
                        stages.add(currentStage);
                        currentStage = new ArrayList<>();
                    } else {
                        currentStage.add(token);
                    }
                }
                stages.add(currentStage);
                executePipeline(stages);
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

    private static boolean isBuiltin(String command) {
        return Set.of("echo", "exit", "type", "pwd", "cd", "jobs").contains(command);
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

    private static void pump(java.io.InputStream in, java.io.OutputStream out) {
        try {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                out.flush();
                if (Thread.currentThread().isInterrupted()) break;
            }
        } catch (Exception ignored) {}
    }

    private static void executePipeline(List<List<String>> stages) {
        java.io.InputStream currentInput = System.in;
        List<Thread> pipelineThreads = new ArrayList<>();
        List<Process> externalProcesses = new ArrayList<>();
        
        for (List<String> stageTokens : stages) {
            if (stageTokens.isEmpty()) return;
            String cmd = stageTokens.get(0);
            if (!isBuiltin(cmd) && findExecutable(cmd) == null) {
                System.out.println(cmd + ": command not found");
                return;
            }
        }

        try {
            Process finalProcess = null;
            Thread finalThread = null;
            Thread lastPumpOut = null;
            Thread lastErrThread = null;
            boolean lastIsExternal = false;

            for (int i = 0; i < stages.size(); i++) {
                List<String> stageTokens = stages.get(i);
                boolean isLastStage = (i == stages.size() - 1);
                boolean isBuiltin = isBuiltin(stageTokens.get(0));

                if (isBuiltin) {
                    java.io.PipedOutputStream pos = new java.io.PipedOutputStream();
                    java.io.PipedInputStream pis = new java.io.PipedInputStream(pos);
                    
                    java.io.InputStream finalIn = currentInput;
                    java.io.OutputStream finalOut = isLastStage ? System.out : pos;
                    
                    Thread builtinThread = new Thread(() -> {
                        Thread drainThread = null;
                        if (finalIn != System.in) {
                            drainThread = new Thread(() -> {
                                try {
                                    byte[] buffer = new byte[8192];
                                    while (finalIn.read(buffer) != -1) {
                                        if (Thread.currentThread().isInterrupted()) break;
                                    }
                                } catch (Exception ignored) {}
                            });
                            drainThread.start();
                        }
                        
                        executeBuiltin(stageTokens, finalIn, finalOut, System.err);
                        
                        if (!isLastStage) {
                            try { finalOut.close(); } catch (Exception ignored) {}
                        }
                        if (drainThread != null) drainThread.interrupt();
                    });
                    builtinThread.start();
                    pipelineThreads.add(builtinThread);

                    currentInput = isLastStage ? null : pis;
                    
                    if (isLastStage) {
                        finalThread = builtinThread;
                        lastIsExternal = false;
                    }
                } else {
                    ProcessBuilder pb = new ProcessBuilder(stageTokens);
                    pb.directory(currentDirectory.toFile());
                    
                    if (currentInput == System.in) {
                        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                    }
                    
                    Process p = pb.start();
                    externalProcesses.add(p);
                    
                    if (currentInput != System.in) {
                        java.io.InputStream finalIn = currentInput;
                        java.io.OutputStream pIn = p.getOutputStream();
                        Thread pumpIn = new Thread(() -> {
                            pump(finalIn, pIn);
                            try { pIn.close(); } catch (Exception ignored) {}
                        });
                        pumpIn.start();
                        pipelineThreads.add(pumpIn);
                    } else {
                        try { p.getOutputStream().close(); } catch (Exception ignored) {}
                    }
                    
                    Thread errThread = new Thread(() -> {
                        pump(p.getErrorStream(), System.err);
                    });
                    errThread.start();

                    if (isLastStage) {
                        java.io.InputStream pOut = p.getInputStream();
                        Thread pumpOut = new Thread(() -> {
                            pump(pOut, System.out);
                        });
                        pumpOut.start();
                        
                        lastPumpOut = pumpOut;
                        lastErrThread = errThread;
                        finalProcess = p;
                        lastIsExternal = true;
                    } else {
                        pipelineThreads.add(errThread);
                    }
                    
                    currentInput = isLastStage ? null : p.getInputStream();
                }
            }

            if (lastIsExternal && finalProcess != null) {
                finalProcess.waitFor();
                if (lastPumpOut != null) lastPumpOut.join();
                if (lastErrThread != null) lastErrThread.join();
            } else if (!lastIsExternal && finalThread != null) {
                finalThread.join();
            }
            
            for (Process p : externalProcesses) {
                if (p.isAlive()) p.destroyForcibly();
            }
            
            for (Thread t : pipelineThreads) {
                t.interrupt();
                t.join(100);
            }

        } catch (Exception e) {}
    }

    private static void refreshJobStatuses() {
        for (Job job : jobs) {
            if (job.status == JobStatus.RUNNING) {
                try {
                    if (job.process.waitFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        job.status = JobStatus.DONE;
                    } else if (!job.process.isAlive()) {
                        job.status = JobStatus.DONE;
                    }
                } catch (Exception e) {
                    if (!job.process.isAlive()) job.status = JobStatus.DONE;
                }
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
                    out.write(String.format("[%d]%c  %-24s%s%n", job.jobId, marker, "Done", job.commandLine).getBytes());
                } else if (printRunning) {
                    out.write(String.format("[%d]%c  %-24s%s%n", job.jobId, marker, "Running", job.commandLine).getBytes());
                }
            }
            out.flush();
        } catch (Exception ignored) {}

        jobs.removeAll(completedJobs);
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
                    String cleanInput = originalInput;
                    if (cleanInput.endsWith("&")) {
                        cleanInput = cleanInput.substring(0, cleanInput.lastIndexOf('&')).trim();
                    }
                    jobs.add(new Job(jobId, process, new ArrayList<>(commandParts), cleanInput));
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
