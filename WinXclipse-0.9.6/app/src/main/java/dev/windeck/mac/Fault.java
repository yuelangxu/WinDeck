package dev.windeck.mac;

/** A guest/input error. No fallback to native execution. */
public final class Fault extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public Fault(String message) { super(message); }
    static void check(boolean ok, String message) { if (!ok) throw new Fault(message); }
}
