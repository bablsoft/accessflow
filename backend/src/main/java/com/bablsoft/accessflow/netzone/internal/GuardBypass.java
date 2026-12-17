package com.bablsoft.accessflow.netzone.internal;

import java.util.function.Supplier;

/** Lets the guard read through the services it guards without guarding its own lookups. */
final class GuardBypass {

    private static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> false);

    private GuardBypass() {
    }

    static boolean active() {
        return ACTIVE.get();
    }

    static <T> T call(Supplier<T> lookup) {
        if (ACTIVE.get()) {
            return lookup.get();
        }
        ACTIVE.set(true);
        try {
            return lookup.get();
        } finally {
            ACTIVE.remove();
        }
    }
}
