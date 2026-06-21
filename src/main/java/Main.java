import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import java.util.Iterator;

public class Main {
    private static final List<String> BUILTINS = Arrays.asList("exit", "echo", "type", "pwd", "cd", "jobs", "complete", "history", "declare");

    private static List<String> history = new ArrayList<>();
    private static int lastAppendedIndex = 0;
    
    private static String getHistoryFilePath() {
        String env = System.getenv("HISTFILE");
        if (env != null) return env;
        String home = System.getenv("HOME");
        if (home == null) home = System.getProperty("user.home");
        return home + "/.shell_history";
    }

    private static void loadHistory(String file) {
        try {
            File f = new File(file != null ? file : getHistoryFilePath());
            if (f.exists()) {
                history.addAll(Files.readAllLines(f.toPath()));
                lastAppendedIndex = history.size();
            }
        } catch (Exception e) {}
    }

    private static void writeHistory(String file, boolean append) {
        try {
            File f = new File(file != null ? file : getHistoryFilePath());
            if (!append) {
                Files.write(f.toPath(), history);
                lastAppendedIndex = history.size();
            } else {
                List<String> newEntries = history.subList(lastAppendedIndex, history.size());
                Files.write(f.toPath(), newEntries, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                lastAppendedIndex = history.size();
            }
        } catch (Exception e) {}
    }

    private static void appendHistory(String cmd) {
        if (cmd == null || cmd.trim().isEmpty()) return;
        history.add(cmd);
    }

    static class CompletionSpec {
        String flag;
        String arg;
        public CompletionSpec(String flag, String arg) {
            this.flag = flag;
            this.arg = arg;
        }
    }

    private static java.util.Map<String, CompletionSpec> completions = new java.util.TreeMap<>();
    private static java.util.Map<String, String> variables = new java.util.HashMap<>();
    private static String currentDir = System.getenv("PWD") != null ? System.getenv("PWD") : System.getProperty("user.dir");

    static class Job {
        int id;
        Process process;
        String commandLine;
        String state = "Running";
        long pid = -1;
    }

    private static List<Job> jobsList = new ArrayList<>();

    static class Command {
        List<String> args = new ArrayList<>();
        String stdoutFile;
        boolean appendStdout;
        String stderrFile;
        boolean appendStderr;

        public Command(List<String> tokens) {
            for (int i = 0; i < tokens.size(); i++) {
                String token = tokens.get(i);
                if (token.equals(">") || token.equals("1>")) {
                    stdoutFile = tokens.get(++i);
                    appendStdout = false;
                } else if (token.equals(">>") || token.equals("1>>")) {
                    stdoutFile = tokens.get(++i);
                    appendStdout = true;
                } else if (token.equals("2>")) {
                    stderrFile = tokens.get(++i);
                    appendStderr = false;
                } else if (token.equals("2>>")) {
                    stderrFile = tokens.get(++i);
                    appendStderr = true;
                } else {
                    args.add(token);
                }
            }
        }
    }

    private static void setRawMode() {
        try {
            String[] cmd = {"/bin/sh", "-c", "stty -icanon -echo </dev/tty"};
            Runtime.getRuntime().exec(cmd).waitFor();
        } catch (Exception e) {}
    }

    private static void setCookedMode() {
        try {
            String[] cmd = {"/bin/sh", "-c", "stty sane </dev/tty"};
            Runtime.getRuntime().exec(cmd).waitFor();
        } catch (Exception e) {}
    }

    private static void handleTab(StringBuilder sb, boolean lastWasTab) {
        String input = sb.toString();
        if (input.isEmpty()) {
            System.out.print("\007");
            System.out.flush();
            return;
        }

        int lastSpace = input.lastIndexOf(" ");
        boolean isFirstWord = lastSpace == -1;
        String prefix = isFirstWord ? input : input.substring(lastSpace + 1);

        java.util.Set<String> matches = new java.util.TreeSet<>();

        if (isFirstWord) {
            for (String b : BUILTINS) {
                if (b.startsWith(prefix)) matches.add(b);
            }
            String pathEnv = System.getenv("PATH");
            if (pathEnv != null) {
                for (String dir : pathEnv.split(File.pathSeparator)) {
                    File d = new File(dir);
                    if (d.isDirectory()) {
                        File[] files = d.listFiles();
                        if (files != null) {
                            for (File f : files) {
                                if (f.isFile() && f.canExecute() && f.getName().startsWith(prefix)) {
                                    matches.add(f.getName());
                                }
                            }
                        }
                    }
                }
            }
        } else {
            List<String> inputTokens = parseLine(input);
            String cmdName = inputTokens.isEmpty() ? "" : inputTokens.get(0);
            String precedingWord = "";
            if (input.endsWith(" ")) {
                precedingWord = inputTokens.isEmpty() ? "" : inputTokens.get(inputTokens.size() - 1);
            } else {
                precedingWord = inputTokens.size() > 1 ? inputTokens.get(inputTokens.size() - 2) : cmdName;
            }

            if (completions.containsKey(cmdName)) {
                CompletionSpec spec = completions.get(cmdName);
                if (spec.flag.equals("-W")) {
                    String[] words = spec.arg.split(" ");
                    for (String w : words) {
                        if (w.startsWith(prefix)) {
                            matches.add(w);
                        }
                    }
                } else if (spec.flag.equals("-C")) {
                    try {
                        ProcessBuilder pb = new ProcessBuilder(spec.arg, cmdName, prefix, precedingWord);
                        pb.environment().put("COMP_LINE", input);
                        pb.environment().put("COMP_POINT", String.valueOf(input.length()));
                        Process p = pb.start();
                        java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (!line.trim().isEmpty() && line.startsWith(prefix)) {
                                matches.add(line.trim());
                            }
                        }
                        p.waitFor();
                    } catch (Exception e) {}
                }
            } else {
                
            String searchPrefix;
            File searchDir;
            int lastSlash = prefix.lastIndexOf('/');
            if (lastSlash != -1) {
                String dirPath = prefix.substring(0, lastSlash + 1);
                searchPrefix = prefix.substring(lastSlash + 1);
                if (dirPath.startsWith("~")) {
                    dirPath = dirPath.replaceFirst("~", System.getenv("HOME"));
                }
                File d = new File(dirPath);
                searchDir = d.isAbsolute() ? d : new File(currentDir, dirPath);
            } else {
                searchDir = new File(currentDir);
                searchPrefix = prefix;
            }

            File[] files = searchDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().startsWith(searchPrefix)) {
                        String name = f.getName();
                        if (f.isDirectory()) {
                            name += "/";
                        }
                        if (lastSlash != -1) {
                            name = prefix.substring(0, lastSlash + 1) + name;
                        }
                        matches.add(name);
                    }
                }
            }
        }
        }

        List<String> sortedMatches = new ArrayList<>(matches);
        if (sortedMatches.isEmpty()) {
            System.out.print("\007");
        } else if (sortedMatches.size() == 1) {
            String match = sortedMatches.get(0);
            String remainder = match.substring(prefix.length());
            if (match.endsWith("/")) {
                sb.append(remainder);
                System.out.print(remainder);
            } else {
                sb.append(remainder).append(" ");
                System.out.print(remainder + " ");
            }
        } else {
            String lcp = sortedMatches.get(0);
            for (String m : sortedMatches) {
                while (!m.startsWith(lcp)) {
                    lcp = lcp.substring(0, lcp.length() - 1);
                }
            }
            if (lcp.length() > prefix.length()) {
                String remainder = lcp.substring(prefix.length());
                sb.append(remainder);
                System.out.print(remainder);
            } else {
                System.out.print("\007");
                if (lastWasTab) {
                    System.out.print("\n");
                    for (int i = 0; i < sortedMatches.size(); i++) {
                        System.out.print(sortedMatches.get(i));
                        if (i < sortedMatches.size() - 1) System.out.print("  ");
                    }
                    System.out.print("\n$ " + sb.toString());
                }
            }
        }
        System.out.flush();
    }

    private static String readLine() throws Exception {
        StringBuilder sb = new StringBuilder();
        boolean lastWasTab = false;
        int historyIndex = history.size();
        String currentLine = "";
        
        while (true) {
            int c = System.in.read();
            if (c == -1) {
                setCookedMode();
                return sb.length() > 0 ? sb.toString() : null;
            }
            
            if (c == 3 || c == 4) { 
                setCookedMode();
                if (c == 4 && sb.length() == 0) return null;
                System.out.print("^C\n");
                System.out.flush();
                return "";
            }
            
            if (c == '\r' || c == '\n') {
                System.out.print("\n");
                System.out.flush();
                return sb.toString();
            } else if (c == 127 || c == 8) { 
                if (sb.length() > 0) {
                    sb.deleteCharAt(sb.length() - 1);
                    System.out.print("\b \b");
                    System.out.flush();
                }
                lastWasTab = false;
            } else if (c == '\t') {
                handleTab(sb, lastWasTab);
                lastWasTab = true;
                continue;
            } else if (c >= 32) { 
                sb.append((char) c);
                System.out.print((char) c);
                System.out.flush();
                lastWasTab = false;
            } else if (c == 27) {
                int c2 = System.in.read();
                int c3 = System.in.read();
                if (c2 == '[' && c3 == 'A') { 
                    if (historyIndex > 0) {
                        if (historyIndex == history.size()) {
                            currentLine = sb.toString();
                        }
                        historyIndex--;
                        String histLine = history.get(historyIndex);
                        System.out.print("\r\033[K$ " + histLine);
                        System.out.flush();
                        sb.setLength(0);
                        sb.append(histLine);
                    } else {
                        System.out.print("\007");
                        System.out.flush();
                    }
                } else if (c2 == '[' && c3 == 'B') { 
                    if (historyIndex < history.size()) {
                        historyIndex++;
                        String histLine = (historyIndex == history.size()) ? currentLine : history.get(historyIndex);
                        System.out.print("\r\033[K$ " + histLine);
                        System.out.flush();
                        sb.setLength(0);
                        sb.append(histLine);
                    } else {
                        System.out.print("\007");
                        System.out.flush();
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (System.getenv("HISTFILE") != null) {
            loadHistory(null);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            writeHistory(null, false);
        }));
        setRawMode();
        while (true) {
            try { Thread.sleep(20); } catch (Exception e) {}
            
            Iterator<Job> it = jobsList.iterator();
            while (it.hasNext()) {
                Job job = it.next();
                if (job.state.equals("Running") && (job.process == null || !job.process.isAlive())) {
                    job.state = "Done";
                    String displayCmd = job.commandLine + (job.state.equals("Running") ? " &" : "");
                    System.out.println(String.format("[%d]%c  %-24s%s", job.id, getJobMarker(job), job.state, displayCmd));
                    it.remove();
                }
            }

            System.out.print("$ ");
            System.out.flush();
            String rawLine = readLine();
            if (rawLine == null) {
                break;
            }
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            appendHistory(line);

            List<String> tokens = parseLine(line);
            if (tokens.isEmpty()) continue;

            boolean background = false;
            if (tokens.get(tokens.size() - 1).equals("&")) {
                background = true;
                tokens.remove(tokens.size() - 1);
            }

            List<Command> pipeStages = new ArrayList<>();
            List<String> currentTokens = new ArrayList<>();
            for (String t : tokens) {
                if (t.equals("|")) {
                    pipeStages.add(new Command(currentTokens));
                    currentTokens = new ArrayList<>();
                } else {
                    currentTokens.add(t);
                }
            }
            pipeStages.add(new Command(currentTokens));

            if (pipeStages.isEmpty() || pipeStages.get(0).args.isEmpty()) continue;

            String fullCommandStr = String.join(" ", tokens);
            
            if (pipeStages.size() == 1 && !background) {
                executeSingleCommand(pipeStages.get(0), System.in, System.out, System.err);
            } else {
                executePipeline(pipeStages, background, fullCommandStr);
            }
        }
    }

    private static void executePipeline(List<Command> pipeStages, boolean background, String fullCmdStr) {
        InputStream currentInput = System.in;
        List<Process> processesToWait = new ArrayList<>();
        Process lastProcess = null;

        for (int i = 0; i < pipeStages.size(); i++) {
            Command cmd = pipeStages.get(i);
            boolean isLast = (i == pipeStages.size() - 1);

            if (cmd.args.isEmpty()) continue;
            String commandName = cmd.args.get(0);

            if (BUILTINS.contains(commandName)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                PrintStream outStream;
                if (isLast && cmd.stdoutFile != null) {
                    try {
                        File f = new File(Paths.get(currentDir).resolve(cmd.stdoutFile).toString());
                        outStream = new PrintStream(new FileOutputStream(f, cmd.appendStdout));
                    } catch (Exception e) { outStream = new PrintStream(baos); }
                } else if (isLast) {
                    outStream = System.out;
                } else {
                    outStream = new PrintStream(baos);
                }

                PrintStream errStream = System.err;
                if (cmd.stderrFile != null) {
                    try {
                        File f = new File(Paths.get(currentDir).resolve(cmd.stderrFile).toString());
                        errStream = new PrintStream(new FileOutputStream(f, cmd.appendStderr));
                    } catch (Exception e) {}
                }

                executeBuiltin(cmd, outStream, errStream);

                if (currentInput != System.in) {
                    try { currentInput.close(); } catch (Exception e) {}
                }

                if (!isLast) {
                    currentInput = new ByteArrayInputStream(baos.toByteArray());
                }

            } else {
                String path = findInPath(commandName);
                if (path == null) {
                    System.err.println(commandName + ": command not found");
                    return;
                }

                try {
                    ProcessBuilder pb = new ProcessBuilder(cmd.args);
                    pb.directory(new File(currentDir));

                    if (cmd.stderrFile != null) {
                        File f = new File(Paths.get(currentDir).resolve(cmd.stderrFile).toString());
                        if (cmd.appendStderr) pb.redirectError(ProcessBuilder.Redirect.appendTo(f));
                        else pb.redirectError(ProcessBuilder.Redirect.to(f));
                    } else {
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                    }

                    if (isLast) {
                        if (cmd.stdoutFile != null) {
                            File f = new File(Paths.get(currentDir).resolve(cmd.stdoutFile).toString());
                            if (cmd.appendStdout) pb.redirectOutput(ProcessBuilder.Redirect.appendTo(f));
                            else pb.redirectOutput(ProcessBuilder.Redirect.to(f));
                        } else {
                            pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        }
                    } else {
                        pb.redirectOutput(ProcessBuilder.Redirect.PIPE);
                    }

                    if (currentInput == System.in) {
                        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                    } else {
                        pb.redirectInput(ProcessBuilder.Redirect.PIPE);
                    }

                    Process p = pb.start();
                    processesToWait.add(p);
                    if (isLast) lastProcess = p;

                    if (currentInput != System.in) {
                        InputStream finalIn = currentInput;
                        OutputStream procIn = p.getOutputStream();
                        new Thread(() -> {
                            try {
                                byte[] buf = new byte[8192];
                                int n;
                                while ((n = finalIn.read(buf)) != -1) {
                                    procIn.write(buf, 0, n);
                                    procIn.flush();
                                }
                            } catch (Exception e) {}
                            finally {
                                try { procIn.close(); } catch (Exception e) {}
                                try { finalIn.close(); } catch (Exception e) {}
                            }
                        }).start();
                    }

                    if (!isLast) {
                        currentInput = p.getInputStream();
                    }
                } catch (Exception e) {
                    System.err.println(commandName + ": command not found");
                }
            }
        }

        if (background) {
            Job job = new Job();
            job.id = getNextJobId();
            job.commandLine = fullCmdStr;
            job.process = lastProcess;
            job.pid = lastProcess != null ? lastProcess.pid() : -1;
            jobsList.add(job);
            
            System.out.println("[" + job.id + "] " + job.pid);
        } else {
            for (Process p : processesToWait) {
                try { p.waitFor(); } catch (Exception e) {}
            }
        }
    }

    private static int getNextJobId() {
        for (int i = 1; ; i++) {
            boolean used = false;
            for (Job j : jobsList) {
                if (j.id == i) { used = true; break; }
            }
            if (!used) return i;
        }
    }

    private static char getJobMarker(Job job) {
        if (jobsList.isEmpty()) return ' ';
        if (jobsList.get(jobsList.size() - 1) == job) return '+';
        if (jobsList.size() > 1 && jobsList.get(jobsList.size() - 2) == job) return '-';
        return ' ';
    }

    private static void executeSingleCommand(Command cmd, InputStream in, PrintStream defaultOut, PrintStream defaultErr) {
        String commandName = cmd.args.get(0);

        PrintStream outStream = defaultOut;
        if (cmd.stdoutFile != null) {
            try {
                File f = new File(Paths.get(currentDir).resolve(cmd.stdoutFile).toString());
                outStream = new PrintStream(new FileOutputStream(f, cmd.appendStdout));
            } catch (Exception e) {}
        }
        
        PrintStream errStream = defaultErr;
        if (cmd.stderrFile != null) {
            try {
                File f = new File(Paths.get(currentDir).resolve(cmd.stderrFile).toString());
                errStream = new PrintStream(new FileOutputStream(f, cmd.appendStderr));
            } catch (Exception e) {}
        }

        if (BUILTINS.contains(commandName)) {
            executeBuiltin(cmd, outStream, errStream);
        } else {
            String path = findInPath(commandName);
            if (path != null) {
                try {
                    ProcessBuilder pb = new ProcessBuilder(cmd.args);
                    pb.directory(new File(currentDir));
                    
                    if (cmd.stdoutFile != null) {
                        File f = new File(Paths.get(currentDir).resolve(cmd.stdoutFile).toString());
                        if (cmd.appendStdout) pb.redirectOutput(ProcessBuilder.Redirect.appendTo(f));
                        else pb.redirectOutput(ProcessBuilder.Redirect.to(f));
                    } else {
                        pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                    }
                    
                    if (cmd.stderrFile != null) {
                        File f = new File(Paths.get(currentDir).resolve(cmd.stderrFile).toString());
                        if (cmd.appendStderr) pb.redirectError(ProcessBuilder.Redirect.appendTo(f));
                        else pb.redirectError(ProcessBuilder.Redirect.to(f));
                        } else {
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                    }
                    
                    pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                    Process p = pb.start();
                    p.waitFor();
                } catch (Exception e) {
                    errStream.println(commandName + ": command not found");
                }
            } else {
                errStream.println(commandName + ": command not found");
            }
        }
    }

    private static void executeBuiltin(Command cmd, PrintStream outStream, PrintStream errStream) {
        String command = cmd.args.get(0);
        String[] parts = cmd.args.toArray(new String[0]);

        if (command.equals("exit")) {
            setCookedMode();
            if (parts.length > 1) {
                try {
                    System.exit(Integer.parseInt(parts[1]));
                } catch (NumberFormatException e) {
                    System.exit(0);
                }
            } else {
                System.exit(0);
            }
        } else if (command.equals("echo")) {
            outStream.println(String.join(" ", Arrays.copyOfRange(parts, 1, parts.length)));
        } else if (command.equals("pwd")) {
            outStream.println(currentDir);
        } else if (command.equals("cd")) {
            if (parts.length > 1) {
                String target = parts[1];
                if (target.equals("~")) {
                    target = System.getenv("HOME");
                    if (target == null) target = "/";
                }
                Path newPath = Paths.get(target);
                if (!newPath.isAbsolute()) {
                    newPath = Paths.get(currentDir, target);
                }
                newPath = newPath.normalize();
                if (Files.isDirectory(newPath)) {
                    currentDir = newPath.toString();
                } else {
                    outStream.println("cd: " + parts[1] + ": No such file or directory");
                }
            }
        } else if (command.equals("type")) {
            if (parts.length > 1) {
                String target = parts[1];
                if (BUILTINS.contains(target)) {
                    outStream.println(target + " is a shell builtin");
                } else {
                    String path = findInPath(target);
                    if (path != null) {
                        outStream.println(target + " is " + path);
                    } else {
                        outStream.println(target + ": not found");
                    }
                }
            }
        } else if (command.equals("jobs")) {
            try { Thread.sleep(20); } catch (Exception e) {}
            Iterator<Job> it = jobsList.iterator();
            while (it.hasNext()) {
                Job job = it.next();
                if (job.state.equals("Running") && (job.process == null || !job.process.isAlive())) {
                    job.state = "Done";
                }
                String displayCmd = job.commandLine + (job.state.equals("Running") ? " &" : "");
                outStream.println(String.format("[%d]%c  %-24s%s", job.id, getJobMarker(job), job.state, displayCmd));
                if (job.state.equals("Done")) {
                    it.remove();
                }
            }
        } else if (command.equals("complete")) {
            if (parts.length == 1 || (parts.length == 2 && parts[1].equals("-p"))) {
                for (java.util.Map.Entry<String, CompletionSpec> entry : completions.entrySet()) {
                    outStream.println("complete " + entry.getValue().flag + " '" + entry.getValue().arg + "' " + entry.getKey());
                }
            } else if (parts.length >= 3 && parts[1].equals("-p")) {
                for (int i = 2; i < parts.length; i++) {
                    String cmdName = parts[i];
                    if (completions.containsKey(cmdName)) {
                        CompletionSpec spec = completions.get(cmdName);
                        outStream.println("complete " + spec.flag + " '" + spec.arg + "' " + cmdName);
                    } else {
                        outStream.println("complete: " + cmdName + ": no completion specification");
                    }
                }
            } else if (parts.length >= 3 && parts[1].equals("-r")) {
                for (int i = 2; i < parts.length; i++) {
                    String cmdName = parts[i];
                    if (completions.containsKey(cmdName)) {
                        completions.remove(cmdName);
                    } else {
                        outStream.println("complete: " + cmdName + ": no completion specification");
                    }
                }
            } else if (parts.length >= 4 && parts[1].startsWith("-")) {
                String flag = parts[1];
                String arg = parts[2];
                for (int i = 3; i < parts.length; i++) {
                    completions.put(parts[i], new CompletionSpec(flag, arg));
                }
            }
        } else if (command.equals("history")) {
            if (parts.length > 1 && parts[1].startsWith("-")) {
                String flag = parts[1];
                String file = parts.length > 2 ? parts[2] : null;
                if (flag.equals("-c")) {
                    history.clear();
                    lastAppendedIndex = 0;
                } else if (flag.equals("-r")) {
                    loadHistory(file);
                } else if (flag.equals("-w")) {
                    writeHistory(file, false);
                } else if (flag.equals("-a")) {
                    writeHistory(file, true);
                }
            } else {
                int limit = history.size();
                if (parts.length > 1) {
                    try { limit = Integer.parseInt(parts[1]); } catch (Exception e) {}
                }
                int start = Math.max(0, history.size() - limit);
                for (int i = start; i < history.size(); i++) {
                    outStream.println(String.format("%5d  %s", i + 1, history.get(i)));
                }
            }
        } else if (command.equals("declare")) {
            for (int i = 1; i < parts.length; i++) {
                if (parts[i].equals("-p")) {
                    i++;
                    if (i < parts.length) {
                        String varName = parts[i];
                        if (variables.containsKey(varName)) {
                            outStream.println("declare -- " + varName + "=\"" + variables.get(varName) + "\"");
                        } else {
                            outStream.println("declare: " + varName + ": not found");
                        }
                    }
                } else if (parts[i].contains("=")) {
                    String[] split = parts[i].split("=", 2);
                    String varName = split[0];
                    String value = split[1];
                    if (varName.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
                        variables.put(varName, value);
                    } else {
                        outStream.println("declare: `" + parts[i] + "': not a valid identifier");
                    }
                }
            }
        }
        outStream.flush();
        errStream.flush();
    }

    private static List<String> parseLine(String line) {
        List<String> tokens = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean escapeNext = false;
        boolean inToken = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);

            if (escapeNext) {
                if (inDouble) {
                    if (c == '"' || c == '\\' || c == '$' || c == '`' || c == '\n') {
                        sb.append(c);
                    } else {
                        sb.append('\\').append(c);
                    }
                } else {
                    sb.append(c);
                }
                escapeNext = false;
                inToken = true;
                continue;
            }

            if (c == '$' && !inSingle) {
                if (i + 1 < line.length() && line.charAt(i + 1) == '{') {
                    int endIdx = line.indexOf('}', i + 2);
                    if (endIdx != -1) {
                        String varName = line.substring(i + 2, endIdx);
                        String val = variables.getOrDefault(varName, "");
                        sb.append(val);
                        if (!val.isEmpty() || inDouble) inToken = true;
                        i = endIdx;
                    } else {
                        sb.append(c);
                        inToken = true;
                    }
                } else {
                    int endIdx = i + 1;
                    while (endIdx < line.length() && 
                           String.valueOf(line.charAt(endIdx)).matches("[a-zA-Z0-9_]")) {
                        endIdx++;
                    }
                    if (endIdx > i + 1) {
                        String varName = line.substring(i + 1, endIdx);
                        String val = variables.getOrDefault(varName, "");
                        sb.append(val);
                        if (!val.isEmpty() || inDouble) inToken = true;
                        i = endIdx - 1;
                    } else {
                        sb.append(c);
                        inToken = true;
                    }
                }
            } else if (c == '\\') {
                if (inSingle) {
                    sb.append(c);
                    inToken = true;
                } else {
                    escapeNext = true;
                }
            } else if (c == '\'') {
                if (inDouble) {
                    sb.append(c);
                } else {
                    inSingle = !inSingle;
                }
                inToken = true;
            } else if (c == '"') {
                if (inSingle) {
                    sb.append(c);
                } else {
                    inDouble = !inDouble;
                }
                inToken = true;
            } else if (c == ' ' || c == '\t') {
                if (inSingle || inDouble) {
                    sb.append(c);
                    inToken = true;
                } else {
                    if (inToken) {
                        tokens.add(sb.toString());
                        sb.setLength(0);
                        inToken = false;
                    }
                }
            } else {
                sb.append(c);
                inToken = true;
            }
        }

        if (inToken) {
            tokens.add(sb.toString());
        }

        return tokens;
    }

    private static String findInPath(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
        String[] dirs = pathEnv.split(File.pathSeparator);
        for (String dir : dirs) {
            File file = new File(dir, command);
            if (file.isFile() && file.canExecute()) {
                return file.getAbsolutePath();
            }
        }
        return null;
    }
}
