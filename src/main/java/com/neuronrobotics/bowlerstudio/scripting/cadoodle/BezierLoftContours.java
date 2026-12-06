package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import eu.mihosoft.vrl.v3d.loft.LoftTiming;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import eu.mihosoft.vrl.v3d.ColinearPointsException;
import eu.mihosoft.vrl.v3d.Extrude;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;

/** Contour correspondence in contact-plane coordinates. */
final class BezierLoftContours {
	static final class Pair {
		final Polygon first;
		final Polygon second;
		final boolean hole;

		Pair(Polygon first, Polygon second, boolean hole) {
			this.first = first;
			this.second = second;
			this.hole = hole;
		}
	}

	private BezierLoftContours() {
	}

	// Native slices include triangle-edge intersections; remove only redundant straight-edge knots;
	static Polygon removeCollinearKnots(Polygon polygon) throws ColinearPointsException {
		List<Vector3d> points = new ArrayList<>(polygon.getPoints());
		boolean changed;
		do {
			changed = false;
			for (int i = points.size() - 1; i >= 0 && points.size() > 3; i--) {
				Vector3d previous = points.get((i + points.size() - 1) % points.size());
				Vector3d current = points.get(i);
				Vector3d next = points.get((i + 1) % points.size());
				if (betweenCollinear(previous, current, next)) {
					points.remove(i);
					changed = true;
				}
			}
		} while (changed);
		return Polygon.fromPoints(points);
	}

	static boolean betweenCollinear(Vector3d a, Vector3d b, Vector3d c) {
		if (b.x < Math.min(a.x, c.x) || b.x > Math.max(a.x, c.x) || b.y < Math.min(a.y, c.y)
				|| b.y > Math.max(a.y, c.y))
			return false;
		// Exact binary-coordinate arithmetic; no tolerance may erase a real corner;
		BigDecimal abx = new BigDecimal(b.x).subtract(new BigDecimal(a.x));
		BigDecimal aby = new BigDecimal(b.y).subtract(new BigDecimal(a.y));
		BigDecimal acx = new BigDecimal(c.x).subtract(new BigDecimal(a.x));
		BigDecimal acy = new BigDecimal(c.y).subtract(new BigDecimal(a.y));
		return abx.multiply(acy).compareTo(aby.multiply(acx)) == 0;
	}

	static List<Pair> pair(List<Polygon> first, List<Polygon> second) throws ColinearPointsException {
		return pair(first, second, new Transform(), new Transform());
	}

	static List<Pair> pair(List<Polygon> first, List<Polygon> second, Transform firstToWorld, Transform secondToWorld)
			throws ColinearPointsException {
		try (LoftTiming.Scope timing = LoftTiming
				.section("contact.pair-contours first=" + first.size() + " second=" + second.size())) {
			List<Polygon> firstSolids = select(first, false), secondSolids = select(second, false);
			if (firstSolids.isEmpty() || secondSolids.isEmpty())
				throw new IllegalArgumentException("Each contact slice must contain a solid contour");
			List<Pair> result = new ArrayList<>();
			nearest(firstSolids, secondSolids, false, result, firstToWorld, secondToWorld);
			List<Polygon> firstHoles = select(first, true), secondHoles = select(second, true);
			if (firstHoles.isEmpty() && !secondHoles.isEmpty()) {
				for (Polygon hole : secondHoles)
					result.add(new Pair(opposingHole(hole, secondSolids, firstSolids), hole, true));
			} else if (secondHoles.isEmpty() && !firstHoles.isEmpty()) {
				for (Polygon hole : firstHoles)
					result.add(new Pair(hole, opposingHole(hole, firstSolids, secondSolids), true));
			} else {
				nearest(firstHoles, secondHoles, true, result, firstToWorld, secondToWorld);
			}
			return result;

		}
	}

	private static List<Polygon> select(List<Polygon> polygons, boolean holes) throws ColinearPointsException {
		List<Polygon> result = new ArrayList<>();
		for (Polygon polygon : polygons)
			if ((!Extrude.isCCW(polygon)) == holes)
				result.add(polygon);
		return result;
	}

	private static void nearest(List<Polygon> first, List<Polygon> second, boolean hole, List<Pair> result,
			Transform firstToWorld, Transform secondToWorld) {
		if (first.isEmpty() || second.isEmpty())
			return;
		boolean[][] added = new boolean[first.size()][second.size()];
		for (int i = 0; i < first.size(); i++) {
			int j = nearestIndex(first.get(i), second, firstToWorld, secondToWorld);
			added[i][j] = true;
			result.add(new Pair(first.get(i), second.get(j), hole));
		}
		for (int j = 0; j < second.size(); j++) {
			int i = nearestIndex(second.get(j), first, secondToWorld, firstToWorld);
			if (!added[i][j])
				result.add(new Pair(first.get(i), second.get(j), hole));
		}
	}

	private static int nearestIndex(Polygon source, List<Polygon> candidates, Transform sourceToWorld,
			Transform candidatesToWorld) {
		Vector3d center = source.getBounds().getCenter().transformed(sourceToWorld);
		int closest = 0;
		double distance = Double.POSITIVE_INFINITY;
		for (int i = 0; i < candidates.size(); i++) {
			double next = center.minus(candidates.get(i).getBounds().getCenter().transformed(candidatesToWorld))
					.magnitude();
			if (next < distance) {
				distance = next;
				closest = i;
			}
		}
		return closest;
	}

	static Polygon opposingHole(Polygon hole, List<Polygon> source, List<Polygon> target)
			throws ColinearPointsException {
		Vector3d sourceCenter = Sweep.getBounds(source).getCenter();
		Vector3d targetCenter = Sweep.getBounds(target).getCenter();
		Vector3d holeCenter = hole.getBounds().getCenter();
		Vector3d displacement = holeCenter.minus(sourceCenter);
		double radius = displacement.magnitude();
		Vector3d targetHoleCenter = targetCenter;
		if (radius > 0) {
			Vector3d direction = displacement.times(1 / radius);
			double fraction = radius / boundaryDistance(source, sourceCenter, direction);
			targetHoleCenter = targetCenter
					.plus(direction.times(fraction * boundaryDistance(target, targetCenter, direction)));
		}
		Vector3d translation = targetHoleCenter.minus(holeCenter);
		return hole.transformed(new Transform().translate(translation.x, translation.y, translation.z));
	}

	// The outermost ray intersection defines the collection edge, including disconnected solids;
	static double boundaryDistance(List<Polygon> polygons, Vector3d center, Vector3d direction) {
		double distance = Double.NEGATIVE_INFINITY;
		for (Polygon polygon : polygons) {
			List<Vector3d> points = polygon.getPoints();
			for (int i = 0; i < points.size(); i++) {
				Vector3d a = points.get(i).minus(center);
				Vector3d edge = points.get((i + 1) % points.size()).minus(points.get(i));
				double denominator = cross(direction, edge);
				if (denominator == 0)
					continue;
				double ray = cross(a, edge) / denominator;
				double segment = cross(a, direction) / denominator;
				if (ray > 0 && segment >= 0 && segment <= 1)
					distance = Math.max(distance, ray);
			}
		}
		if (!(distance > 0))
			throw new IllegalArgumentException("No collection boundary along hole-center direction");
		return distance;
	}

	private static double cross(Vector3d a, Vector3d b) {
		return a.x * b.y - a.y * b.x;
	}
}
