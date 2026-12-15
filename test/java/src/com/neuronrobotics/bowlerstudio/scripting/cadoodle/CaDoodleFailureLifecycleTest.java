package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class CaDoodleFailureLifecycleTest {
	@Test
	public void earlyInitializationFailureNotifiesAndClearsBusyState() throws Exception {
		RuntimeException failure = new RuntimeException("cache unavailable");
		CaDoodleFile file = new CaDoodleFile() {
			@Override
			public File getImageCacheDir() {
				throw failure;
			}
		};
		file.setSelf(new File("build/failure-lifecycle/project.doodle"));
		List<Throwable> failures = observe(file);
		try {
			file.initialize();
			fail("Early setup failure must propagate");
		} catch (RuntimeException expected) {
			assertSame(failure, expected);
		}
		Field initializing = CaDoodleFile.class.getDeclaredField("initializing");
		initializing.setAccessible(true);
		assertFalse(initializing.getBoolean(file));
		assertTrue(failures.contains(failure));
	}

	@Test
	public void appendExceptionAndErrorBothNotifyAndReleaseRunner() throws Exception {
		for (Throwable failure : new Throwable[]{new RuntimeException("operation"), new AssertionError("operation")}) {
			CaDoodleFile file = new CaDoodleFile();
			List<Throwable> failures = observe(file);
			CaDoodleOperation operation = mock(CaDoodleOperation.class);
			when(operation.process(anyList())).thenThrow(failure);
			Thread runner = file.addOperation(operation);
			runner.join(5000);
			assertFalse(runner.isAlive());
			assertFalse(file.isOperationRunning());
			assertTrue(failures.contains(failure));
		}
	}

	@Test
	public void throwingFailureCallbackDoesNotStrandRunner() throws Exception {
		CaDoodleFile file = new CaDoodleFile();
		file.setSaveUpdate(new ICadoodleSaveStatusUpdate() {
			public void renderSplashFrame(int percent, String message) {
			}

			public void onFailure(Throwable failure) {
				throw new IllegalStateException("callback");
			}
		});
		CaDoodleOperation operation = mock(CaDoodleOperation.class);
		when(operation.process(anyList())).thenThrow(new AssertionError("operation"));
		Thread runner = file.addOperation(operation);
		runner.join(5000);
		assertFalse(runner.isAlive());
		assertFalse(file.isOperationRunning());
	}

	@Test
	public void regenerationFailureNotifiesAndReleasesRunner() throws Exception {
		CaDoodleFile file = new CaDoodleFile();
		File directory = java.nio.file.Files.createTempDirectory("cadoodle-failure-").toFile();
		file.setSelf(new File(directory, "project.doodle"));
		List<Throwable> failures = observe(file);
		CaDoodleOperation operation = mock(CaDoodleOperation.class);
		RuntimeException failure = new RuntimeException("regeneration");
		when(operation.process(anyList())).thenThrow(failure);
		file.getOperations().add(operation);
		file.setCurrentIndex(1);
		Thread runner = file.regenerateFrom(operation);
		runner.join(5000);
		assertFalse(runner.isAlive());
		assertFalse(file.isOperationRunning());
		assertFalse(file.isRegenerating());
		assertTrue(failures.contains(failure));
	}

	@Test
	public void deletionFailureNotifiesAndReleasesRunner() throws Exception {
		CaDoodleFile file = new CaDoodleFile();
		List<Throwable> failures = observe(file);
		CaDoodleOperation operation = mock(CaDoodleOperation.class);
		RuntimeException failure = new RuntimeException("prune cleanup");
		doThrow(failure).when(operation).pruneCleanup();
		file.getOperations().add(operation);
		Thread runner = file.deleteOperation(operation);
		runner.join(5000);
		assertFalse(runner.isAlive());
		assertFalse(file.isOperationRunning());
		assertTrue(failures.contains(failure));
	}

	@Test
	public void initializationDoneListenerFailureIsReportedAfterBusyStateClears() throws Exception {
		CaDoodleFile file = new CaDoodleFile();
		List<Throwable> failures = observe(file);
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		RuntimeException failure = new RuntimeException("completion");
		doThrow(failure).when(listener).onInitializationDone();
		file.addListener(listener);
		file.initialize();
		Field initializing = CaDoodleFile.class.getDeclaredField("initializing");
		initializing.setAccessible(true);
		assertFalse(initializing.getBoolean(file));
		assertTrue(failures.contains(failure));
	}

	private List<Throwable> observe(CaDoodleFile file) {
		List<Throwable> failures = new ArrayList<Throwable>();
		file.setSaveUpdate(new ICadoodleSaveStatusUpdate() {
			public void renderSplashFrame(int percent, String message) {
			}

			public void onFailure(Throwable failure) {
				failures.add(failure);
			}
		});
		return failures;
	}
}
