package com.sassobullo.git4mc;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Coordinates a world restoration with a Git checkout.
 *
 * <p>The previous world has already been captured by the caller. The Git
 * checkout invokes the supplied world restorer with the actual post-checkout
 * snapshot. If that restoration fails, this class makes a best-effort attempt
 * to put the previous world back; {@code SnapshotStore} separately rolls back
 * Git to its exact pre-checkout state. A failure which happens before the
 * callback leaves the world untouched. A rollback failure is suppressed on
 * the original failure so the command still reports the operation which
 * caused the transaction to fail.
 */
final class CheckoutTransaction {
    private CheckoutTransaction() {
    }

    static <T> T run(
            byte[] previousWorld,
            Consumer<byte[]> worldRestorer,
            Function<Consumer<byte[]>, T> gitCheckout
    ) {
        Objects.requireNonNull(previousWorld, "previousWorld");
        Objects.requireNonNull(worldRestorer, "worldRestorer");
        Objects.requireNonNull(gitCheckout, "gitCheckout");
        boolean[] restorationAttempted = {false};
        Consumer<byte[]> restoringWorld = data -> {
            restorationAttempted[0] = true;
            worldRestorer.accept(data);
        };
        try {
            return gitCheckout.apply(restoringWorld);
        } catch (RuntimeException | Error checkoutFailure) {
            if (restorationAttempted[0]) {
                try {
                    worldRestorer.accept(previousWorld);
                } catch (RuntimeException | Error rollbackFailure) {
                    checkoutFailure.addSuppressed(rollbackFailure);
                }
            }
            throw checkoutFailure;
        }
    }
}
