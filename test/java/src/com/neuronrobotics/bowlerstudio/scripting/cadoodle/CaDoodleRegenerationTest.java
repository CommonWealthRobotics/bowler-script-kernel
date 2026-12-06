package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.neuronrobotics.bowlerstudio.creature.ImagePorviderInterface;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Transform;

public class CaDoodleRegenerationTest {
	private CaDoodleFile file;
	private ImagePorviderInterface previousImageEngine;

	@Before
	public void setup() throws Exception {
		previousImageEngine = CaDoodleFile.getImageEngine();
		CaDoodleFile.setImageEngine((db, state, destination) -> null);
		file = new CaDoodleFile().setSelf(
				Files.createTempDirectory(Files.createDirectories(Paths.get("build", "regeneration-tests")), "project-")
						.resolve("project.doodle").toFile());
	}

	@After
	public void restoreImageEngine() {
		CaDoodleFile.setImageEngine(previousImageEngine);
	}

	@Test
	public void failureWithoutCacheCarriesInputToEveryFollowingOperation() throws Exception {
		Step first = new Step("first"), broken = new Step("broken"), next = new Step("next");
		broken.mode = Mode.THROW;
		file.getOperations().addAll(Arrays.asList(first, broken, next));
		file.setCurrentIndex(3);
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		file.addListener(listener);
		join(file.regenerateFrom(first));
		verify(listener).onUpdate(anyList(), same(broken), same(file));
		verify(listener).onRegenerateDone();
		assertEquals(Arrays.asList("first"), next.incomingNames);
		assertNames(broken, "first");
		assertNames(next, "first", "next");
		assertEquals(3, file.getCurrentIndex());
		assertBindings(first, broken, next);
	}

	@Test
	public void failedReplayReplacesStaleOutputAndRestoresTimelineCursor() throws Exception {
		Step first = append("first"), broken = append("broken"), next = append("next");
		broken.mode = Mode.THROW;
		file.setCurrentIndex(1);
		join(file.regenerateFrom(broken));
		assertNames(broken, "first");
		assertNames(next, "first", "next");
		assertEquals(Arrays.asList("first"), next.incomingNames);
		assertEquals(1, file.getCurrentIndex());
		assertSame(first, file.getCurrentOperation());
		assertEquals(Arrays.asList(first, broken, next), file.getOperations());
		assertBindings(first, broken, next);
	}

	@Test
	public void insertionReplaysFailedDownstreamOperationWithoutItsStaleOutput() throws Exception {
		Step first = append("first"), broken = append("broken"), next = append("next");
		broken.mode = Mode.THROW;
		file.setCurrentIndex(1);
		file.setAccept(() -> OperationResult.INSERT);
		Step inserted = new Step("inserted");
		join(file.addOperation(inserted));
		assertEquals(Arrays.asList(first, inserted, broken, next), file.getOperations());
		assertEquals(2, file.getCurrentIndex());
		assertSame(inserted, file.getCurrentOperation());
		assertNames(broken, "first", "inserted");
		assertNames(next, "first", "inserted", "next");
		assertBindings(first, inserted, broken, next);
	}

	@Test
	public void nullResultAlsoCarriesForwardRatherThanKeepingStaleOutput() throws Exception {
		Step first = append("first"), broken = append("broken"), next = append("next");
		broken.mode = Mode.RETURN_NULL;
		join(file.regenerateFrom(broken));
		assertNames(broken, "first");
		assertNames(next, "first", "next");
		assertBindings(first, broken, next);
	}

	@Test
	public void emptyPreviousStateIsValidAfterDeletingAllGeometry() throws Exception {
		Step first = append("first"), empty = new Step("empty"), next = new Step("next");
		empty.mode = Mode.RETURN_EMPTY;
		file.getOperations().addAll(Arrays.asList(empty, next));
		file.setCurrentIndex(3);
		join(file.regenerateFrom(empty));
		assertNames(empty);
		assertTrue(next.incomingNames.isEmpty());
		assertNames(next, "next");
		assertBindings(first, empty, next);
	}

	@Test
	public void initializationAndAppendAlreadyCarryForwardOnFailure() throws Exception {
		Step first = new Step("first"), broken = new Step("broken"), next = new Step("next");
		broken.mode = Mode.THROW;
		file.getOperations().addAll(Arrays.asList(first, broken, next));
		file.initialize();
		assertNames(broken, "first");
		assertNames(next, "first", "next");
		Step appendedFailure = new Step("appendedFailure");
		appendedFailure.mode = Mode.THROW;
		join(file.addOperation(appendedFailure));
		Step last = append("last");
		assertNames(last, "first", "next", "last");
		assertEquals(5, file.getCurrentIndex());
		assertBindings(first, broken, next, appendedFailure, last);
	}

	@Test
	public void loadedBezierWithInvalidContactKeepsItsInputDuringInitializationAndReplay() throws Exception {
		BezierLoftOperation saved = new BezierLoftOperation().setFirst("first", new TransformNR(0, 0, 100))
				.setSecond("first", new TransformNR());
		file.getOperations().add(saved);
		file = CaDoodleFile.fromJsonString(file.toJson(), null, file.getSelf(), false);
		BezierLoftOperation loaded = (BezierLoftOperation) file.getOperations().get(0);
		assertNull(loaded.getCaDoodleFile());
		Step first = new Step("first"), next = new Step("next");
		file.getOperations().add(0, first);
		file.getOperations().add(next);
		file.initialize();
		assertSame(file, loaded.getCaDoodleFile());
		assertSame(file.getCsgDBinstance(), loaded.getDb());
		assertNames(loaded, "first");
		assertNames(next, "first", "next");
		try {
			loaded.process(file.getStateAtOperation(first));
			fail("The saved contact plane must remain invalid");
		} catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Contact plane does not intersect"));
		}
		loaded.setCaDoodleFile(new CaDoodleFile());
		join(file.regenerateFrom(loaded));
		assertSame(file, loaded.getCaDoodleFile());
		assertSame(file.getCsgDBinstance(), loaded.getDb());
		assertNames(loaded, "first");
		assertNames(next, "first", "next");
		assertFalse(loaded.getEditor().isPresent());
		assertBindings(first, next);
	}

	@Test
	public void realBezierFailureDoesNotPreventLaterValidBezierFromGenerating() throws Exception {
		new javafx.embed.swing.JFXPanel();
		Step first = new Step("first"), second = new Step("second", 30);
		BezierLoftOperation broken = new BezierLoftOperation().setFirst("first", new TransformNR(0, 0, 100))
				.setSecond("second", new TransformNR(0, 0, 30));
		BezierLoftOperation valid = new BezierLoftOperation().setFirst("first", new TransformNR(0, 0, 0.5))
				.setSecond("second", TransformFactory.csgToNR(new Transform().translateZ(29.5).rotX(180)))
				.setSectionCount(3);
		Step next = new Step("next");
		broken.setCaDoodleFile(new CaDoodleFile());
		valid.setCaDoodleFile(new CaDoodleFile());
		file.getOperations().addAll(Arrays.asList(first, second, broken, valid, next));
		file.setCurrentIndex(5);
		join(file.regenerateFrom(first));
		assertNames(broken, "first", "second");
		assertNames(valid, "first", "second", valid.getName());
		assertNames(next, "first", "second", valid.getName(), "next");
		assertSame(file, broken.getCaDoodleFile());
		assertSame(file, valid.getCaDoodleFile());
		assertSame(file.getCsgDBinstance(), valid.getDb());
		assertTrue(valid.getEditor().isPresent());
		assertFalse(broken.getEditor().isPresent());
		assertEquals(5, file.getCurrentIndex());
	}

	@Test
	public void missingPrefixCacheAbortsBeforeCallingOperationsAndRestoresCursor() throws Exception {
		Step first = append("first");
		Step missing = new Step("missing"), target = new Step("target"), later = new Step("later");
		file.getOperations().addAll(Arrays.asList(missing, target, later));
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		file.addListener(listener);
		join(file.regenerateFrom(target));
		assertNull(target.documentDuringProcess);
		assertNull(later.documentDuringProcess);
		assertEquals(1, file.getCurrentIndex());
		assertSame(first, file.getCurrentOperation());
		assertNames(first, "first");
		assertFalse(file.isRegenerating());
		assertFalse(file.isOperationRunning());
		verify(listener).onRegenerateStart(target);
		verify(listener).onRegenerateDone();
		verify(listener).onUpdate(anyList(), same(first), same(file));
		verify(listener, never()).onUpdate(anyList(), same(target), same(file));
	}

	@Test
	public void bezierSetterBindsBaseOperationToDocumentAndSupportsRebinding() {
		BezierLoftOperation operation = new BezierLoftOperation();
		operation.setCaDoodleFile(file);
		assertSame(file, operation.getCaDoodleFile());
		CaDoodleFile other = new CaDoodleFile();
		operation.setCaDoodleFile(other);
		assertSame(other, operation.getCaDoodleFile());
	}

	private Step append(String name) throws Exception {
		Step step = new Step(name);
		join(file.addOperation(step));
		return step;
	}

	private void assertNames(CaDoodleOperation operation, String... expected) {
		assertNotNull(file.getStateAtOperation(operation));
		assertEquals(Arrays.asList(expected), names(file.getStateAtOperation(operation)));
	}

	private void assertBindings(Step... steps) {
		for (Step step : steps) {
			assertSame(file, step.getCaDoodleFile());
			assertSame(file, step.documentDuringProcess);
		}
	}

	private static List<String> names(List<CSG> state) {
		return state.stream().map(CSG::getName).collect(Collectors.toList());
	}

	private static void join(Thread worker) throws Exception {
		worker.join(10000);
		assertFalse("Operation did not finish", worker.isAlive());
	}

	private enum Mode {
		SUCCEED, THROW, RETURN_NULL, RETURN_EMPTY
	}

	private static class Step extends CaDoodleOperation {
		private final String name;
		private final double z;
		private Mode mode = Mode.SUCCEED;
		private List<String> incomingNames = Collections.emptyList();
		private CaDoodleFile documentDuringProcess;

		Step(String name) {
			this(name, 0);
		}

		Step(String name, double z) {
			this.name = name;
			this.z = z;
		}

		@Override
		public String getType() {
			return name;
		}

		@Override
		public List<CSG> process(List<CSG> incoming) {
			documentDuringProcess = getCaDoodleFile();
			incomingNames = names(incoming);
			if (mode == Mode.THROW)
				throw new IllegalArgumentException("forced contact-plane failure");
			if (mode == Mode.RETURN_NULL)
				return null;
			if (mode == Mode.RETURN_EMPTY)
				return new ArrayList<>();
			List<CSG> result = new ArrayList<>(incoming);
			result.add(new Cube(1).toCSG().movez(z).setName(name));
			return result;
		}

		@Override
		public List<String> getNamesAddedInThisOperation() {
			return Collections.singletonList(name);
		}
	}
}
