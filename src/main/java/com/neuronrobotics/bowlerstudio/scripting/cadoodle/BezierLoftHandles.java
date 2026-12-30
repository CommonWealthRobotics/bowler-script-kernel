package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import javax.vecmath.Matrix4d;

/** Default controls extend along each contact plane's oriented normal. */
final class BezierLoftHandles {
	final Vector3d first;
	final Vector3d second;

	private BezierLoftHandles(Vector3d first, Vector3d second) {
		this.first = first;
		this.second = second;
	}

	static BezierLoftHandles between(Vector3d start, Vector3d end, Transform firstPlane, Transform secondPlane) {
		return between(start, end, firstPlane, secondPlane, 0.5);
	}

	static BezierLoftHandles between(Vector3d start, Vector3d end, Transform firstPlane, Transform secondPlane,
			double lengthRatio) {
		double length = end.minus(start).magnitude() * lengthRatio;
		if (!(length > 0))
			throw new IllegalArgumentException("Contact-slice centers must be distinct");
		return new BezierLoftHandles(start.plus(normal(firstPlane).times(length)),
				end.plus(normal(secondPlane).times(length)));
	}

	private static Vector3d normal(Transform plane) {
		Matrix4d matrix = plane.getInternalMatrix();
		return new Vector3d(matrix.m02, matrix.m12, matrix.m22).normalized();
	}
}
