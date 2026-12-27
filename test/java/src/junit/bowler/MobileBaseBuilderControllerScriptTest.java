package junit.bowler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;

import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

public class MobileBaseBuilderControllerScriptTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	private static class FixtureBuilder extends MobileBaseBuilder {
		private final File source;
		private final AtomicInteger sourceLookups = new AtomicInteger();

		FixtureBuilder(File source) {
			super(mock(CSGDatabaseInstance.class), "https://example.invalid/project.git", "constructor-mobilbase.xml");
			this.source = source;
		}

		@Override
		protected File controllerScriptSource() throws Exception {
			sourceLookups.incrementAndGet();
			return source;
		}
	}

	private File source(String content) throws IOException {
		File source = temporary.newFile();
		write(source, content);
		return source;
	}

	private static void write(File file, String content) throws IOException {
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
	}

	private static String read(File file) throws IOException {
		return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
	}

	private CaDoodleFile project(File folder, String name, MobileBaseBuilder builder) {
		CaDoodleFile project = new CaDoodleFile().setSelf(new File(folder, "project.doodle"));
		project.getRobots().put(name, builder);
		return project;
	}

	@Test
	public void placesIndependentScriptsBesideProjectUsingRegistryNames() throws Exception {
		File folder = temporary.newFolder();
		FixtureBuilder first = new FixtureBuilder(source("first default"));
		FixtureBuilder second = new FixtureBuilder(source("second default"));
		CaDoodleFile project = project(folder, "Robot One", first);
		project.getRobots().put("Robot-mobilbase.xml", second);

		File firstScript = first.getControllerScript(project);
		File secondScript = second.getControllerScript(project);

		assertEquals(new File(folder, "Robot One-mappingControl.groovy"), firstScript);
		assertEquals(new File(folder, "Robot-mobilbase.xml-mappingControl.groovy"), secondScript);
		assertEquals("first default", read(firstScript));
		assertEquals("second default", read(secondScript));
		assertFalse(new File(folder, "constructor-mappingControl.groovy").exists());
	}

	@Test
	public void leavesStandaloneLauncherUntouchedAndCopiesSeparateMapping() throws Exception {
		File folder = temporary.newFolder();
		File launcher = new File(folder, "robot-launch.groovy");
		write(launcher, "custom standalone launcher");
		FixtureBuilder builder = new FixtureBuilder(source("mapping default"));
		File mapping = builder.getControllerScript(project(folder, "robot", builder));
		assertEquals(new File(folder, "robot-mappingControl.groovy"), mapping);
		assertEquals("mapping default", read(mapping));
		assertEquals("custom standalone launcher", read(launcher));
	}

	@Test
	public void preservesEditsWithoutLookingUpChangedOrUnavailableUpstream() throws Exception {
		File upstream = source("original default");
		FixtureBuilder builder = new FixtureBuilder(upstream);
		CaDoodleFile project = project(temporary.newFolder(), "robot", builder);
		File script = builder.getControllerScript(project);
		write(script, "local edits");
		write(upstream, "updated default");
		assertEquals(script, builder.getControllerScript(project));
		assertEquals("local edits", read(script));
		Files.delete(upstream.toPath());
		assertEquals(script, builder.getControllerScript(project));
		assertEquals("local edits", read(script));
		assertEquals(1, builder.sourceLookups.get());
	}

	@Test
	public void preservesPreexistingEmptyScriptWithoutFetching() throws Exception {
		FixtureBuilder builder = new FixtureBuilder(new File(temporary.getRoot(), "missing-upstream"));
		File folder = temporary.newFolder();
		File existing = new File(folder, "robot-mappingControl.groovy");
		write(existing, "");
		assertEquals(existing, builder.getControllerScript(project(folder, "robot", builder)));
		assertEquals("", read(existing));
		assertEquals(0, builder.sourceLookups.get());
	}

	@Test
	public void resolvesSaveAsAndNewProjectOnEveryCall() throws Exception {
		File upstream = source("original default");
		FixtureBuilder builder = new FixtureBuilder(upstream);
		CaDoodleFile project = project(temporary.newFolder(), "robot", builder);
		File original = builder.getControllerScript(project);
		write(original, "original project edits");
		write(upstream, "new default");
		File relocatedFolder = temporary.newFolder();
		project.setSelf(new File(relocatedFolder, "saved-as.doodle"));
		File relocated = builder.getControllerScript(project);
		assertEquals(new File(relocatedFolder, "robot-mappingControl.groovy"), relocated);
		assertEquals("new default", read(relocated));
		assertEquals("original project edits", read(original));
		File newFolder = temporary.newFolder();
		File newScript = builder.getControllerScript(project(newFolder, "new-robot", builder));
		assertEquals(new File(newFolder, "new-robot-mappingControl.groovy"), newScript);
		assertEquals("new default", read(newScript));
		assertEquals(3, builder.sourceLookups.get());
	}

	@Test
	public void rejectsMissingProjectAndUnregisteredOrAmbiguousBuilder() throws Exception {
		FixtureBuilder builder = new FixtureBuilder(source("default"));
		expectFailure(IllegalArgumentException.class, () -> builder.getControllerScript(null));
		CaDoodleFile project = project(temporary.newFolder(), "other", new FixtureBuilder(source("other")));
		expectFailure(IllegalStateException.class, () -> builder.getControllerScript(project));
		project.getRobots().put("one", builder);
		project.getRobots().put("two", builder);
		expectFailure(IllegalStateException.class, () -> builder.getControllerScript(project));
		assertEquals(0, builder.sourceLookups.get());
	}

	@Test
	public void rejectsMissingProjectLocationAndParentDirectory() throws Exception {
		FixtureBuilder builder = new FixtureBuilder(source("default"));
		CaDoodleFile missingLocation = mock(CaDoodleFile.class);
		HashMap<String, MobileBaseBuilder> robots = new HashMap<>();
		robots.put("robot", builder);
		when(missingLocation.getRobots()).thenReturn(robots);
		when(missingLocation.getSelf()).thenReturn(null);
		expectFailure(IllegalStateException.class, () -> builder.getControllerScript(missingLocation));
		CaDoodleFile missingParent = project(new File(temporary.getRoot(), "missing-parent"), "robot", builder);
		expectFailure(IOException.class, () -> builder.getControllerScript(missingParent));
		assertEquals(0, builder.sourceLookups.get());
	}

	@Test
	public void rejectsNamesThatCouldEscapeProjectDirectory() throws Exception {
		FixtureBuilder builder = new FixtureBuilder(source("default"));
		String[] invalidNames = {null, "", "  ", ".", "..", "../outside", "nested/robot", "nested\\robot", "/absolute",
				"C:\\outside", "bad\0name"};
		File folder = temporary.newFolder();
		for (String name : invalidNames) {
			CaDoodleFile project = project(folder, name, builder);
			expectFailure(IllegalArgumentException.class, () -> builder.getControllerScript(project));
		}
		assertEquals(0, folder.list().length);
		assertEquals(0, builder.sourceLookups.get());
	}

	@Test
	public void rejectsDirectoryAtDestinationWithoutSourceLookup() throws Exception {
		FixtureBuilder builder = new FixtureBuilder(source("default"));
		File folder = temporary.newFolder();
		Files.createDirectory(new File(folder, "robot-mappingControl.groovy").toPath());
		expectFailure(IOException.class, () -> builder.getControllerScript(project(folder, "robot", builder)));
		assertEquals(0, builder.sourceLookups.get());
	}

	@Test
	public void sourceFailureLeavesDestinationMissingAndAllowsRetry() throws Exception {
		File upstream = new File(temporary.getRoot(), "upstream.groovy");
		FixtureBuilder builder = new FixtureBuilder(upstream);
		File folder = temporary.newFolder();
		CaDoodleFile project = project(folder, "robot", builder);
		expectFailure(IOException.class, () -> builder.getControllerScript(project));
		assertFalse(new File(folder, "robot-mappingControl.groovy").exists());
		write(upstream, "available now");
		assertEquals("available now", read(builder.getControllerScript(project)));
	}

	@Test
	public void preservesFileCreatedWhileSourceIsBeingFetched() throws Exception {
		File folder = temporary.newFolder();
		File destination = new File(folder, "robot-mappingControl.groovy");
		FixtureBuilder builder = new FixtureBuilder(source("default")) {
			@Override
			protected File controllerScriptSource() throws Exception {
				write(destination, "another writer's edits");
				return super.controllerScriptSource();
			}
		};
		assertEquals(destination, builder.getControllerScript(project(folder, "robot", builder)));
		assertEquals("another writer's edits", read(destination));
	}

	@Test
	public void simultaneousCallsAcrossInstancesPublishOnceWithoutOverwriting() throws Exception {
		File folder = temporary.newFolder();
		FixtureBuilder first = new FixtureBuilder(source("first default"));
		FixtureBuilder second = new FixtureBuilder(source("second default"));
		CaDoodleFile firstProject = project(folder, "robot", first);
		CaDoodleFile secondProject = project(folder, "robot", second);
		ExecutorService workers = Executors.newFixedThreadPool(8);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<File>> results = new ArrayList<>();
		try {
			for (int i = 0; i < 16; i++) {
				final boolean useFirst = i % 2 == 0;
				results.add(workers.submit(() -> {
					start.await();
					return useFirst
							? first.getControllerScript(firstProject)
							: second.getControllerScript(secondProject);
				}));
			}
			start.countDown();
			File destination = new File(folder, "robot-mappingControl.groovy");
			for (Future<File> result : results) {
				assertEquals(destination, result.get());
			}
			String content = read(destination);
			assertTrue(content.equals("first default") || content.equals("second default"));
			assertEquals(1, first.sourceLookups.get() + second.sourceLookups.get());
			write(destination, "local edits");
			first.getControllerScript(firstProject);
			second.getControllerScript(secondProject);
			assertEquals("local edits", read(destination));
		} finally {
			start.countDown();
			workers.shutdownNow();
		}
	}

	private interface ThrowingAction {
		void run() throws Exception;
	}

	private static void expectFailure(Class<? extends Exception> type, ThrowingAction action) throws Exception {
		try {
			action.run();
			fail("Expected " + type.getSimpleName());
		} catch (Exception exception) {
			assertTrue("Unexpected exception: " + exception, type.isInstance(exception));
			assertTrue("Failure must explain the problem",
					exception.getMessage() != null && !exception.getMessage().isEmpty());
		}
	}
}
