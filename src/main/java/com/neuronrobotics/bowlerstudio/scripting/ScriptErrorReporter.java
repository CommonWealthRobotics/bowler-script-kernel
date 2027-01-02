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
		public final boolean execution;

		private Failure(Optional<CSGDatabaseInstance> database, Optional<File> source, Throwable cause,
				boolean execution) {
			this.database = Objects.requireNonNull(database);
			this.source = Objects.requireNonNull(source);
			this.cause = Objects.requireNonNull(cause);
			this.execution = execution;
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
		publish(new Failure(database, source, cause, false));
	}

	/** Reports only failures caught at a script invocation boundary. */
	public static void reportExecution(CSGDatabaseInstance database, File source, Throwable cause) {
		publish(new Failure(Optional.of(database), Optional.of(source), cause, true));
	}

	private static void publish(Failure failure) {
		for (Consumer<Failure> listener : listeners) {
			try {
				listener.accept(failure);
			} catch (RuntimeException | Error subscriberFailure) {
				Log.error(subscriberFailure);
			}
		}
	}
}
