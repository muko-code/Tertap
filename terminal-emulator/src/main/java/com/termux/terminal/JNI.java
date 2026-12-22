package com.termux.terminal;

/**
 * Native methods for creating and managing pseudoterminal subprocesses. C code is in jni/termux.c.
 */
final class JNI {

    // Phase 1 has no PTY. Negative descriptors must never reach the IO threads.
    public static int createSubprocess(String cmd, String cwd, String[] args, String[] envVars,
                                       int[] processId, int rows, int columns, int cellWidth, int cellHeight) {
        return -1;
    }

    public static void setPtyWindowSize(int fd, int rows, int cols, int cellWidth, int cellHeight) {}
    public static int waitFor(int processId) { return -1; }
    public static void close(int fileDescriptor) {}
}
