package satcol.util;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Stops work on several threads when it is asked to, or when its caller is interrupted. */
public final class Cancellation {
    private final BooleanSupplier requested;
    private final Thread caller = Thread.currentThread();

    public Cancellation(BooleanSupplier requested) {
        this.requested = requested == null ? () -> false : requested;
    }

    public void check() {
        if (requested.getAsBoolean()
                || caller.isInterrupted()
                || Thread.currentThread().isInterrupted())
            throw new CancellationException("Cancelled");
    }
}
