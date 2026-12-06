package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.loft.BezierLoft;
import java.util.Arrays;
import org.junit.Test;

public class BezierLoftCollectionTest {
	private static BezierLoft prepare(double radius, int count) throws Throwable {
		Polygon square = Polygon.fromPoints(Arrays.asList(new Vector3d(-radius, -radius, 0),
				new Vector3d(radius, -radius, 0), new Vector3d(radius, radius, 0), new Vector3d(-radius, radius, 0)));
		return BezierLoft.prepare(square, square, new Vector3d(0, 0, 0), new Vector3d(0, 0, 20),
				new Vector3d(40, 0, 10), new Vector3d(40, 0, -10), count);
	}

	@Test
	public void rejectsCollectionWhoseLargeContourRequiresBackwardsShortcut() throws Throwable {
		BezierLoft small = prepare(1, 12), large = prepare(19, 12);
		assertTrue(small.toCSG().getVolume() > 0);
		try {
			BezierLoftCollection.assemble(Arrays.asList(small, large));
			fail("A shared collection cannot discard outward endpoint directions");
		} catch (IllegalArgumentException expected) {
			assertFalse(large.getRetainedSectionIndices().isPresent());
		}
	}

	@Test
	public void requiresCommonRequestedStations() throws Throwable {
		try {
			BezierLoftCollection.assemble(Arrays.asList(prepare(1, 5), prepare(2, 6)));
			fail();
		} catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("share requested stations"));
		}
	}
}
