package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Extrude;
import eu.mihosoft.vrl.v3d.Plane;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;

public class BezierLoftBottomProjectTest {
	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	@Test
	public void capturedBottomFacesProduceSolidAndHole() throws Throwable {
		Path outputRoot = Files.createDirectories(Paths.get("build", "bezier-bottom-project"));
		Path directory = Files.createTempDirectory(outputRoot, "replay-");
		Path profiles = directory.resolve("profiles.3mf");
		try (InputStream input = resource("profiles.3mf")) {
			Files.copy(input, profiles);
		}
		List<CSG> incoming = CSG.fromThreeMF(profiles);
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		BezierLoftOperation operation;
		try (InputStream input = resource("operation.json");
				InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
			operation = (BezierLoftOperation) gson.fromJson(reader, CaDoodleOperation.class);
		}
		operation.setCaDoodleFile(new CaDoodleFile().setSelf(directory.resolve("project.doodle").toFile()));
		assertEquals(2, incoming.size());
		for (CSG source : incoming) {
			Transform plane = TransformFactory.nrToCSG(source.getName().equals(operation.getObject1())
					? operation.getContact1()
					: operation.getContact2());
			List<Polygon> bottom = BezierLoftOperation.slice(source, plane);
			assertProfile(bottom);
			Transform rigid = new Transform().translate(17, -8, 31).rotX(37).rotY(23).rotZ(71);
			List<Polygon> rotated = BezierLoftOperation.slice(source.transformed(rigid),
					new Transform().apply(rigid).apply(plane));
			assertEquivalent(bottom, rotated);
			Transform top = new Transform().translate(new Vector3d(0, 0, 0).transformed(plane).x,
					new Vector3d(0, 0, 0).transformed(plane).y, source.getBounds().getMaxZ());
			List<Polygon> upper = BezierLoftOperation.slice(source, top);
			assertProfile(upper);
			assertEquals(area(bottom), area(upper), 1e-6);
		}
		List<CSG> result = operation.process(incoming);
		assertEquals(incoming.size() + 2, result.size());
		for (int i = 0; i < incoming.size(); i++)
			assertSame(incoming.get(i), result.get(i));
		CSG solid = result.get(incoming.size()), hole = result.get(incoming.size() + 1);
		assertFalse(solid.isHole());
		assertTrue(hole.isHole());
		assertTrue(Double.isFinite(solid.getVolume()) && solid.getVolume() > 100);
		assertTrue(Double.isFinite(hole.getVolume()) && hole.getVolume() > 100);
		assertTrue(solid.getVolume() > hole.getVolume());
		assertEquals(2, operation.getNamesAddedInThisOperation().size());
		BezierEditor editor = operation.getBezierEditor().get();
		assertEquals(12, editor.getSectionCount());
		assertEquals(12, operation.slices().getMM(), 0);
		for (CSG output : result.subList(incoming.size(), result.size()))
			assertTrue(output.getParameters(operation.getDb()).contains(operation.slices().getName()));
		assertTrue(editor.getControlOne().z < editor.getStartPoint().z);
		assertTrue(editor.getControlTwo().z < editor.getEndPoint().z);
		editor.awaitSaves();
		Transform flip = new Transform().translate(8, -3, 12).rotX(180);
		BezierLoftOperation flipped = (BezierLoftOperation) gson
				.fromJson(gson.toJson(operation, CaDoodleOperation.class), CaDoodleOperation.class);
		flipped.setFirst(operation.getObject1(), TransformFactory
				.csgToNR(new Transform().apply(flip).apply(TransformFactory.nrToCSG(operation.getContact1()))));
		flipped.setSecond(operation.getObject2(), TransformFactory
				.csgToNR(new Transform().apply(flip).apply(TransformFactory.nrToCSG(operation.getContact2()))));
		Path flippedDirectory = Files.createDirectory(directory.resolve("flipped"));
		flipped.setCaDoodleFile(new CaDoodleFile().setSelf(flippedDirectory.resolve("project.doodle").toFile()));
		List<CSG> flippedInput = new ArrayList<>();
		for (CSG source : incoming)
			flippedInput.add(source.transformed(flip).setName(source.getName()));
		List<CSG> flippedResult = flipped.process(flippedInput);
		assertEquals(result.size(), flippedResult.size());
		for (int i = incoming.size(); i < result.size(); i++) {
			assertEquals(result.get(i).isHole(), flippedResult.get(i).isHole());
			assertEquals(result.get(i).getVolume(), flippedResult.get(i).getVolume(), result.get(i).getVolume() * 1e-6);
		}
		assertVector(editor.getControlOne().transformed(flip), flipped.getEditor().get().getControlOne());
		assertVector(editor.getControlTwo().transformed(flip), flipped.getEditor().get().getControlTwo());
		flipped.getEditor().get().awaitSaves();
		CSG.toThreeMF(result.subList(incoming.size(), result.size()), false, directory.resolve("generated-lofts.3mf"));
	}

	private static void assertVector(Vector3d expected, Vector3d actual) {
		assertEquals(expected.x, actual.x, 1e-6);
		assertEquals(expected.y, actual.y, 1e-6);
		assertEquals(expected.z, actual.z, 1e-6);
	}

	private static double area(List<Polygon> contours) throws Exception {
		double area = 0;
		for (Polygon polygon : contours) {
			List<Vector3d> points = polygon.getPoints();
			for (int i = 0; i < points.size(); i++) {
				Vector3d a = points.get(i), b = points.get((i + 1) % points.size());
				area += (a.x * b.y - b.x * a.y) / 2;
			}
		}
		return area;
	}

	private static void assertProfile(List<Polygon> contours) throws Exception {
		assertEquals(2, contours.size());
		int solids = 0;
		for (Polygon polygon : contours) {
			if (Extrude.isCCW(polygon))
				solids++;
			for (Vector3d point : polygon.getPoints())
				assertEquals(0, point.z, 0);
		}
		assertEquals(1, solids);
		assertTrue(area(contours) > 10);
	}

	private static void assertEquivalent(List<Polygon> expected, List<Polygon> actual) throws Exception {
		assertProfile(actual);
		assertEquals(area(expected), area(actual), 1e-6);
	}

	@Test
	public void thinContactsChooseNearestBoundaryAndRejectOutsideTolerance() throws Throwable {
		double epsilon = Plane.getEPSILON();
		for (double thickness : new double[]{2, epsilon / 2}) {
			CSG source = new Cube(2, 3, 2).toCSG().transformed(new Transform().scaleZ(thickness / 2));
			for (double sign : new double[]{-1, 1}) {
				for (double rotation : new double[]{0, 180}) {
					Transform contact = new Transform().translateZ(sign * (thickness / 2 + epsilon / 2)).rotX(rotation);
					List<Polygon> contours = BezierLoftOperation.slice(source, contact);
					assertEquals(1, contours.size());
					assertEquals(6, area(contours), 1e-7);
					try {
						BezierLoftOperation.slice(source,
								new Transform().translateZ(sign * (thickness / 2 + 4.6 * epsilon)).rotX(rotation));
						fail("Outside contact must not be snapped to a cap");
					} catch (IllegalArgumentException expected) {
						assertTrue(expected.getMessage().startsWith("Contact plane does not intersect"));
					}
				}
			}
		}
	}

	private static InputStream resource(String name) {
		InputStream input = BezierLoftBottomProjectTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-bottom-project/" + name);
		if (input == null)
			throw new IllegalStateException("Missing saved-project fixture: " + name);
		return input;
	}
}
