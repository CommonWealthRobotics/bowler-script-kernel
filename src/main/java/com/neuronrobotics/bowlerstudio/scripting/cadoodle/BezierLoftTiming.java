package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.neuronrobotics.sdk.common.Log;
import com.neuronrobotics.sdk.common.TickToc;

import eu.mihosoft.vrl.v3d.loft.LoftTiming;

/** A per-operation TickToc capture; UI timing cannot clear or drain these records. */
final class BezierLoftTiming implements AutoCloseable {
	/** Events closer than this to the previously reported event are omitted so only meaningful gaps show. */
	private static final long MINIMUM_REPORTED_GAP_MILLIS = 100;

	private static final class Event {
		final long timestamp;
		final boolean begin;
		final String label;

		Event(long timestamp, boolean begin, String label) {
			this.timestamp = timestamp;
			this.begin = begin;
			this.label = label;
		}
	}

	private final String run = UUID.randomUUID().toString();
	private final String operation;
	private final long start;
	private final List<Event> events = new ArrayList<>();
	private final LoftTiming.Session session;
	private final LoftTiming.Scope scope;
	private boolean closed;

	BezierLoftTiming(String operation, String entry) {
		this.operation = operation;
		start = System.currentTimeMillis();
		session = LoftTiming.listen(message -> events.add(new Event(System.currentTimeMillis(),
				message.startsWith("BEGIN "), message.replaceFirst("^(BEGIN|END) ", ""))));
		scope = LoftTiming.section(entry + " operation=" + operation);
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		try {
			scope.close();
		} finally {
			session.close();
		}
		synchronized (TickToc.class) {
			Log.debug("[BEZIER_PROFILE] START run=" + run + " operation=" + operation);
			TickToc.Pair baseline = new TickToc.Pair(start, "start");
			TickToc.Pair previous = baseline;
			long lastReported = start;
			int reported = 0;
			for (Event event : events) {
				if (event.timestamp - lastReported <= MINIMUM_REPORTED_GAP_MILLIS)
					continue;
				TickToc.Pair pair = new TickToc.Pair(event.timestamp,
						"[BEZIER_PROFILE] run=" + run + " " + (event.begin ? "BEGIN " : "END ") + event.label);
				pair.print(baseline, previous);
				previous = pair;
				lastReported = event.timestamp;
				reported++;
			}
			Log.debug("[BEZIER_PROFILE] FINISH run=" + run + " operation=" + operation + " events=" + reported);
		}
	}
}
