package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Extrude;
import eu.mihosoft.vrl.v3d.Vector3d;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;

public class BezierLoftTwoHoleProjectTest {
	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	@Test
	public void bothSavedOperationsPreserveSourceContoursAndControls() throws Throwable {
		for (int operationIndex = 0; operationIndex < 2; operationIndex++) {
			Path outputRoot = Files.createDirectories(Paths.get("build", "bezier-two-hole-project"));
			Path directory = Files.createTempDirectory(outputRoot, "replay-");
			Path profiles = directory.resolve("profiles.3mf");
			try (InputStream input = resource("profiles.3mf")) {
				Files.copy(input, profiles);
			}
			List<CSG> incoming = CSG.fromThreeMF(profiles);
			Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
					.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
			BezierLoftOperation operation;
			try (InputStream input = resource("operation-" + operationIndex + ".json");
					InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
				operation = (BezierLoftOperation) gson.fromJson(reader, CaDoodleOperation.class);
			}
			operation.setCaDoodleFile(new CaDoodleFile().setSelf(directory.resolve("project.doodle").toFile()));
			try (InputStream input = resource("curve-" + operationIndex + ".bez")) {
				Files.copy(input, operation.getFile().toPath());
			}
			for (CSG source : incoming) {
				if (source.getName().equals(operation.getObject1())
						|| source.getName().equals(operation.getObject2())) {
					List<Polygon> slice = BezierLoftOperation.slice(source,
							TransformFactory.nrToCSG(source.getName().equals(operation.getObject1())
									? operation.getContact1()
									: operation.getContact2()));
					assertEquals("Frozen contact slice contains one outer loop and one connected hole", 2,
							slice.size());
					int holes = 0;
					for (Polygon contour : slice)
						if (!Extrude.isCCW(contour))
							holes++;
					assertEquals(1, holes);
				}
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
			assertPoint(editor.getStartPoint(), 18.5, 25, 20);
			assertPoint(editor.getControlOne(), 18.5, 25, 45.69533007291153);
			assertPoint(editor.getControlTwo(), 48.00000000004815, 43.30466992708847, 75.999999);
			assertPoint(editor.getEndPoint(), 48.00000000004815, 69, 75.999999);
			assertEquals(0.1, editor.getDisplayThickness(), 0);
			editor.awaitSaves();
			CSG.toThreeMF(result.subList(incoming.size(), result.size()), false,
					directory.resolve("generated-lofts.3mf"));
		}
	}

	private static void assertPoint(Vector3d point, double x, double y, double z) {
		assertEquals(x, point.x, 1e-7);
		assertEquals(y, point.y, 1e-7);
		assertEquals(z, point.z, 1e-7);
	}

	private static InputStream resource(String name) {
		InputStream input = BezierLoftTwoHoleProjectTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-two-hole-project/" + name);
		if (input == null)
			throw new IllegalStateException("Missing saved-project fixture: " + name);
		return input;
	}
}
