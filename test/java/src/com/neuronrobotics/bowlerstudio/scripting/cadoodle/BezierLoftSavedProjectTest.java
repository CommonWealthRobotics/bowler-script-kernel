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
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.loft.BezierLoft;

public class BezierLoftSavedProjectTest {
	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	@Test
	public void savedConcaveFaceToTubeProducesBothSolidAndHoleWithoutChangingControls() throws Throwable {
		Path outputRoot = Files.createDirectories(Paths.get("build", "bezier-saved-project"));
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
		try (InputStream input = resource("curve.bez")) {
			Files.copy(input, operation.getFile().toPath());
		}
		List<CSG> result = operation.process(incoming);
		assertEquals(incoming.size() + 2, result.size());
		for (int i = 0; i < incoming.size(); i++)
			assertSame(incoming.get(i), result.get(i));
		CSG solid = result.get(incoming.size()), hole = result.get(incoming.size() + 1);
		assertFalse(solid.isHole());
		assertTrue(hole.isHole());
		assertTrue(Double.isFinite(solid.getVolume()) && solid.getVolume() > 0);
		assertTrue(Double.isFinite(hole.getVolume()) && hole.getVolume() > 0);
		assertTrue(solid.getVolume() > hole.getVolume());
		assertEquals(2, operation.getNamesAddedInThisOperation().size());
		BezierEditor editor = operation.getBezierEditor().get();
		assertEquals(12, editor.getSectionCount());
		assertEquals(18.5, editor.getStartPoint().x, 1e-7);
		assertEquals(19.999998092651367, editor.getStartPoint().z, 1e-7);
		assertEquals(45.695328627434634, editor.getControlOne().z, 1e-7);
		assertEquals(43.30466946521673, editor.getControlTwo().y, 1e-7);
		assertEquals(69, editor.getEndPoint().y, 1e-7);
		editor.awaitSaves();
		CSG.toThreeMF(result.subList(incoming.size(), result.size()), false, directory.resolve("generated-lofts.3mf"));
		Path starDirectory = Files.createTempDirectory(outputRoot, "star-");
		Path starProfiles = starDirectory.resolve("profiles.3mf");
		try (InputStream input = resource("star-profiles.3mf")) {
			Files.copy(input, starProfiles);
		}
		List<CSG> starIncoming = new ArrayList<>(CSG.fromThreeMF(starProfiles).subList(0, 4));
		BezierLoftOperation starOperation;
		try (InputStream input = resource("star-operation.json");
				InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
			starOperation = (BezierLoftOperation) gson.fromJson(reader, CaDoodleOperation.class);
		}
		starOperation.setCaDoodleFile(new CaDoodleFile().setSelf(starDirectory.resolve("project.doodle").toFile()));
		try (InputStream input = resource("star-curve.bez")) {
			Files.copy(input, starOperation.getFile().toPath());
		}
		List<CSG> starResult = starOperation.process(starIncoming);
		starOperation.getBezierEditor().get().awaitSaves();
		CSG.toThreeMF(starResult.subList(4, starResult.size()), false, starDirectory.resolve("generated-lofts.3mf"));
		assertEquals(12, starOperation.getRetainedSectionIndices().get().size());
		BezierLoft outer = expectedOuterLoft(starOperation, starIncoming);
		List<Polygon> local = outer.getLocalSections();
		List<Vector3d> firstRing = local.get(0).getPoints();
		List<Vector3d> lastRing = local.get(local.size() - 1).getPoints();
		assertEquals("Both endpoint rings must retain the template's shared correspondence", firstRing.size(),
				lastRing.size());
		for (int station = 0; station < local.size(); station++) {
			List<Vector3d> ring = local.get(station).getPoints();
			assertEquals("Station " + station + " must retain every paired template vertex", firstRing.size(),
					ring.size());
			double fraction = (double) station / (local.size() - 1);
			for (int vertex = 0; vertex < ring.size(); vertex++) {
				Vector3d expected = firstRing.get(vertex).times(1 - fraction)
						.plus(lastRing.get(vertex).times(fraction));
				assertEquals("Station " + station + " vertex " + vertex + " must follow its template generator", 0,
						expected.minus(ring.get(vertex)).magnitude(), 1e-7);
			}
		}
		CSG starSolid = starResult.get(starIncoming.size());
		java.util.Map<String, Long> indices = new java.util.HashMap<>();
		for (int vertex = 0; vertex < starSolid.getVertCount(); vertex++) {
			String key = java.util.Arrays.toString(new double[]{starSolid.getVertex_X(vertex),
					starSolid.getVertex_Y(vertex), starSolid.getVertex_Z(vertex)});
			indices.put(key, (long) vertex);
		}
		java.util.Set<Long> edges = new java.util.HashSet<>();
		long[] triangles = starSolid.getTriangles();
		for (int triangle = 0; triangle < triangles.length; triangle += 3) {
			for (int corner = 0; corner < 3; corner++) {
				long a = triangles[triangle + corner], b = triangles[triangle + (corner + 1) % 3];
				edges.add((Math.min(a, b) << 32) | Math.max(a, b));
			}
		}
		List<Polygon> world = outer.getSections();
		for (int station = 0; station < world.size() - 1; station++) {
			List<Vector3d> a = world.get(station).getPoints(), b = world.get(station + 1).getPoints();
			for (int vertex = 0; vertex < a.size(); vertex++) {
				Vector3d startPoint = a.get(vertex), endPoint = b.get(vertex);
				Long startIndex = indices
						.get(java.util.Arrays.toString(new double[]{startPoint.x, startPoint.y, startPoint.z}));
				Long endIndex = indices
						.get(java.util.Arrays.toString(new double[]{endPoint.x, endPoint.y, endPoint.z}));
				assertNotNull("Retain the exact first connector vertex", startIndex);
				assertNotNull("Retain the exact second connector vertex", endIndex);
				assertTrue("Bending must preserve template connector " + vertex + " at station " + station,
						edges.contains((Math.min(startIndex, endIndex) << 32) | Math.max(startIndex, endIndex)));
			}
		}
	}

	private static BezierLoft expectedOuterLoft(BezierLoftOperation operation, List<CSG> incoming) throws Throwable {
		CSG first = incoming.stream().filter(shape -> operation.getObject1().equals(shape.getName())).findFirst().get();
		CSG second = incoming.stream().filter(shape -> operation.getObject2().equals(shape.getName())).findFirst()
				.get();
		Transform firstPlane = TransformFactory.nrToCSG(operation.getContact1());
		Transform secondPlane = TransformFactory.nrToCSG(operation.getContact2());
		List<Polygon> firstSlice = BezierLoftContactProfiles.extract(first, firstPlane);
		List<Polygon> secondSlice = BezierLoftContactProfiles.extract(second, secondPlane);
		Vector3d firstCenter = Sweep.getBounds(firstSlice).getCenter();
		Vector3d secondCenter = Sweep.getBounds(secondSlice).getCenter();
		BezierLoftContours.Pair outer = BezierLoftContours
				.pair(centered(firstSlice, firstCenter), centered(secondSlice, secondCenter),
						firstPlane.copy().translate(firstCenter.x, firstCenter.y, firstCenter.z),
						secondPlane.copy().translate(secondCenter.x, secondCenter.y, secondCenter.z))
				.get(0);
		BezierEditor editor = operation.getEditor().get();
		return BezierLoft.prepare(outer.first, outer.second, editor.getStartPoint(), editor.getControlOne(),
				editor.getControlTwo(), editor.getEndPoint(), editor.getSectionCount(), editor.getDisplayThickness(),
				firstPlane, secondPlane);
	}

	private static List<Polygon> centered(List<Polygon> profiles, Vector3d center) throws Exception {
		List<Polygon> result = new ArrayList<>();
		Transform shift = new Transform().translate(-center.x, -center.y, -center.z);
		for (Polygon profile : profiles)
			result.add(profile.transformed(shift));
		return result;
	}

	private static InputStream resource(String name) {
		InputStream input = BezierLoftSavedProjectTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-saved-project/" + name);
		if (input == null)
			throw new IllegalStateException("Missing saved-project fixture: " + name);
		return input;
	}
}
