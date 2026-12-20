package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

public class ProjectSearchTest {
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC);

	@Rule
	public TemporaryFolder directory = new TemporaryFolder();

	@Test
	public void ignoredProjectsAreNotIndexed() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile ignored = project("Ignored motor", "2026-12-20");
		CaDoodleFile retained = project("Retained motor", "2026-12-20");
		ignored.setIgnore();
		assertTrue(ignored.isIgnore());

		assertFalse(search.add(ignored));
		assertTrue(search.add(retained));
		assertEquals(Collections.singletonList(retained), search.search("", () -> false));
		assertEquals(Collections.singletonList(retained), search.search("motor", () -> false));
		assertEquals(Collections.singletonList(retained), search.search("today", () -> false));
	}

	@Test
	public void nameSearchMatchesEveryWordIgnoringCaseAndWordOrder() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile match = project("Red Motor Bracket", "2026-12-20");
		search.add(match);
		search.add(project("Red Wheel", "2026-12-20"));
		search.add(project("Blue Motor Bracket", "2026-12-20"));

		assertEquals(Collections.singletonList(match), search.search("  BRACKET\tred  ", () -> false));
		assertTrue(search.search("red missing", () -> false).isEmpty());
	}

	@Test
	public void clearingQueryRestoresSelectedOrderAfterFilteringAndDateRanking() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile first = project("Older project", "2026-12-01");
		CaDoodleFile second = project("Recent project", "2026-12-20");
		search.add(first);
		search.add(second);

		assertEquals(Collections.singletonList(second), search.search("recent", () -> false));
		assertEquals(Arrays.asList(second, first), search.search("2026-12-20", () -> false));
		assertEquals(Arrays.asList(second, first), search.search("", () -> false));
		assertEquals(Arrays.asList(second, first), search.search(" \t\n ", () -> false));
	}

	@Test
	public void pluginSearchUsesNestedRegularFilesAndCaseInsensitiveFinalExtension() throws Exception {
		String[][] cases = {{"BLENDER", "BlEnD"}, {"FreeCAD", "FcStD"}, {"OpenSCAD", "ScAd"}, {"Inkscape", "SvG"},
				{"SVG", "sVg"}, {"Build123d", "Py"}, {"ECLIPSE", "GrOoVy"}};
		for (String[] entry : cases) {
			String plugin = entry[0];
			String extension = entry[1];
			ProjectSearch search = new ProjectSearch(CLOCK);
			CaDoodleFile match = project("Supported design", "2026-12-20");
			asset(match, "assets/nested/model." + extension);
			CaDoodleFile decoy = project(plugin + " name only", "2026-12-20");
			asset(decoy, "model." + extension + ".bak");
			Files.createDirectory(decoy.getSelf().toPath().getParent().resolve("folder." + extension));
			search.add(decoy);
			search.add(match);

			assertEquals(plugin, Collections.singletonList(match), search.search(plugin, () -> false));
		}
	}

	@Test
	public void pluginAndNameFiltersMustBothMatch() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile match = project("Motor Bracket", "2026-12-20");
		asset(match, "model.blend");
		CaDoodleFile otherPluginProject = project("Wheel", "2026-12-20");
		asset(otherPluginProject, "model.blend");
		search.add(otherPluginProject);
		search.add(project("Motor Bracket", "2026-12-20"));
		search.add(match);

		assertEquals(Collections.singletonList(match), search.search("BLENDER motor", () -> false));
		assertEquals(Collections.singletonList(match), search.search("bracket Blender", () -> false));
	}

	@Test
	public void dateSearchRanksAllProjectsByDistanceAndPreservesIndexOrderForTies() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile after = project("Future", "2026-12-21");
		CaDoodleFile far = project("Distant", "2026-12-01");
		CaDoodleFile before = project("Past", "2026-12-19");
		CaDoodleFile exact = project("Present", "2026-12-20");
		search.add(after);
		search.add(far);
		search.add(before);
		search.add(exact);

		assertEquals(Arrays.asList(exact, after, before, far), search.search("2026-12-20", () -> false));
		assertEquals(Arrays.asList(exact, after, before, far), search.search("today", () -> false));
	}

	@Test
	public void invalidDateFallsBackToNameSearch() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile match = project("Archive 2026-02-30 draft", "2026-12-20");
		search.add(project("Unrelated", "2026-02-28"));
		search.add(match);

		assertEquals(Collections.singletonList(match), search.search("2026-02-30", () -> false));
		assertTrue(search.search("2026-13-01", () -> false).isEmpty());
	}

	@Test
	public void cancellationDiscardsPartialResultsAndLeavesIndexUsable() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile first = project("First", "2026-12-20");
		CaDoodleFile second = project("Second", "2026-12-19");
		search.add(first);
		search.add(second);
		AtomicInteger checks = new AtomicInteger();

		assertTrue(search.search("", () -> true).isEmpty());
		assertTrue(search.search("", () -> checks.incrementAndGet() == 2).isEmpty());
		assertEquals(2, checks.get());
		assertTrue(search.search("today", () -> true).isEmpty());
		assertEquals(Arrays.asList(first, second), search.search("", () -> false));
	}

	@Test
	public void searchesUseIndexedMetadataAfterSourceFilesAreDeleted() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile project = project("Motor Bracket", "2026-12-20");
		Path source = asset(project, "model.BLEND");
		search.add(project);
		Files.delete(source);
		Files.delete(project.getSelf().toPath());
		Files.delete(source.getParent());
		assertFalse(Files.exists(source.getParent()));

		assertEquals(Collections.singletonList(project), search.search("blender motor", () -> false));
		assertEquals(Collections.singletonList(project), search.search("bracket", () -> false));
		assertEquals(Collections.singletonList(project), search.search("today", () -> false));
		assertEquals(Collections.singletonList(project), search.search("", () -> false));
	}

	@Test
	public void initializerRunsOnDaemonWorkerBeforeSearch() throws Exception {
		CaDoodleFile project = project("Motor", "2026-12-20");
		try (AsyncSearch async = new AsyncSearch()) {
			async.search.request("motor");
			async.start(() -> async.search.add(project));
			async.awaitInitialization();
			assertNotSame(Thread.currentThread(), async.worker.get());
			assertTrue(async.worker.get().isDaemon());
			assertTrue(async.dispatcher.isEmpty());
			assertTrue(async.results.isEmpty());

			async.release.countDown();
			async.nextCallback().run();
			assertEquals(Collections.singletonList(Collections.singletonList(project)), async.results);
		}
	}

	@Test
	public void onlyLatestRequestBeforeAndDuringInitializationIsDelivered() throws Exception {
		CaDoodleFile first = project("First", "2026-12-20");
		CaDoodleFile latest = project("Latest", "2026-12-20");
		try (AsyncSearch async = new AsyncSearch()) {
			async.search.request("first");
			async.search.request("missing");
			async.start(() -> {
				async.search.add(first);
				async.search.add(latest);
			});
			async.awaitInitialization();
			async.search.request("first");
			async.search.request("latest");
			async.release.countDown();

			async.nextCallback().run();
			assertEquals(Collections.singletonList(Collections.singletonList(latest)), async.results);
		}
	}

	@Test
	public void queuedResultIsRejectedAfterNewQuery() throws Exception {
		CaDoodleFile first = project("First", "2026-12-20");
		CaDoodleFile second = project("Second", "2026-12-20");
		try (AsyncSearch async = new AsyncSearch()) {
			async.search.add(first);
			async.search.add(second);
			async.search.request("first");
			async.start(() -> {
			});
			async.release.countDown();
			Runnable stale = async.nextCallback();

			async.search.request("second");
			stale.run();
			assertTrue(async.results.isEmpty());
			async.nextCallback().run();
			assertEquals(Collections.singletonList(Collections.singletonList(second)), async.results);
		}
	}

	@Test
	public void removeInvalidatesQueuedResultAndPermanentlyExcludesProject() throws Exception {
		CaDoodleFile removed = project("Removed", "2026-12-20");
		CaDoodleFile retained = project("Retained", "2026-12-20");
		try (AsyncSearch async = new AsyncSearch()) {
			async.search.add(removed);
			async.search.add(retained);
			async.search.request("");
			async.start(() -> {
			});
			async.release.countDown();
			Runnable stale = async.nextCallback();

			async.search.remove(removed);
			stale.run();
			assertTrue(async.results.isEmpty());
			async.nextCallback().run();
			assertEquals(Collections.singletonList(Collections.singletonList(retained)), async.results);

			async.search.add(removed);
			assertEquals(Collections.singletonList(retained), async.search.search("", () -> false));
			async.search.request("removed");
			async.nextCallback().run();
			assertEquals(2, async.results.size());
			assertTrue(async.results.get(1).isEmpty());
		}
	}

	@Test
	public void closeRejectsQueuedCallbacks() throws Exception {
		try (AsyncSearch async = new AsyncSearch()) {
			async.search.add(project("Motor", "2026-12-20"));
			async.search.request("");
			async.start(() -> {
			});
			async.release.countDown();
			Runnable queued = async.nextCallback();
			assertFalse(async.search.isClosed());

			async.search.close();
			assertTrue(async.search.isClosed());
			queued.run();
			assertTrue(async.results.isEmpty());
			async.search.close();
			assertTrue(async.search.isClosed());
		}
	}

	@Test
	public void duplicateStartIsRejectedWhileInitializerIsRunning() throws Exception {
		try (AsyncSearch async = new AsyncSearch()) {
			async.start(() -> {
			});
			async.awaitInitialization();
			try {
				async.start(() -> {
				});
				fail("Starting twice must fail");
			} catch (IllegalStateException expected) {
				assertFalse(async.search.isClosed());
			}
		}
	}

	@Test
	public void startAfterCloseIsRejected() {
		ProjectSearch search = new ProjectSearch(CLOCK);
		search.close();
		try {
			search.start(() -> fail("Closed search must not initialize"), Runnable::run,
					results -> fail("Closed search must not deliver results"));
			fail("Starting after close must fail");
		} catch (IllegalStateException expected) {
			assertTrue(search.isClosed());
		} finally {
			search.close();
		}
	}

	@Test
	public void recentAndCreatedOrdersAlsoApplyToFilteredResultsAndLegacyFiles() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile legacyNew = project("Legacy newest", "2026-12-20");
		CaDoodleFile legacyOld = project("Legacy older", "2026-12-10");
		CaDoodleFile recentOld = project("Motor older", "2026-12-01");
		CaDoodleFile recentNew = project("Motor newer", "2026-12-18");
		recentOld.recordOpened(300);
		recentNew.recordOpened(200);
		asset(recentOld, "motor.blend");
		asset(recentNew, "motor.blend");
		List<CaDoodleFile> input = Arrays.asList(legacyOld, recentNew, legacyNew, recentOld);
		for (CaDoodleFile project : input)
			search.add(project);

		assertEquals(ProjectSearch.SortOrder.RECENT, search.getSortOrder());
		List<CaDoodleFile> recent = Arrays.asList(recentOld, recentNew, legacyNew, legacyOld);
		assertEquals(recent, search.search("", () -> false));
		List<CaDoodleFile> initial = new ArrayList<>(input);
		initial.sort(ProjectSearch.comparator(search.getSortOrder()));
		assertEquals(recent, initial);
		assertEquals(Arrays.asList(recentOld, recentNew), search.search("motor blender", () -> false));

		search.setSortOrder(ProjectSearch.SortOrder.CREATED);
		assertEquals(Arrays.asList(legacyNew, recentNew, legacyOld, recentOld), search.search("", () -> false));
		assertEquals(Arrays.asList(recentNew, recentOld), search.search("motor blender", () -> false));
		search.setSortOrder(ProjectSearch.SortOrder.RECENT);
		assertEquals(recent, search.search("", () -> false));
	}

	@Test
	public void dateProximityRemainsPrimaryAndSelectedOrderBreaksTies() throws Exception {
		ProjectSearch search = new ProjectSearch(CLOCK);
		CaDoodleFile before = project("Before", "2026-12-19");
		CaDoodleFile after = project("After", "2026-12-21");
		CaDoodleFile exact = project("Exact", "2026-12-20");
		before.recordOpened(300);
		after.recordOpened(200);
		exact.recordOpened(100);
		search.add(after);
		search.add(before);
		search.add(exact);
		assertEquals(Arrays.asList(exact, before, after), search.search("today", () -> false));
		search.setSortOrder(ProjectSearch.SortOrder.CREATED);
		assertEquals(Arrays.asList(exact, after, before), search.search("today", () -> false));
	}

	@Test
	public void sortChangesRejectQueuedResultsAndKeepTheCurrentQuery() throws Exception {
		CaDoodleFile older = project("Motor older", "2026-12-01");
		CaDoodleFile newer = project("Motor newer", "2026-12-20");
		older.recordOpened(200);
		newer.recordOpened(100);
		try (AsyncSearch async = new AsyncSearch()) {
			async.search.add(older);
			async.search.add(newer);
			async.search.add(project("Unrelated", "2026-12-21"));
			async.search.request("motor");
			async.start(() -> {});
			async.release.countDown();
			Runnable stale = async.nextCallback();
			async.search.setSortOrder(ProjectSearch.SortOrder.CREATED);
			stale.run();
			assertTrue(async.results.isEmpty());
			async.nextCallback().run();
			assertEquals(Collections.singletonList(Arrays.asList(newer, older)), async.results);
			async.search.setSortOrder(ProjectSearch.SortOrder.RECENT);
			async.nextCallback().run();
			assertEquals(Arrays.asList(older, newer), async.results.get(1));
		}
	}

	@Test
	public void latestSortDuringIndexLoadingWins() throws Exception {
		CaDoodleFile older = project("Older", "2026-12-01");
		CaDoodleFile newer = project("Newer", "2026-12-20");
		older.recordOpened(200);
		newer.recordOpened(100);
		try (AsyncSearch async = new AsyncSearch()) {
			async.start(() -> {
				async.search.add(older);
				async.search.add(newer);
			});
			async.awaitInitialization();
			async.search.setSortOrder(ProjectSearch.SortOrder.CREATED);
			async.search.setSortOrder(ProjectSearch.SortOrder.RECENT);
			async.search.setSortOrder(ProjectSearch.SortOrder.CREATED);
			async.release.countDown();
			async.nextCallback().run();
			assertEquals(Collections.singletonList(Arrays.asList(newer, older)), async.results);
		}
	}

	private static class AsyncSearch implements AutoCloseable {
		private final ProjectSearch search = new ProjectSearch(CLOCK);
		private final BlockingQueue<Runnable> dispatcher = new LinkedBlockingQueue<>();
		private final List<List<CaDoodleFile>> results = new ArrayList<>();
		private final CountDownLatch entered = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final AtomicReference<Thread> worker = new AtomicReference<>();

		private void start(Runnable initialize) {
			search.start(() -> {
				worker.set(Thread.currentThread());
				entered.countDown();
				try {
					release.await();
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					return;
				}
				initialize.run();
			}, dispatcher::add, results::add);
		}

		private void awaitInitialization() throws InterruptedException {
			assertTrue("Initializer did not start", entered.await(10, TimeUnit.SECONDS));
		}

		private Runnable nextCallback() throws InterruptedException {
			Runnable callback = dispatcher.poll(10, TimeUnit.SECONDS);
			assertNotNull("Search did not dispatch a result", callback);
			return callback;
		}

		@Override
		public void close() throws InterruptedException {
			search.close();
			release.countDown();
			Thread thread = worker.get();
			if (thread != null) {
				thread.join(TimeUnit.SECONDS.toMillis(10));
				assertFalse("Search worker did not stop", thread.isAlive());
			}
		}
	}

	private CaDoodleFile project(String name, String date) throws Exception {
		Path folder = Files.createTempDirectory(directory.getRoot().toPath(), "project-");
		CaDoodleFile project = new CaDoodleFile();
		project.setSelf(Files.createFile(folder.resolve("project.doodle")).toFile());
		project.setProjectName(name);
		project.setTimeCreated(LocalDate.parse(date).atStartOfDay(CLOCK.getZone()).toInstant().toEpochMilli());
		return project;
	}

	private Path asset(CaDoodleFile project, String relativePath) throws Exception {
		Path path = project.getSelf().toPath().getParent().resolve(relativePath);
		Files.createDirectories(path.getParent());
		return Files.createFile(path);
	}
}
