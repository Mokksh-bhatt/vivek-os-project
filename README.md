# Custom Java Shell

A fully-featured, custom Unix-style shell implemented from scratch in Java.

## Features
- **REPL Interface:** Standard Read-Eval-Print Loop with a custom prompt.
- **Builtin Commands:** Native implementations for `cd`, `pwd`, `echo`, `type`, `exit`, `history`, `declare`, and `jobs`.
- **Executable Resolution:** Automatically locates and executes programs defined in the system `$PATH`.
- **Redirection:** Supports standard output (`>`), standard error (`2>`), and appending (`>>`, `2>>`) routing to files.
- **Background Jobs:** Append `&` to run processes asynchronously. Supports `jobs` listing and process reaping.
- **Command Pipelines:** Route standard output from one command into standard input of another (e.g. `cat file.txt | grep "word"`).
- **History Tracking:** In-memory history tracked and persisted securely to `~/.shell_history` using `shutdown` hooks.
- **Parameter Expansion:** Robust support for resolving `$VAR` and `${VAR}` syntax inside arguments.

## Running the Shell
Ensure you have a modern JDK installed (Java 8+).

```bash
# Compile and run
mvn clean package
java -jar target/shell.jar
```
