package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Vector3d;

public class BezierLoftContoursTest {
	static Polygon rectangle(double x, double y, double width, double height) throws Exception {
		return Polygon.fromPoints(new Vector3d(x - width / 2, y - height / 2, 0),
				new Vector3d(x + width / 2, y - height / 2, 0), new Vector3d(x + width / 2, y + height / 2, 0),
				new Vector3d(x - width / 2, y + height / 2, 0));
	}

	@Test
	public void twoHolesCanShareOneTargetWithoutDuplicatingMutualPairs() throws Exception {
		Polygon outer = rectangle(0, 0, 20, 20);
		Polygon left = rectangle(-4, 0, 1, 1).flipped(), right = rectangle(4, 0, 1, 1).flipped();
		Polygon target = rectangle(0, 0, 2, 2).flipped();
		List<BezierLoftContours.Pair> pairs = BezierLoftContours.pair(Arrays.asList(outer, left, right),
				Arrays.asList(outer, target));
		assertEquals(3, pairs.size());
		assertFalse(pairs.get(0).hole);
		assertTrue(pairs.get(1).hole);
		assertTrue(pairs.get(2).hole);
		assertSame(target, pairs.get(1).second);
		assertSame(target, pairs.get(2).second);
	}

	@Test
	public void allSolidContoursParticipateInEitherDirection() throws Exception {
		Polygon left = rectangle(-4, 0, 2, 2), right = rectangle(4, 0, 2, 2), target = rectangle(0, 0, 4, 4);
		List<BezierLoftContours.Pair> forward = BezierLoftContours.pair(Arrays.asList(left, right),
				Collections.singletonList(target));
		List<BezierLoftContours.Pair> reverse = BezierLoftContours.pair(Collections.singletonList(target),
				Arrays.asList(left, right));
		assertEquals(2, forward.size());
		assertEquals(2, reverse.size());
		assertSame(target, forward.get(0).second);
		assertSame(target, forward.get(1).second);
		assertSame(target, reverse.get(0).first);
		assertSame(target, reverse.get(1).first);
	}

	@Test
	public void nearestPairingUsesCentersRatherThanInputOrder() throws Exception {
		Polygon left = rectangle(-10, 0, 2, 2), right = rectangle(10, 0, 2, 2);
		List<BezierLoftContours.Pair> pairs = BezierLoftContours.pair(Arrays.asList(left, right),
				Arrays.asList(right, left));
		assertEquals(2, pairs.size());
		assertSame(left, pairs.get(0).second);
		assertSame(right, pairs.get(1).second);
	}

	@Test
	public void nearestPairingUsesWorldCentersAcrossOpposingRotatedPlanes() throws Exception {
		Polygon left = rectangle(-10, 0, 2, 2), right = rectangle(10, 0, 2, 2);
		List<BezierLoftContours.Pair> pairs = BezierLoftContours.pair(Arrays.asList(left, right),
				Arrays.asList(left, right), new eu.mihosoft.vrl.v3d.Transform(),
				new eu.mihosoft.vrl.v3d.Transform().translateZ(20).rotY(180));
		assertEquals(2, pairs.size());
		assertSame(right, pairs.get(0).second);
		assertSame(left, pairs.get(1).second);
	}

	@Test
	public void absentHolesAreCopiedAtProportionalRadialPositionWithoutScaling() throws Exception {
		Polygon first = rectangle(10, 20, 20, 20), second = rectangle(-30, 40, 40, 40);
		Polygon hole = rectangle(15, 25, 2, 3).flipped();
		List<BezierLoftContours.Pair> pairs = BezierLoftContours.pair(Arrays.asList(first, hole),
				Collections.singletonList(second));
		Polygon copied = pairs.get(1).second;
		assertTrue(pairs.get(1).hole);
		assertEquals(-20, copied.getBounds().getCenterX(), 1e-9);
		assertEquals(50, copied.getBounds().getCenterY(), 1e-9);
		assertEquals(2, copied.getBounds().getMaxX() - copied.getBounds().getMinX(), 1e-9);
		assertEquals(3, copied.getBounds().getMaxY() - copied.getBounds().getMinY(), 1e-9);
		List<BezierLoftContours.Pair> reverse = BezierLoftContours.pair(Collections.singletonList(second),
				Arrays.asList(first, hole));
		assertEquals(-20, reverse.get(1).first.getBounds().getCenterX(), 1e-9);
		assertSame(hole, reverse.get(1).second);
	}

	@Test
	public void centeredHoleRemainsCenteredAndNoHolesNeedsNoSyntheticContour() throws Exception {
		Polygon first = rectangle(0, 0, 20, 20), second = rectangle(5, 6, 40, 40);
		List<BezierLoftContours.Pair> pairs = BezierLoftContours
				.pair(Arrays.asList(first, rectangle(0, 0, 1, 1).flipped()), Collections.singletonList(second));
		assertEquals(5, pairs.get(1).second.getBounds().getCenterX(), 0);
		assertEquals(6, pairs.get(1).second.getBounds().getCenterY(), 0);
		assertEquals(1,
				BezierLoftContours.pair(Collections.singletonList(first), Collections.singletonList(second)).size());
	}

	@Test
	public void radialBoundaryUsesActualEdgesAndOutermostDisconnectedExtent() throws Exception {
		Polygon triangle = Polygon.fromPoints(new Vector3d(-10, -10, 0), new Vector3d(10, -10, 0),
				new Vector3d(0, 10, 0));
		assertEquals(5, BezierLoftContours.boundaryDistance(Collections.singletonList(triangle), new Vector3d(0, 0, 0),
				new Vector3d(1, 0, 0)), 1e-9);
		assertEquals(12,
				BezierLoftContours.boundaryDistance(Arrays.asList(rectangle(-10, 0, 4, 4), rectangle(10, 0, 4, 4)),
						new Vector3d(0, 0, 0), new Vector3d(1, 0, 0)),
				1e-9);
	}

	@Test(expected = IllegalArgumentException.class)
	public void emptySolidSliceIsRejected() throws Exception {
		BezierLoftContours.pair(Collections.emptyList(), Collections.singletonList(rectangle(0, 0, 1, 1)));
	}

	@Test
	public void collinearSliceKnotsAreRemovedAcrossRunsAndWraparoundWithoutChangingWinding() throws Exception {
		Polygon contour = Polygon.fromPoints(new Vector3d(0, -2, 0), new Vector3d(2, -2, 0), new Vector3d(2, 0, 0),
				new Vector3d(2, 1, 0), new Vector3d(2, 2, 0), new Vector3d(-2, 2, 0), new Vector3d(-2, -2, 0),
				new Vector3d(-1, -2, 0));
		for (Polygon input : Arrays.asList(contour, contour.flipped())) {
			Polygon cleaned = BezierLoftContours.removeCollinearKnots(input);
			assertEquals(4, cleaned.getPoints().size());
			assertEquals(eu.mihosoft.vrl.v3d.Extrude.isCCW(input), eu.mihosoft.vrl.v3d.Extrude.isCCW(cleaned));
			assertEquals(input.getBounds().getMinX(), cleaned.getBounds().getMinX(), 0);
			assertEquals(input.getBounds().getMaxY(), cleaned.getBounds().getMaxY(), 0);
		}
	}

	@Test
	public void exactCollinearityRetainsTinyRealCornersAndBacktracking() {
		Vector3d a = new Vector3d(0, 0, 0), b = new Vector3d(1, Math.ulp(1.0), 0), c = new Vector3d(2, 0, 0);
		assertFalse(BezierLoftContours.betweenCollinear(a, b, c));
		assertFalse(BezierLoftContours.betweenCollinear(a, new Vector3d(3, 0, 0), c));
		assertFalse(BezierLoftContours.betweenCollinear(a, new Vector3d(-1, 0, 0), c));
		assertTrue(BezierLoftContours.betweenCollinear(a, new Vector3d(1, 0, 0), c));
		assertTrue(BezierLoftContours.betweenCollinear(new Vector3d(-2, -2, 0), new Vector3d(0, 0, 0),
				new Vector3d(2, 2, 0)));
	}
}
