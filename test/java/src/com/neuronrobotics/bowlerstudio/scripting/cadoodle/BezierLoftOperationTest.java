package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Transform;
import javafx.application.Platform;
import javafx.scene.transform.Affine;

public class BezierLoftOperationTest {
	@BeforeClass
	public static void toolkit() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		try {
			new javafx.embed.swing.JFXPanel();
			Platform.runLater(started::countDown);
		} catch (IllegalStateException e) {
			started.countDown();
		}
		assertTrue(started.await(30, TimeUnit.SECONDS));
	}

	private static TransformNR plane(double z) {
		return new TransformNR(0, 0, z);
	}

	private static BezierLoftOperation operation(File project) {
		BezierLoftOperation result = new BezierLoftOperation().setFirst("first", plane(1))
				.setSecond("second", TransformFactory.csgToNR(new Transform().translateZ(29).rotX(180)))
				.setSectionCount(3);
		result.setCaDoodleFile(new CaDoodleFile().setSelf(project));
		return result;
	}

	@Test
	public void freeControlPreviewIsTransientAndCommitSurvivesRegeneration() throws Throwable {
		File directory = Files.createTempDirectory("cadoodle-free-controls-").toFile();
		BezierLoftOperation op = operation(new File(directory, "project.doodle"));
		List<CSG> input = Arrays.asList(new Cube(2).toCSG().setName("first"),
				new Cube(2).toCSG().movez(30).setName("second"));
		op.process(input);
		BezierEditor editor = op.getEditor().get();
		byte[] persisted = Files.readAllBytes(op.getFile().toPath());
		java.nio.file.attribute.FileTime modified = Files.getLastModifiedTime(op.getFile().toPath());
		eu.mihosoft.vrl.v3d.Vector3d original = editor.getControlOne();
		eu.mihosoft.vrl.v3d.Vector3d first = new eu.mihosoft.vrl.v3d.Vector3d(3, -2, 9);
		eu.mihosoft.vrl.v3d.Vector3d second = new eu.mihosoft.vrl.v3d.Vector3d(-2, 3, 21);
		List<Integer> retained = op.getRetainedSectionIndices().get();
		assertEquals(3, op.previewControlPoints(first, second).size());
		assertEquals(0, original.minus(editor.getControlOne()).magnitude(), 0);
		assertArrayEquals(persisted, Files.readAllBytes(op.getFile().toPath()));
		assertEquals(modified, Files.getLastModifiedTime(op.getFile().toPath()));
		assertEquals(retained, op.getRetainedSectionIndices().get());
		op.previewControlPoints(original, editor.getControlTwo());
		assertArrayEquals(persisted, Files.readAllBytes(op.getFile().toPath()));
		op.commitControlPoints(first, second);
		assertEquals(0, first.minus(new BezierEditor(op.getFile(), 3).getControlOne()).magnitude(), 0);
		assertEquals(3, op.process(input).size());
		assertSame(editor, op.getEditor().get());
		assertEquals(0, first.minus(editor.getControlOne()).magnitude(), 0);
		assertEquals(0, second.minus(editor.getControlTwo()).magnitude(), 0);
	}

	@Test
	public void externalControlEditsSurviveExplicitReloadAndRegeneration() throws Throwable {
		File directory = Files.createTempDirectory("cadoodle-external-controls-").toFile();
		BezierLoftOperation op = operation(new File(directory, "project.doodle"));
		List<CSG> input = Arrays.asList(new Cube(2).toCSG().setName("first"),
				new Cube(2).toCSG().movez(30).setName("second"));
		op.process(input);
		BezierEditor original = op.getEditor().get();
		original.awaitSaves();
		JsonObject document = new JsonParser().parse(new String(Files.readAllBytes(op.getFile().toPath()),
				StandardCharsets.UTF_8)).getAsJsonObject();
		Gson gson = new Gson();
		document.getAsJsonObject("bezier").add("control one", gson.toJsonTree(new double[]{3, -2, 9}));
		document.getAsJsonObject("bezier").add("control two", gson.toJsonTree(new double[]{-2, 3, 21}));
		byte[] external = gson.toJson(document).getBytes(StandardCharsets.UTF_8);
		Files.write(op.getFile().toPath(), external);

		op.reloadSource();
		assertArrayEquals(external, Files.readAllBytes(op.getFile().toPath()));
		assertFalse(op.getEditor().isPresent());
		assertFalse(op.getRetainedSectionIndices().isPresent());
		assertEquals(3, op.process(input).size());
		BezierEditor refreshed = op.getEditor().get();
		assertNotSame(original, refreshed);
		refreshed.awaitSaves();
		BezierEditor persisted = new BezierEditor(op.getFile(), 3);
		for (BezierEditor curve : Arrays.asList(refreshed, persisted)) {
			assertEquals(0, new eu.mihosoft.vrl.v3d.Vector3d(3, -2, 9)
					.minus(curve.getControlOne()).magnitude(), 0);
			assertEquals(0, new eu.mihosoft.vrl.v3d.Vector3d(-2, 3, 21)
					.minus(curve.getControlTwo()).magnitude(), 0);
		}
	}

	@Test
	public void addsNamedLoftPersistsHandlesAndReloadsThroughOperationAdapter() throws Throwable {
		File directory = Files.createTempDirectory("cadoodle-loft-").toFile();
		File project = new File(directory, "project.doodle");
		BezierLoftOperation op = operation(project);
		CSG first = new Cube(2).toCSG().setName("first"), second = new Cube(2).toCSG().movez(30).setName("second");
		List<CSG> input = Arrays.asList(first, second);
		List<CSG> result = op.process(input);
		assertEquals(3, result.size());
		assertSame(first, result.get(0));
		assertSame(second, result.get(1));
		assertEquals(op.getName(), result.get(2).getName());
		assertEquals(Arrays.asList(op.getName()), op.getNamesAddedInThisOperation());
		assertEquals(1, result.get(2).getBounds().getMinZ(), 1e-7);
		assertEquals(29, result.get(2).getBounds().getMaxZ(), 1e-7);
		assertTrue(op.getFile().isFile());
		assertEquals(new File(directory, op.getName() + ".bez"), op.getFile());
		BezierEditor editor = op.getBezierEditor().get();
		editor.setCP1(0, 0, 8);
		editor.setCP2(0, 0, 22);
		editor.awaitSaves();
		assertEquals(op.getName(), result.get(2).regenerate().getName());
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		String json = gson.toJson(op, CaDoodleOperation.class);
		BezierLoftOperation loaded = (BezierLoftOperation) gson.fromJson(json, CaDoodleOperation.class);
		loaded.setCaDoodleFile(new CaDoodleFile().setSelf(project));
		assertEquals("first", loaded.getObject1());
		assertEquals("second", loaded.getObject2());
		assertEquals(1, loaded.getContact1().getZ(), 0);
		assertEquals(3, loaded.process(input).size());
		assertEquals(8, loaded.getEditor().get().getControlOne().z, 1e-9);
		assertEquals(22, loaded.getEditor().get().getControlTwo().z, 1e-9);
		loaded.setFirst("first", plane(0));
		input = Arrays.asList(first.movez(-1).setName("first"), second);
		loaded.process(input);
		assertEquals(0, loaded.getEditor().get().getStartPoint().z, 1e-9);
		assertEquals(7, loaded.getEditor().get().getControlOne().z, 1e-9);
		File movedDirectory = Files.createTempDirectory("cadoodle-loft-saveas-").toFile();
		loaded.setCaDoodleFile(new CaDoodleFile().setSelf(new File(movedDirectory, "copy.doodle")));
		BezierEditor original = loaded.getEditor().get();
		loaded.process(input);
		assertNotSame(original, loaded.getEditor().get());
		assertTrue(loaded.getFile().isFile());
		assertEquals(7, loaded.getEditor().get().getControlOne().z, 1e-9);
	}

	@Test
	public void loftUsesPolygonCollectionCentersRatherThanContactPlaneOrigins() throws Throwable {
		File project = new File(Files.createTempDirectory("cadoodle-loft-centers-").toFile(), "project.doodle");
		BezierLoftOperation op = operation(project);
		CSG first = new Cube(2).toCSG().movex(10).movey(20).setName("first");
		CSG second = new Cube(2).toCSG().movex(10).movey(20).movez(30).setName("second");
		CSG result = op.process(Arrays.asList(first, second)).get(2);
		assertEquals(10, op.getEditor().get().getStartPoint().x, 1e-9);
		assertEquals(20, op.getEditor().get().getEndPoint().y, 1e-9);
		assertEquals(10, result.getBounds().getCenterX(), 1e-9);
		assertEquals(20, result.getBounds().getCenterY(), 1e-9);
	}

	@Test
	public void slicesUpperLowerThinFacesAndManipulatorInWorldSpace() throws Throwable {
		for (double thickness : new double[]{2, 0.00001}) {
			CSG cube = new Cube(2, 3, 2).toCSG().transformed(new Transform().scaleZ(thickness / 2));
			for (double height : new double[]{-thickness / 2, thickness / 2}) {
				List<Polygon> contours = BezierLoftOperation.slice(cube, new Transform().translateZ(height));
				assertEquals(1, contours.size());
				assertEquals(0, contours.get(0).getBounds().getCenterZ(), 0);
				assertEquals(2, contours.get(0).getBounds().getMaxX() - contours.get(0).getBounds().getMinX(), 1e-8);
			}
		}
		CSG moved = new Cube(2).toCSG();
		Affine manipulator = new Affine();
		manipulator.setTz(50);
		moved.setManipulator(manipulator);
		assertEquals(1, BezierLoftOperation.slice(moved, new Transform().translateZ(50)).size());
	}

	private static CSG cutout(CSG solid, double x) throws Throwable {
		com.neuronrobotics.manifold3d.CSGManifold3d backend = new com.neuronrobotics.manifold3d.CSGManifold3d();
		try {
			return backend.difference(solid, new Cube(2, 2, 4).toCSG().movex(x));
		} finally {
			backend.close();
		}
	}

	@Test
	public void cutoutSlicesGenerateTwoHoleLoftsToOneOpposingHole() throws Throwable {
		File project = new File(Files.createTempDirectory("cadoodle-loft-holes-").toFile(), "project.doodle");
		BezierLoftOperation op = operation(project);
		CSG first = cutout(cutout(new Cube(12, 8, 2).toCSG(), -3), 3).setName("first");
		CSG second = cutout(new Cube(12, 8, 2).toCSG(), 0).movez(30).setName("second");
		List<CSG> result = op.process(Arrays.asList(first, second));
		assertEquals(5, result.size());
		BezierEditor curve = op.getEditor().get();
		byte[] saved = Files.readAllBytes(op.getFile().toPath());
		List<CSG> preview = op.previewControlPoints(curve.getControlOne().plus(new eu.mihosoft.vrl.v3d.Vector3d(2, 1, 0)),
				curve.getControlTwo().plus(new eu.mihosoft.vrl.v3d.Vector3d(-1, 2, 0)));
		assertEquals(9, preview.size());
		assertEquals(6, preview.stream().filter(CSG::isHole).count());
		assertArrayEquals(saved, Files.readAllBytes(op.getFile().toPath()));

		assertFalse(result.get(2).isHole());
		assertTrue(result.get(3).isHole());
		assertTrue(result.get(4).isHole());
		double firstHoleX = BezierLoftOperation.slice(result.get(3), new Transform().translateZ(1)).get(0).getBounds()
				.getCenterX();
		double secondHoleX = BezierLoftOperation.slice(result.get(4), new Transform().translateZ(1)).get(0).getBounds()
				.getCenterX();
		assertEquals(3, Math.abs(firstHoleX), 1e-6);
		assertEquals(-firstHoleX, secondHoleX, 1e-6);
		for (CSG hole : result.subList(3, 5))
			assertEquals(0,
					BezierLoftOperation.slice(hole, new Transform().translateZ(29)).get(0).getBounds().getCenterX(),
					1e-6);
	}

	@Test
	public void missingOpposingHoleProducesSameSizeHoleAtProportionalPosition() throws Throwable {
		File project = new File(Files.createTempDirectory("cadoodle-loft-unmatched-").toFile(), "project.doodle");
		BezierLoftOperation op = operation(project);
		CSG first = cutout(new Cube(12, 8, 2).toCSG(), 3).setName("first");
		CSG second = new Cube(24, 16, 2).toCSG().movez(30).setName("second");
		List<CSG> result = op.process(Arrays.asList(first, second));
		assertEquals(4, result.size());
		CSG hole = result.get(3);
		assertTrue(hole.isHole());
		Polygon ending = BezierLoftOperation.slice(hole, new Transform().translateZ(29)).get(0);
		assertEquals(6, ending.getBounds().getCenterX(), 1e-6);
		assertEquals(2, ending.getBounds().getMaxX() - ending.getBounds().getMinX(), 1e-6);
	}

	@Test
	public void missingObjectAndNonIntersectingPlaneFailRatherThanReturningSubstituteGeometry() throws Throwable {
		BezierLoftOperation op = operation(new File("missing.doodle"));
		try {
			op.process(Arrays.asList(new Cube(2).toCSG().setName("first")));
			fail("Missing second object must fail");
		} catch (IllegalArgumentException expected) {
			assertFalse(op.getEditor().isPresent());
		}
		try {
			BezierLoftOperation.slice(new Cube(2).toCSG(), new Transform().translateZ(100));
			fail("Non-intersecting plane must fail");
		} catch (IllegalArgumentException expected) {
			assertFalse(op.getEditor().isPresent());
		}
	}
}
