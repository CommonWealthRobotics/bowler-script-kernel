package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;
import com.google.gson.*;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import eu.mihosoft.vrl.v3d.*;
import eu.mihosoft.vrl.v3d.loft.BezierLoft;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.BeforeClass;
import org.junit.Ignore;
import org.junit.Test;

public class BezierLoftPruningProjectTest {
	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	@Test
	@Ignore
	public void exactFrozenProjectExtendsNormalHandlesAndPreservesCurvedCommonStations() throws Throwable {
		Path directory = Files
				.createTempDirectory(Files.createDirectories(Paths.get("build", "bezier-pruning-project")), "replay-");
		Path profiles = copy("thumbnail.3mf", directory);
		JsonObject project = json("Doodle-218-Profuse_Skyhopper.doodle");
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		Optional<JsonObject> saved = Optional.empty();
		for (JsonElement element : project.getAsJsonArray("opperations")) {
			JsonObject operation = element.getAsJsonObject();
			if (operation.getAsJsonObject("data").has("name") && "Polished_Submarine_9mYetKjpX1"
					.equals(operation.getAsJsonObject("data").get("name").getAsString()))
				saved = Optional.of(operation);
		}
		assertTrue(saved.isPresent());
		BezierLoftOperation operation = (BezierLoftOperation) gson.fromJson(saved.get(), CaDoodleOperation.class);
		operation.setCaDoodleFile(new CaDoodleFile().setSelf(directory.resolve("project.doodle").toFile()));
		copy("Polished_Submarine_9mYetKjpX1.bez", directory);
		List<CSG> incoming = CSG.fromThreeMF(profiles);
		operation.setHandleExtensionPolicy(BezierLoftOperation.HandleExtensionPolicy.DISABLED);
		try {
			operation.process(incoming);
			fail("Half-length backwards shortcut must be rejected when extension is disabled");
		} catch (IllegalArgumentException expected) {
		}
		JsonObject originalCurve = json("Polished_Submarine_9mYetKjpX1.bez").getAsJsonObject("bezier");
		assertPoint(point(originalCurve, "control one"), operation.getBezierEditor().get().getControlOne());
		assertPoint(point(originalCurve, "control two"), operation.getBezierEditor().get().getControlTwo());
		operation.setHandleExtensionPolicy(
				BezierLoftOperation.HandleExtensionPolicy.EXTEND_OUTWARD_TO_ENDPOINT_DISTANCE);
		List<CSG> result = operation.process(incoming);
		assertEquals(incoming.size() + 2, result.size());
		assertFalse(result.get(incoming.size()).isHole());
		assertTrue(result.get(incoming.size() + 1).isHole());
		for (int i = 0; i < incoming.size(); i++)
			assertSame(incoming.get(i), result.get(i));
		BezierEditor editor = operation.getBezierEditor().get();
		JsonObject curve = json("Polished_Submarine_9mYetKjpX1.bez").getAsJsonObject("bezier");
		Vector3d start = point(curve, "start point"), end = point(curve, "end point");
		assertPoint(start, editor.getStartPoint());
		assertPoint(end, editor.getEndPoint());

		double fittedLength = end.minus(start).magnitude();
		assertPoint(new Vector3d(0, 0, fittedLength), editor.getControlOne().minus(start));
		assertPoint(new Vector3d(0, 0, fittedLength), editor.getControlTwo().minus(end));
		assertEquals(12, editor.getSectionCount());
		Transform firstFrame = TransformFactory.nrToCSG(operation.getContact1());
		Transform secondFrame = TransformFactory.nrToCSG(operation.getContact2());
		List<Polygon> first = BezierLoftOperation.slice(named(incoming, operation.getObject1()), firstFrame);
		List<Polygon> second = BezierLoftOperation.slice(named(incoming, operation.getObject2()), secondFrame);
		Vector3d firstCenter = Sweep.getBounds(first).getCenter(), secondCenter = Sweep.getBounds(second).getCenter();
		List<BezierLoftContours.Pair> pairs = BezierLoftContours.pair(center(first, firstCenter),
				center(second, secondCenter), new Transform().apply(firstFrame).translate(firstCenter),
				new Transform().apply(secondFrame).translate(secondCenter));
		assertEquals(2, pairs.size());
		List<BezierLoft> prepared = new ArrayList<>();
		for (BezierLoftContours.Pair pair : pairs) {
			BezierLoft loft = BezierLoft.prepare(pair.first, pair.second, start, editor.getControlOne(),
					editor.getControlTwo(), end, 12, .1, firstFrame, secondFrame);
			prepared.add(loft);
		}
		CSG independentHole = prepared.get(1).toCSG();
		assertEquals(12, prepared.get(1).getRetainedSectionIndices().get().size());
		BezierLoftCollection.Result reversed = BezierLoftCollection
				.assemble(Arrays.asList(prepared.get(1), prepared.get(0)));
		assertTrue(reversed.indices.size() < 12);
		assertEquals(reversed.indices, prepared.get(1).getRetainedSectionIndices().get());
		assertEquals(reversed.indices, prepared.get(0).getRetainedSectionIndices().get());
		assertTrue(independentHole.getTriangles().length > reversed.meshes.get(0).getTriangles().length);
		BezierLoftCollection.Result common = BezierLoftCollection.assemble(prepared);
		assertEquals(common.indices, reversed.indices);
		assertEquals(common.meshes.get(1).getVolume(), reversed.meshes.get(0).getVolume(), 1e-8);
		assertTrue(common.indices.size() > 2);
		assertTrue(result.get(incoming.size()).getMaxZ() > Math.max(start.z, end.z) + 20);
		assertEquals(common.indices, operation.getRetainedSectionIndices().get());
		for (int i = 0; i < prepared.size(); i++) {
			BezierLoft loft = prepared.get(i);
			BezierLoftContours.Pair pair = pairs.get(i);
			CSG mesh = common.meshes.get(i);
			assertTrue(Double.isFinite(mesh.getVolume()) && mesh.getVolume() > 0);
			assertTrue(Double.isFinite(mesh.getSurfaceArea()) && mesh.getSurfaceArea() > 0);
			assertEquals(12, loft.getSections().size());
			List<Integer> retained = loft.getRetainedSectionIndices().get();
			assertEquals(Integer.valueOf(0), retained.get(0));
			assertEquals(Integer.valueOf(11), retained.get(retained.size() - 1));
			assertEquals(common.indices, retained);
			assertHalfspace(loft.getSections().get(retained.get(1)), loft.getSections().get(0), 1);
			assertHalfspace(loft.getSections().get(retained.get(retained.size() - 2)), loft.getSections().get(11), -1);
			for (Polygon endpoint : Arrays.asList(loft.getSections().get(0), loft.getSections().get(11)))
				for (Vector3d point : endpoint.getPoints()) {
					boolean found = false;
					for (Polygon face : mesh.getPolygons())
						for (Vector3d vertex : face.getPoints())
							if (point.x == vertex.x && point.y == vertex.y && point.z == vertex.z)
								found = true;
					assertTrue("Endpoint vertices must survive without repair", found);
				}
			System.out.println("Frozen pruning hole=" + pair.hole + " retained=" + retained + " triangles="
					+ mesh.getTriangles().length / 3 + " volume=" + mesh.getVolume());
		}
		assertContained(result.get(incoming.size()), result.get(incoming.size() + 1));
		editor.awaitSaves();
		BezierEditor reloaded = new BezierEditor(operation.getFile(), 12);
		assertPoint(editor.getControlOne(), reloaded.getControlOne());
		assertPoint(editor.getControlTwo(), reloaded.getControlTwo());
		BezierLoftCollection.Result replay = BezierLoftCollection.generate(pairs, reloaded, firstFrame, secondFrame);
		assertEquals(common.indices, replay.indices);
		assertEquals(common.meshes.get(0).getVolume(), replay.meshes.get(0).getVolume(), 1e-8);
		editor.setCP1(editor.getControlOne().plus(new Vector3d(0, 0, 1)));
		editor.setCP2(editor.getControlTwo().plus(new Vector3d(0, 0, 1)));
		CSG regeneratedSolid = result.get(incoming.size()).regenerate();
		List<Integer> solidIndices = operation.getRetainedSectionIndices().get();
		CSG regeneratedHole = result.get(incoming.size() + 1).regenerate();
		assertEquals(solidIndices, operation.getRetainedSectionIndices().get());
		assertContained(regeneratedSolid, regeneratedHole);
		for (int i = 0; i < 2; i++) {
			CSG original = result.get(incoming.size() + i), regenerated = i == 0 ? regeneratedSolid : regeneratedHole;
			assertEquals(original.getName(), regenerated.getName());
			assertEquals(original.getUserDefinedName(), regenerated.getUserDefinedName());
			assertEquals(original.getColor(), regenerated.getColor());
			assertEquals(original.isHole(), regenerated.isHole());
		}
		editor.awaitSaves();
		CSG.toThreeMF(result.subList(incoming.size(), result.size()), false, directory.resolve("generated-lofts.3mf"));
	}

	private static void assertHalfspace(Polygon profile, Polygon endpoint, int sign) {
		for (Vector3d point : profile.getPoints())
			assertTrue(sign * point.minus(endpoint.getPoints().get(0)).dot(endpoint.getPlane().getNormal()) > Plane
					.getEPSILON());
	}

	private static void assertContained(CSG solid, CSG hole) throws Throwable {
		assertTrue(solid.getVolume() > hole.getVolume());
		com.neuronrobotics.manifold3d.CSGManifold3d backend = new com.neuronrobotics.manifold3d.CSGManifold3d();
		try {
			CSG intersection = backend.intersection(solid, hole);
			assertEquals("The complete hole follows the same pruned cross-sections", hole.getVolume(),
					intersection.getVolume(), 1e-6);
		} finally {
			backend.close();
		}
	}

	private static CSG named(List<CSG> shapes, String name) {
		for (CSG shape : shapes)
			if (name.equals(shape.getName()))
				return shape;
		throw new AssertionError("Missing source " + name);
	}

	private static List<Polygon> center(List<Polygon> polygons, Vector3d center) throws ColinearPointsException {
		List<Polygon> result = new ArrayList<>();
		for (Polygon polygon : polygons)
			result.add(polygon.transformed(new Transform().translate(center.times(-1))));
		return result;
	}

	private static Vector3d point(JsonObject curve, String key) {
		JsonArray values = curve.getAsJsonArray(key);
		return new Vector3d(values.get(0).getAsDouble(), values.get(1).getAsDouble(), values.get(2).getAsDouble());
	}

	private static void assertPoint(Vector3d expected, Vector3d actual) {
		assertEquals(expected.x, actual.x, 1e-10);
		assertEquals(expected.y, actual.y, 1e-10);
		assertEquals(expected.z, actual.z, 1e-10);
	}

	private static InputStream resource(String name) {
		InputStream input = BezierLoftPruningProjectTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-pruning-project/" + name);
		if (input == null)
			throw new IllegalStateException("Missing frozen fixture " + name);
		return input;
	}

	private static JsonObject json(String name) throws IOException {
		try (Reader reader = new InputStreamReader(resource(name), StandardCharsets.UTF_8)) {
			return new JsonParser().parse(reader).getAsJsonObject();
		}
	}

	private static Path copy(String name, Path directory) throws IOException {
		Path target = directory.resolve(name);
		try (InputStream input = resource(name)) {
			Files.copy(input, target);
		}
		return target;
	}
}
