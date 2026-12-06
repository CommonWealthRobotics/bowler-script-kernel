package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.neuronrobotics.sdk.common.TickToc;

import eu.mihosoft.vrl.v3d.loft.LoftTiming;

/** A per-operation TickToc capture; UI timing cannot clear or drain these records. */
final class BezierLoftTiming implements AutoCloseable {
	private final String run = UUID.randomUUID().toString();
	private final String operation;
	private final TickToc.Pair start;
	private final List<TickToc.Pair> events = new ArrayList<>();
	private final LoftTiming.Session session;
	private final LoftTiming.Scope scope;
	private boolean closed;

	BezierLoftTiming(String operation, String entry) {
		this.operation = operation;
		start = new TickToc.Pair(System.currentTimeMillis(), "start");
		session = LoftTiming.listen(message -> events
				.add(new TickToc.Pair(System.currentTimeMillis(), "[BEZIER_PROFILE] run=" + run + " " + message)));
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
			TickToc.Pair previous = start;
			for (TickToc.Pair event : events) {
				event.print(start, previous);
				previous = event;
			}
			System.out.println(
					"[BEZIER_PROFILE] FINISH run=" + run + " operation=" + operation + " events=" + events.size());
		}
	}
}
