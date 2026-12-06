package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Vector3d;

public class BezierLoftFallbackTest {
	private static BezierLoftOperation operation(File directory, String curve) throws Exception {
		File project = new File(Files.createDirectories(directory.toPath()).toFile(), "project.doodle");
		InputStream operationInput = BezierLoftFallbackTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-saved-project/star-operation.json");
		BezierLoftOperation result;
		try (InputStreamReader reader = new InputStreamReader(operationInput, StandardCharsets.UTF_8)) {
			result = (BezierLoftOperation) new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
					.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create()
					.fromJson(reader, CaDoodleOperation.class);
		}
		result.setCaDoodleFile(new CaDoodleFile().setSelf(project));
		try (InputStream curveInput = BezierLoftFallbackTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-saved-project/" + curve)) {
			Files.copy(curveInput, result.getFile().toPath());
		}
		return result;
	}

	private static List<CSG> input(File directory) throws Throwable {
		File profiles = new File(directory, "profiles.3mf");
		try (InputStream input = BezierLoftFallbackTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-saved-project/star-profiles.3mf")) {
			Files.copy(input, profiles.toPath());
		}
		return CSG.fromThreeMF(profiles.toPath());
	}

	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	@Test
	public void failingConfigurationKeepsTheLoftVisible() throws Throwable {
		File root = Files.createTempDirectory("cadoodle-fallback-").toFile();
		List<CSG> input = input(root);
		BezierLoftOperation operation = operation(new File(root, "good"), "star-curve.bez");
		List<CSG> successful = operation.process(input);
		assertEquals(6, successful.size());

		try (InputStream curveInput = BezierLoftFallbackTest.class
				.getResourceAsStream("/cadoodle/bezier-loft-saved-project/failing-curve.bez")) {
			Files.copy(curveInput, operation.getFile().toPath(),
					java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		}
		operation.reloadSource();
		List<CSG> fallback = operation.process(input);
		assertEquals("A failed configuration must still return a loft", successful.size(), fallback.size());
		for (CSG solid : fallback.subList(4, fallback.size()))
			assertTrue("Fallback loft must contain real geometry", solid.getTriCount() > 0);
	}

	@Test
	public void failingCurveWithoutHistoryFallsBackToDefaultHandles() throws Throwable {
		File directory = Files.createTempDirectory("cadoodle-fallback-cold-").toFile();
		List<CSG> input = input(directory);
		BezierLoftOperation operation = operation(new File(directory, "good"), "failing-curve.bez");
		List<CSG> result = operation.process(input);
		assertEquals("A cold start on a bad curve must still produce the loft", 6, result.size());
		eu.mihosoft.vrl.v3d.Vector3d control1 = operation.getEditor().get().getControlOne();
		eu.mihosoft.vrl.v3d.Vector3d start = operation.getEditor().get().getStartPoint();
		assertTrue("Recovered handles must move away from the degenerate saved position",
				control1.minus(start).magnitude() > 1);
	}

	@Test
	public void uneditedOperationKeepsItsNormalBehaviour() throws Throwable {
		File directory = Files.createTempDirectory("cadoodle-fallback-normal-").toFile();
		List<CSG> input = input(directory);
		BezierLoftOperation operation = operation(new File(directory, "good"), "star-curve.bez");
		assertEquals(6, operation.process(input).size());
	}
}
