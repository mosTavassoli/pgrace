package io.github.mostavassoli.pgrace;

@FunctionalInterface
public interface ThrowingRunnable {
    void run() throws Throwable;
}
