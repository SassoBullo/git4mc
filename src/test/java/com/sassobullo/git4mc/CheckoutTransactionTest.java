package com.sassobullo.git4mc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckoutTransactionTest {
    private final byte[] previousWorld = {1};
    private final byte[] targetWorld = {2};

    @Test
    void returnsCheckoutResultAfterPostCheckoutWorldIsRestored() {
        List<byte[]> restored = new ArrayList<>();
        String result = CheckoutTransaction.run(previousWorld, restored::add,
                postCheckout -> {
                    postCheckout.accept(targetWorld);
                    return "checked out";
                });

        assertEquals("checked out", result);
        assertEquals(1, restored.size());
        assertSame(targetWorld, restored.get(0));
    }

    @Test
    void restoresPreviousWorldWhenPostCheckoutWorldRestorationFails() {
        List<byte[]> restored = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("target restore failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> CheckoutTransaction.run(previousWorld, data -> {
                    restored.add(data);
                    if (data == targetWorld) {
                        throw failure;
                    }
                }, postCheckout -> {
                    postCheckout.accept(targetWorld);
                    return "unreachable";
                }));

        assertSame(failure, thrown);
        assertEquals(2, restored.size());
        assertSame(targetWorld, restored.get(0));
        assertSame(previousWorld, restored.get(1));
    }

    @Test
    void leavesWorldUntouchedWhenGitCheckoutFailsBeforeCallback() {
        List<byte[]> restored = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("Git failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> CheckoutTransaction.run(previousWorld, restored::add,
                        postCheckout -> {
                            throw failure;
                        }));

        assertSame(failure, thrown);
        assertTrue(restored.isEmpty());
    }

    @Test
    void restoresPreviousWorldWhenGitFailsAfterCallback() {
        List<byte[]> restored = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("Git failed after callback");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> CheckoutTransaction.run(previousWorld, restored::add,
                        postCheckout -> {
                            postCheckout.accept(targetWorld);
                            throw failure;
                        }));

        assertSame(failure, thrown);
        assertEquals(2, restored.size());
        assertSame(targetWorld, restored.get(0));
        assertSame(previousWorld, restored.get(1));
    }

    @Test
    void attachesRollbackFailureToOriginalFailure() {
        IllegalStateException failure = new IllegalStateException("target restore failed");
        IllegalStateException rollbackFailure = new IllegalStateException("rollback failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> CheckoutTransaction.run(previousWorld, data -> {
                    if (data == targetWorld) {
                        throw failure;
                    }
                    throw rollbackFailure;
                }, postCheckout -> {
                    postCheckout.accept(targetWorld);
                    return "unreachable";
                }));

        assertSame(failure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(rollbackFailure, thrown.getSuppressed()[0]);
    }
}
