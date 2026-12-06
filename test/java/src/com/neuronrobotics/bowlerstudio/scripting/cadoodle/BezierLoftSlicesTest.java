package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.parametrics.LengthParameter;

public class BezierLoftSlicesTest {
	@BeforeClass
	public static void toolkit() throws Exception {
		BezierLoftOperationTest.toolkit();
	}

	private static CaDoodleFile document() throws Exception {
		return new CaDoodleFile()
				.setSelf(new File(Files.createTempDirectory("bezier-slices-").toFile(), "project.doodle"));
	}

	private static BezierLoftOperation operation(CaDoodleFile file) {
		BezierLoftOperation op = new BezierLoftOperation().setFirst("first", new TransformNR(0, 0, 1))
				.setSecond("second", TransformFactory.csgToNR(new Transform().translateZ(29).rotX(180)));
		op.setCaDoodleFile(file);
		return op;
	}

	private static List<CSG> input() {
		return Arrays.asList(new Cube(2).toCSG().setName("first"), new Cube(2).toCSG().movez(30).setName("second"));
	}

	@Test
	public void editorSynchronizationObservesPublishedDatabaseValue() throws Exception {
		CaDoodleFile file = document();
		AtomicInteger changes = new AtomicInteger();
		BezierSliceParameter parameter = new BezierSliceParameter(file.getCsgDBinstance(),
				"test_CaDoodle_BezierLoft_Slices", 12, count -> {
					assertEquals(count, file.getCsgDBinstance().get("test_CaDoodle_BezierLoft_Slices").getMM(), 0);
					changes.incrementAndGet();
				});
		parameter.setMM(20);
		assertEquals(1, changes.get());
	}

	@Test
	public void editsSynchronizeBeforeListenersAndRegenerateStationsWithoutMovingControls() throws Exception {
		BezierLoftOperation op = operation(document());
		List<CSG> input = input();
		CSG output = op.process(input).get(2);
		LengthParameter slices = op.slices();
		assertEquals(op.getName() + "_CaDoodle_BezierLoft_Slices", slices.getName());
		assertEquals(12, slices.getMM(), 0);
		assertTrue(output.getParameters(op.getDb()).contains(slices.getName()));
		BezierEditor editor = op.getEditor().get();
		Vector3d first = editor.getControlOne(), second = editor.getControlTwo();
		AtomicInteger notifications = new AtomicInteger();
		op.getDb().addParameterListener(slices.getName(), (name, parameter) -> {
			assertEquals((int) parameter.getMM(), editor.getSectionCount());
			output.regenerate();
			notifications.incrementAndGet();
		});
		slices.setMM(7);
		assertEquals(1, notifications.get());
		slices.setMM(7);
		op.setSectionCount(7);
		assertEquals(1, notifications.get());
		assertEquals(7, op.getRetainedSectionIndices().get().size());
		assertEquals(7, editor.getSectionCount());
		assertVector(first, editor.getControlOne());
		assertVector(second, editor.getControlTwo());
		op.setSectionCount(9);
		assertEquals(9, slices.getMM(), 0);
		assertEquals(9, op.getRetainedSectionIndices().get().size());
		op.process(input);
		assertSame(slices, op.slices());
		assertEquals(9, new BezierEditor(op.getFile(), 2).getSectionCount());
	}

	@Test
	public void allSolidAndHoleOutputsShareOneParameter() throws Throwable {
		BezierLoftOperation op = operation(document()).setSectionCount(5);
		com.neuronrobotics.manifold3d.CSGManifold3d backend = new com.neuronrobotics.manifold3d.CSGManifold3d();
		CSG first;
		try {
			first = backend.difference(new Cube(12, 8, 2).toCSG(), new Cube(2, 2, 4).toCSG()).setName("first");
		} finally {
			backend.close();
		}
		List<CSG> result = op.process(Arrays.asList(first, first.movez(30).setName("second")));
		assertEquals(4, result.size());
		assertFalse(result.get(2).isHole());
		assertTrue(result.get(3).isHole());
		LengthParameter slices = op.slices();
		for (CSG output : result.subList(2, result.size())) {
			assertTrue(output.getParameters(op.getDb()).contains(slices.getName()));
			assertSame(slices, op.getDb().get(slices.getName()));
		}
		op.getDb().setParameterNewValue(result.get(3), slices.getName(), 8);
		for (CSG output : result.subList(2, result.size())) {
			output.regenerate();
			assertEquals(8, op.getEditor().get().getSectionCount());
			assertEquals(8, op.getRetainedSectionIndices().get().size());
		}
	}

	@Test
	public void databaseRoundTripWinsOverLegacyBezierAndAbsentKeyMigrates() throws Exception {
		CaDoodleFile file = document();
		BezierLoftOperation op = operation(file);
		BezierEditor legacy = new BezierEditor(op.getFile(), 73);
		legacy.setStart(0, 0, 1);
		legacy.setEnd(0, 0, 29);
		legacy.setCP1(0, 0, 8);
		legacy.setCP2(0, 0, 22);
		legacy.awaitSaves();
		assertEquals(73, op.slices().getMM(), 0);
		assertTrue(op.slices().getOptions().contains("73.0"));
		op.slices().setMM(7);
		op.getDb().saveDatabase();
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		BezierLoftOperation loaded = (BezierLoftOperation) gson.fromJson(gson.toJson(op, CaDoodleOperation.class),
				CaDoodleOperation.class);
		loaded.setCaDoodleFile(new CaDoodleFile().setSelf(file.getSelf()));
		assertEquals(7, loaded.slices().getMM(), 0);
		loaded.process(input());
		assertEquals(7, loaded.getEditor().get().getSectionCount());
		assertEquals(8, loaded.getEditor().get().getControlOne().z, 0);
		assertEquals(22, loaded.getEditor().get().getControlTwo().z, 0);
		assertEquals(7, new BezierEditor(loaded.getFile(), 2).getSectionCount());
	}

	@Test
	public void separateOperationsAndReboundDocumentsDoNotShareParameters() throws Exception {
		CaDoodleFile first = document();
		BezierLoftOperation op = operation(first), other = operation(first);
		LengthParameter old = op.slices();
		assertFalse(old.getName().equals(other.slices().getName()));
		old.setMM(73);
		assertEquals(12, other.slices().getMM(), 0);
		CaDoodleFile second = document();
		new BezierSliceParameter(second.getCsgDBinstance(), old.getName(), 17, value -> {
		});
		op.setCaDoodleFile(second);
		LengthParameter current = op.slices();
		assertNotSame(old, current);
		assertSame(second.getCsgDBinstance(), current.getInstance());
		assertEquals(17, current.getMM(), 0);
		old.setMM(23);
		assertEquals(17, current.getMM(), 0);
		op.setSectionCount(19);
		assertEquals(19, current.getMM(), 0);
		assertEquals(23, old.getMM(), 0);
	}

	@Test
	public void invalidInputsAreRejectedBeforePersistenceAndArbitraryIntegersRemainChoices() throws Exception {
		BezierLoftOperation op = operation(document());
		LengthParameter slices = op.slices();
		for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1, -2, 2.5,
				2.00001, (double) Integer.MAX_VALUE + 1}) {
			try {
				slices.setMM(invalid);
				fail("Accepted " + invalid);
			} catch (IllegalArgumentException expected) {
				assertEquals(12, slices.getMM(), 0);
			}
		}
		for (long invalid : new long[]{1999, 2500, Long.MAX_VALUE}) {
			try {
				slices.setMicrons(invalid);
				fail("Accepted microns " + invalid);
			} catch (IllegalArgumentException expected) {
				assertEquals(12, slices.getMM(), 0);
			}
		}
		op.setSectionCount(2);
		assertEquals(2, slices.getMM(), 0);
		op.setSectionCount(Integer.MAX_VALUE);
		assertEquals(Integer.MAX_VALUE, slices.getMM(), 0);
		assertTrue(slices.getOptions().contains(Double.toString(Integer.MAX_VALUE)));
	}

	@Test
	public void invalidSavedCountsAreRejectedInsteadOfTruncated() throws Exception {
		for (long invalid : new long[]{1999, 2500, ((long) Integer.MAX_VALUE + 1) * 1000}) {
			BezierLoftOperation op = operation(document());
			String key = op.getName() + "_CaDoodle_BezierLoft_Slices";
			LengthParameter raw = new LengthParameter(op.getDb(), key, 12.0, new java.util.ArrayList<Double>());
			raw.setValue(invalid);
			try {
				op.slices();
				fail("Accepted invalid saved count " + invalid);
			} catch (IllegalArgumentException expected) {
				assertSame(raw, op.getDb().get(key));
				assertEquals(Long.valueOf(invalid), raw.getValue());
			}
		}
	}

	private static void assertVector(Vector3d expected, Vector3d actual) {
		assertEquals(expected.x, actual.x, 0);
		assertEquals(expected.y, actual.y, 0);
		assertEquals(expected.z, actual.z, 0);
	}
}
