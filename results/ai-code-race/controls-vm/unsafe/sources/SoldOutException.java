package race.fixture;

public class SoldOutException extends RuntimeException {
    public SoldOutException() { super("Sold out"); }
    public SoldOutException(long itemId) { super("Sold out: " + itemId); }
}
