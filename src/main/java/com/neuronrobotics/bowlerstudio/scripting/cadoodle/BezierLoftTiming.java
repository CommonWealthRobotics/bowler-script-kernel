package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.neuronrobotics.sdk.common.TickToc;

import eu.mihosoft.vrl.v3d.loft.LoftTiming;

/** A per-operation TickToc capture; UI timing cannot clear or drain these records. */
final class BezierLoftTiming implements AutoCloseable {
	/** Scopes at or below this duration are omitted so the report only shows meaningful work. */
	private static final long MINIMUM_REPORTED_MILLIS = 1;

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
			System.out.println("[BEZIER_PROFILE] START run=" + run + " operation=" + operation);
			List<int[]> pairs = new ArrayList<>();
			List<Integer> stack = new ArrayList<>();
			for (int i = 0; i < events.size(); i++) {
				if (events.get(i).begin) {
					stack.add(i);
				} else if (!stack.isEmpty()) {
					int begin = stack.remove(stack.size() - 1);
					if (events.get(i).timestamp - events.get(begin).timestamp > MINIMUM_REPORTED_MILLIS)
						pairs.add(new int[]{begin, i});
				}
			}
			boolean[] keep = new boolean[events.size()];
			for (int[] pair : pairs) {
				keep[pair[0]] = true;
				keep[pair[1]] = true;
			}
			TickToc.Pair baseline = new TickToc.Pair(start, "start");
			TickToc.Pair previous = baseline;
			for (int i = 0; i < events.size(); i++) {
				if (!keep[i])
					continue;
				Event event = events.get(i);
				TickToc.Pair pair = new TickToc.Pair(event.timestamp,
						"[BEZIER_PROFILE] run=" + run + " " + (event.begin ? "BEGIN " : "END ") + event.label);
				pair.print(baseline, previous);
				previous = pair;
			}
			System.out.println(
					"[BEZIER_PROFILE] FINISH run=" + run + " operation=" + operation + " scopes=" + pairs.size());
		}
	}
}
