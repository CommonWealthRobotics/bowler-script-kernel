package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;

public class BezierLoftHandlePlacementTest {
	@BeforeClass
	public static void toolkit() {
		new javafx.embed.swing.JFXPanel();
	}

	@Test
	public void upwardFacesKeepBothHandlesAboveTheirOwnPlanesAtHalfDistance() throws Throwable {
		for (double height : new double[]{-4, 0, 4}) {
			CSG first = new Cube(2).toCSG();
			CSG second = new Cube(2).toCSG().movex(20).movez(height);
			verify(first, second, new Transform().translateZ(1), new Transform().translate(20, 0, height + 1));
		}
	}

	@Test
	public void rotatedParallelPlanesUseTheirNormalsRatherThanGlobalZ() throws Throwable {
		verify(new Cube(2).toCSG(), new Cube(2).toCSG().movey(20), new Transform().translateX(1).rotY(-90),
				new Transform().translate(1, 20, 0).rotY(-90));
	}

	@Test
	public void opposingAndPerpendicularPlanesUseIndependentNormals() throws Throwable {
		verify(new Cube(2).toCSG(), new Cube(2).toCSG().movez(30), new Transform().translateZ(1),
				new Transform().translateZ(29).rotX(180));
		verify(new Cube(2).toCSG(), new Cube(2).toCSG().movex(20).movez(20), new Transform().translateZ(1),
				new Transform().translate(19, 0, 20).rotY(90));
	}

	@Test
	public void perpendicularNormalsAreIndependentAndNeverFlippedTowardTheOtherEndpoint() {
		Vector3d start = new Vector3d(1, 2, 3), end = new Vector3d(-10, 20, 30);
		double half = end.minus(start).magnitude() / 2;
		BezierLoftHandles handles = BezierLoftHandles.between(start, end,
				new Transform().translate(1e20, 2e20, 3e20).rotY(-90),
				new Transform().translate(-1e20, 2e20, 3e20).rotX(-90));
		assertEquals(0, handles.first.minus(start.plus(new Vector3d(half, 0, 0))).magnitude(), 1e-10);
		assertEquals(0, handles.second.minus(end.plus(new Vector3d(0, -half, 0))).magnitude(), 1e-10);
	}

	private static void verify(CSG first, CSG second, Transform plane1, Transform plane2) throws Throwable {
		BezierLoftOperation operation = new BezierLoftOperation().setFirst("first", TransformFactory.csgToNR(plane1))
				.setSecond("second", TransformFactory.csgToNR(plane2));
		operation.setCaDoodleFile(new CaDoodleFile()
				.setSelf(Files.createTempDirectory("bezier-half-handles-").resolve("project.doodle").toFile()));
		List<CSG> result = operation.process(Arrays.asList(first.setName("first"), second.setName("second")));
		assertEquals(3, result.size());
		assertTrue(result.get(2).getVolume() > 0);
		BezierEditor editor = operation.getBezierEditor().get();
		double halfDistance = editor.getEndPoint().minus(editor.getStartPoint()).magnitude() / 2;
		assertHandle(editor.getStartPoint(), editor.getControlOne(), plane1, halfDistance);
		assertHandle(editor.getEndPoint(), editor.getControlTwo(), plane2, halfDistance);
		editor.awaitSaves();
		BezierEditor reloaded = new BezierEditor(operation.getFile(), 12);
		assertHandle(reloaded.getStartPoint(), reloaded.getControlOne(), plane1, halfDistance);
		assertHandle(reloaded.getEndPoint(), reloaded.getControlTwo(), plane2, halfDistance);
	}

	private static void assertHandle(Vector3d endpoint, Vector3d control, Transform plane, double length) {
		Vector3d normal = new Vector3d(0, 0, 1).transformed(plane).minus(new Vector3d(0, 0, 0).transformed(plane))
				.normalized();
		Vector3d offset = control.minus(endpoint);
		assertEquals(length, offset.magnitude(), 1e-8);
		assertEquals(0, offset.minus(normal.times(length)).magnitude(), 1e-8);
	}
}
