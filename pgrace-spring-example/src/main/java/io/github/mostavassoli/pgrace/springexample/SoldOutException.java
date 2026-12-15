package io.github.mostavassoli.pgrace.springexample;

public final class SoldOutException extends RuntimeException {
    public SoldOutException(int itemId) {
        super("Item " + itemId + " is sold out");
    }
}
