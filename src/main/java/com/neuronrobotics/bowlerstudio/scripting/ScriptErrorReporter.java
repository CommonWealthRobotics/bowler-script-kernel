package com.neuronrobotics.bowlerstudio.scripting;

import java.io.File;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.neuronrobotics.sdk.common.Log;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

/** Typed script failures; subscribers do not replace existing logging or exception propagation. */
public final class ScriptErrorReporter {
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    public static final class Failure {
        public final Optional<CSGDatabaseInstance> database;
        public final Optional<File> source;
        public final Throwable cause;

        private Failure(Optional<CSGDatabaseInstance> database, Optional<File> source, Throwable cause) {
            this.database = Objects.requireNonNull(database);
            this.source = Objects.requireNonNull(source);
            this.cause = Objects.requireNonNull(cause);
        }
    }

    private static final CopyOnWriteArrayList<Consumer<Failure>> listeners = new CopyOnWriteArrayList<>();

    private ScriptErrorReporter() {
    }

    public static Subscription subscribe(Consumer<Failure> listener) {
        Objects.requireNonNull(listener);
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    public static void report(Optional<CSGDatabaseInstance> database, Optional<File> source, Throwable cause) {
        Failure failure = new Failure(database, source, cause);
        for (Consumer<Failure> listener : listeners) {
            try {
                listener.accept(failure);
            } catch (RuntimeException subscriberFailure) {
                Log.error(subscriberFailure);
            }
        }
    }
}
