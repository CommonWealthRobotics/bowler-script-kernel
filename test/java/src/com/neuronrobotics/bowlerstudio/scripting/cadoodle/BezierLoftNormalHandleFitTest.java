package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import eu.mihosoft.vrl.v3d.*;
import java.nio.file.*;
import java.util.*;
import org.junit.BeforeClass;
import org.junit.Test;

public class BezierLoftNormalHandleFitTest {
	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	private static BezierEditor curve(Vector3d end, Vector3d first, Vector3d second) throws Exception {
		Path directory = Files.createTempDirectory(Files.createDirectories(Paths.get("build", "normal-handle-fit")),
				"case-");
		BezierEditor editor = new BezierEditor(directory.resolve("curve.bez").toFile(), 12);
		editor.setStart(new Vector3d(0, 0, 0));
		editor.setEnd(end);
		editor.setCP1(first);
		editor.setCP2(second);
		editor.awaitSaves();
		return editor;
	}

	private static List<BezierLoftContours.Pair> pairs(double radius) throws Throwable {
		Polygon square = Polygon.fromPoints(Arrays.asList(new Vector3d(-radius, -radius, 0),
				new Vector3d(radius, -radius, 0), new Vector3d(radius, radius, 0), new Vector3d(-radius, radius, 0)));
		return Arrays.asList(new BezierLoftContours.Pair(square, square, false));
	}

	private static void unchanged(Vector3d expected, Vector3d actual) {
		assertEquals(0, expected.minus(actual).magnitude(), 0);
	}

	@Test
	public void validFacingAndArchedControlsAreNeverExtended() throws Throwable {
		for (boolean facing : new boolean[]{true, false}) {
			Vector3d end = facing ? new Vector3d(0, 0, 20) : new Vector3d(20, 0, 0);
			Vector3d cp1 = new Vector3d(0, 0, 10), cp2 = facing ? new Vector3d(0, 0, 10) : new Vector3d(20, 0, 10);
			BezierEditor editor = curve(end, cp1, cp2);
			BezierLoftCollection.Result result = BezierLoftNormalHandleFit.generate(pairs(1), editor, new Transform(),
					facing ? new Transform().rotX(180) : new Transform(), true);
			assertTrue(result.meshes.get(0).getVolume() > 0);
			unchanged(cp1, editor.getControlOne());
			unchanged(cp2, editor.getControlTwo());
		}
	}

	@Test
	public void validCustomNormalLengthsRemainExactlyUnchanged() throws Throwable {
		Vector3d first = new Vector3d(0, 0, 12), second = new Vector3d(20, 0, 15);
		BezierEditor editor = curve(new Vector3d(20, 0, 0), first, second);
		BezierLoftNormalHandleFit.generate(pairs(1), editor, new Transform(), new Transform(), true);
		unchanged(first, editor.getControlOne());
		unchanged(second, editor.getControlTwo());
	}

	@Test
	public void disabledAndOffNormalAndFailedCandidateLeaveControlsUntouched() throws Throwable {
		for (int kind = 0; kind < 5; kind++) {
			Vector3d end = new Vector3d(20, 0, -5),
					cp1 = new Vector3d(kind == 1 ? 1 : 0, 0, kind == 3 ? -10 : kind == 4 ? 40 : 10),
					cp2 = new Vector3d(20, 0, kind == 4 ? 35 : 5);
			BezierEditor editor = curve(end, cp1, cp2);
			try {
				BezierLoftNormalHandleFit.generate(pairs(100), editor, new Transform(), new Transform(), kind != 0);
				fail("Invalid loft must reject rather than change controls");
			} catch (IllegalArgumentException expected) {
			}
			unchanged(cp1, editor.getControlOne());
			unchanged(cp2, editor.getControlTwo());
			editor.awaitSaves();
		}
	}

	@Test
	public void inwardStraightControlsCannotOverrideSelectedNormals() throws Throwable {
		Vector3d first = new Vector3d(0, 0, -10), second = new Vector3d(0, 0, -10);
		BezierEditor editor = curve(new Vector3d(0, 0, -20), first, second);
		assertTrue(BezierLoftCollection.generate(pairs(1), editor, new Transform(), new Transform().rotX(180)).meshes
				.get(0).getVolume() > 0);
		try {
			BezierLoftNormalHandleFit.generate(pairs(1), editor, new Transform(), new Transform().rotX(180), true);
			fail("Selected normals, not just tangent-oriented mesh planes, define outward");
		} catch (IllegalArgumentException expected) {
		}
		unchanged(first, editor.getControlOne());
		unchanged(second, editor.getControlTwo());
	}

	@Test
	public void operationPolicyCanExplicitlyDisableExtension() {
		BezierLoftOperation op = new BezierLoftOperation()
				.setHandleExtensionPolicy(BezierLoftOperation.HandleExtensionPolicy.DISABLED);
		assertEquals(BezierLoftOperation.HandleExtensionPolicy.DISABLED, op.getHandleExtensionPolicy());
	}

	@Test
	public void extensionPolicySurvivesReloadAndDefaultsForExistingOperations() {
		com.google.gson.Gson gson = new com.google.gson.GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		BezierLoftOperation disabled = new BezierLoftOperation()
				.setHandleExtensionPolicy(BezierLoftOperation.HandleExtensionPolicy.DISABLED);
		BezierLoftOperation loaded = (BezierLoftOperation) gson.fromJson(gson.toJson(disabled, CaDoodleOperation.class),
				CaDoodleOperation.class);
		assertEquals(BezierLoftOperation.HandleExtensionPolicy.DISABLED, loaded.getHandleExtensionPolicy());
		BezierLoftOperation existing = (BezierLoftOperation) gson.fromJson("{\"type\":\"BezierLoft\",\"data\":{}}",
				CaDoodleOperation.class);
		assertEquals(BezierLoftOperation.HandleExtensionPolicy.EXTEND_OUTWARD_TO_ENDPOINT_DISTANCE,
				existing.getHandleExtensionPolicy());
	}
}
