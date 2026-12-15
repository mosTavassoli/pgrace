package io.github.mostavassoli.pgrace;

/** A race operation that can throw an exception instead of returning normally. */
@FunctionalInterface
public interface ThrowingRunnable {
    /**
     * Runs the operation once.
     * @throws Throwable if the operation does not complete normally
     */
    void run() throws Throwable;
}
