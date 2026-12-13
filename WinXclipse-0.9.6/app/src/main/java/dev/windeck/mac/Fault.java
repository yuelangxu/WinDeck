package dev.windeck.mac;

/** A guest/input error. No fallback to native execution. */
public final class Fault extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /** Stable categories for worker/limit handling without parsing a localized diagnostic. */
    public enum Reason { GUEST, INTERRUPTED, CANCELLED, CLOCK, STEPS, API_CALLS, OUTPUT, COPIES, ALLOCATIONS, MEMORY, SESSION, EXACT_PRODUCTS, NUMERIC, VOLUME, FORMAT, COMPRESSION }
    public final Reason reason;
    public Fault(String message){this(Reason.GUEST,message);}
    Fault(Reason reason,String message){super(message);this.reason=reason;}
    static void require(boolean ok,Reason reason,String message){if(!ok)throw new Fault(reason,message);}
    static void check(boolean ok, String message) { if (!ok) throw new Fault(message); }
}
