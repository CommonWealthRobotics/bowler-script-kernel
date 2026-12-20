package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** Project metadata index and latest-query worker; independent of UI frameworks. */
public final class ProjectSearch implements AutoCloseable {
	private final List<CaDoodleFile> projects = new ArrayList<>();
	private final Map<CaDoodleFile, String> names = new HashMap<>();
	private final Map<CaDoodleFile, LocalDate> dates = new HashMap<>();
	private final Map<CaDoodleFile, Set<String>> extensions = new HashMap<>();
	private final Clock clock;
	private final Set<CaDoodleFile> removed = Collections.newSetFromMap(new ConcurrentHashMap<CaDoodleFile, Boolean>());
	private final Object searchLock = new Object();
	private String searchTerm = "";
	private volatile long searchRevision;
	private volatile boolean closed;
	private boolean started;

	public ProjectSearch(Clock clock) {
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/** Add snapshots before starting, or from the worker's initializer; ignored projects return false. */
	public boolean add(CaDoodleFile project) {
		if (project.isIgnore())
			return false;
		Set<String> types = new HashSet<>();
		try (Stream<Path> files = Files.walk(project.getSelf().toPath().toAbsolutePath().getParent())) {
			files.filter(Files::isRegularFile).forEach(path -> {
				String filename = path.getFileName().toString().toLowerCase(Locale.ROOT);
				int dot = filename.lastIndexOf('.');
				if (dot >= 0)
					types.add(filename.substring(dot + 1));
			});
		} catch (IOException | java.io.UncheckedIOException e) {
			com.neuronrobotics.sdk.common.Log.error(e);
		}
		projects.add(project);
		names.put(project, project.getMyProjectName().toLowerCase(Locale.ROOT));
		dates.put(project, Instant.ofEpochMilli(project.getTimeCreated()).atZone(clock.getZone()).toLocalDate());
		extensions.put(project, types);
		return true;
	}

	/** Synchronous search; call after indexing, without concurrent additions. */
	public List<CaDoodleFile> search(String query, BooleanSupplier superseded) {
		String term = query.trim().toLowerCase(Locale.ROOT);
		Optional<LocalDate> date = ProjectSearchDate.parse(term, clock);
		String[] words = term.split("\\s+");
		List<CaDoodleFile> result = new ArrayList<>();
		for (CaDoodleFile project : projects) {
			if (superseded.getAsBoolean())
				return Collections.emptyList();
			if (removed.contains(project))
				continue;
			boolean matches = true;
			if (!date.isPresent()) {
				for (String word : words) {
					Set<String> types = pluginExtensions(word);
					if (types.isEmpty()
							? !names.get(project).contains(word)
							: Collections.disjoint(types, extensions.get(project))) {
						matches = false;
						break;
					}
				}
			}
			if (matches)
				result.add(project);
		}
		if (date.isPresent()) {
			LocalDate target = date.get();
			result.sort(
					Comparator.comparingLong(project -> Math.abs(ChronoUnit.DAYS.between(target, dates.get(project)))));
		}
		return result;
	}

	/** Initialize and search on one worker; dispatch guards results again before delivery. */
	public void start(Runnable initialize, Executor dispatcher, Consumer<List<CaDoodleFile>> results) {
		Objects.requireNonNull(initialize, "initialize");
		Objects.requireNonNull(dispatcher, "dispatcher");
		Objects.requireNonNull(results, "results");
		synchronized (searchLock) {
			if (started || closed)
				throw new IllegalStateException("Search has already started or closed");
			started = true;
		}
		Thread worker = new Thread(() -> {
			try {
				if (!closed)
					initialize.run();
				searchLoop(dispatcher, results);
			} finally {
				close();
			}
		}, "project-search");
		worker.setDaemon(true);
		worker.start();
	}

	/** Replace the pending term; valid even while the initial index is loading. */
	public void request(String term) {
		Objects.requireNonNull(term, "term");
		synchronized (searchLock) {
			searchTerm = term;
			searchRevision++;
			searchLock.notifyAll();
		}
	}

	/** Exclude a project and invalidate queued results; does not modify project files. */
	public void remove(CaDoodleFile project) {
		synchronized (searchLock) {
			removed.add(Objects.requireNonNull(project, "project"));
			searchRevision++;
			searchLock.notifyAll();
		}
	}

	public boolean isClosed() {
		return closed;
	}

	@Override
	public void close() {
		synchronized (searchLock) {
			closed = true;
			searchLock.notifyAll();
		}
	}

	private void searchLoop(Executor dispatcher, Consumer<List<CaDoodleFile>> results) {
		long handled = -1;
		while (!closed) {
			final String term;
			final long revision;
			synchronized (searchLock) {
				while (!closed && handled == searchRevision) {
					try {
						searchLock.wait();
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return;
					}
				}
				if (closed)
					return;
				term = searchTerm;
				revision = searchRevision;
			}
			List<CaDoodleFile> matches = search(term, () -> closed || revision != searchRevision);
			handled = revision;
			dispatcher.execute(() -> {
				synchronized (searchLock) {
					if (!closed && revision == searchRevision)
						results.accept(matches);
				}
			});
		}
	}

	private static Set<String> pluginExtensions(String name) {
		switch (name) {
			case "blender" :
				return Collections.singleton("blend");
			case "freecad" :
				return Collections.singleton("fcstd");
			case "openscad" :
				return Collections.singleton("scad");
			case "inkscape" :
			case "svg" :
				return Collections.singleton("svg");
			case "build123d" :
				return Collections.singleton("py");
			case "eclipse" :
				return new HashSet<>(Arrays.asList("groovy", "java"));
			default :
				return Collections.emptySet();
		}
	}
}
