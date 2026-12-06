package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import eu.mihosoft.vrl.v3d.Plane;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import java.util.List;

/** Tests one longer normal-handle candidate without changing the editor on failure. */
final class BezierLoftNormalHandleFit {
	private BezierLoftNormalHandleFit() {
	}

	static BezierLoftCollection.Result generate(List<BezierLoftContours.Pair> pairs, BezierEditor curve,
			Transform firstPlane, Transform secondPlane, boolean allowExtension) throws Throwable {
		if (!outward(curve.getControlOne().minus(curve.getStartPoint()), firstPlane)
				|| !outward(curve.getControlTwo().minus(curve.getEndPoint()), secondPlane))
			throw new IllegalArgumentException("Bezier loft handles must follow the selected outward contact normals");
		try {
			return BezierLoftCollection.generate(pairs, curve, firstPlane, secondPlane);
		} catch (IllegalArgumentException original) {
			if (!allowExtension)
				throw original;
			Vector3d start = curve.getStartPoint(), end = curve.getEndPoint();
			Vector3d first = curve.getControlOne().minus(start), second = curve.getControlTwo().minus(end);
			double distance = end.minus(start).magnitude();
			if (!outward(first, firstPlane) || !outward(second, secondPlane) || !Double.isFinite(distance)
					|| (first.magnitude() >= distance && second.magnitude() >= distance))
				throw original;
			// A single scale-relative candidate; arbitrary profiles still require full mesh validation;
			Vector3d control1 = start.plus(first.times(Math.max(1, distance / first.magnitude())));
			Vector3d control2 = end.plus(second.times(Math.max(1, distance / second.magnitude())));
			BezierLoftCollection.Result candidate;
			try {
				candidate = BezierLoftCollection.generate(pairs, start, control1, control2, end,
						curve.getSectionCount(), curve.getDisplayThickness(), firstPlane, secondPlane);
			} catch (IllegalArgumentException failure) {
				failure.addSuppressed(original);
				throw failure;
			}
			curve.setCP1(control1);
			curve.setCP2(control2);
			curve.awaitSaves();
			return candidate;
		}
	}

	private static boolean outward(Vector3d offset, Transform plane) {
		javax.vecmath.Matrix4d matrix = plane.getInternalMatrix();
		Vector3d normal = new Vector3d(matrix.m02, matrix.m12, matrix.m22).normalized();
		double length = offset.dot(normal);
		return Double.isFinite(length) && length > Plane.getEPSILON()
				&& offset.minus(normal.times(length)).magnitude() <= Plane.getEPSILON();
	}
}
