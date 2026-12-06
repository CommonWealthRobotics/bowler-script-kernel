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
	}

	private static InputStream resource(String name) {
		InputStream input = BezierLoftSavedProjectTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-saved-project/" + name);
		if (input == null)
			throw new IllegalStateException("Missing saved-project fixture: " + name);
		return input;
	}
}
