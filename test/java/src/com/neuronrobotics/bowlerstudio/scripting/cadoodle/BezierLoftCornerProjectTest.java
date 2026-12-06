package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import eu.mihosoft.vrl.v3d.Bounds;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Transform;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import org.junit.BeforeClass;
import org.junit.Test;

public class BezierLoftCornerProjectTest {
	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	@Test
	public void savedSmallCornerToRingProducesSolidAndHole() throws Throwable {
		Path directory = Files.createTempDirectory(Files.createDirectories(Paths.get("build", "bezier-corner-project")),
				"replay-");
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		BezierLoftOperation operation;
		try (InputStream input = resource("operation.json");
				InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
			operation = (BezierLoftOperation) gson.fromJson(reader, CaDoodleOperation.class);
		}
		for (String name : new String[]{"profiles.3mf", operation.getName() + ".bez"}) {
			try (InputStream input = resource(name)) {
				Files.copy(input, directory.resolve(name));
			}
		}
		operation.setCaDoodleFile(new CaDoodleFile().setSelf(directory.resolve("project.doodle").toFile()));
		List<CSG> incoming = CSG.fromThreeMF(directory.resolve("profiles.3mf"));
		assertEquals(2, incoming.size());
		for (CSG source : incoming) {
			boolean first = source.getName().equals(operation.getObject1());
			Transform plane = TransformFactory.nrToCSG(first ? operation.getContact1() : operation.getContact2());
			List<Polygon> face = BezierLoftContactProfiles.extract(source, plane);
			assertEquals(first ? 1 : 2, face.size());
			if (first) {
				Bounds section = Sweep.getBounds(BezierLoftOperation.slice(source, plane));
				Bounds selected = Sweep.getBounds(face);
				assertTrue(section.getMaxX() - section.getMinX() > 4 * (selected.getMaxX() - selected.getMinX()));
				assertTrue(selected.getMaxX() - selected.getMinX() < 10);
				assertEquals(20, selected.getMaxY() - selected.getMinY(), 1e-6);
				assertTrue(selected.getMinX() < 0 && selected.getMaxX() > 0);
				assertTrue(selected.getMinY() < 0 && selected.getMaxY() > 0);
			}
		}
		List<CSG> result = operation.process(incoming);
		assertEquals(4, result.size());
		for (int i = 0; i < incoming.size(); i++)
			assertSame(incoming.get(i), result.get(i));
		assertFalse(result.get(2).isHole());
		assertTrue(result.get(3).isHole());
		for (CSG mesh : result.subList(2, 4)) {
			assertTrue(Double.isFinite(mesh.getVolume()) && mesh.getVolume() > 0);
			assertTrue(Double.isFinite(mesh.getSurfaceArea()) && mesh.getSurfaceArea() > 0);
		}
		operation.getEditor().get().awaitSaves();
		CSG.toThreeMF(result.subList(2, 4), false, directory.resolve("generated-lofts.3mf"));
	}

	private static InputStream resource(String name) {
		InputStream input = BezierLoftCornerProjectTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-corner-project/" + name);
		if (input == null)
			throw new IllegalStateException("Missing saved-project fixture: " + name);
		return input;
	}
}
