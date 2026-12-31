package com.neuronrobotics.bowlerkernel.Bezier3d;

import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import javax.vecmath.Matrix4d;

/** Immutable endpoint rotations; curve endpoints supply the actual profile centers. */
public final class BezierContactFrames {
	private final double[] rotations;

	private BezierContactFrames(double[] rotations) {
		this.rotations = rotations.clone();
	}

	public static BezierContactFrames from(Transform first, Transform second) {
		double[] values = new double[18];
		Transform[] planes = {first, second};
		for (int end = 0; end < 2; end++) {
			Matrix4d matrix = planes[end].getInternalMatrix();
			for (int row = 0; row < 3; row++)
				for (int col = 0; col < 3; col++)
					values[end * 9 + row * 3 + col] = matrix.getElement(row, col);
		}
		return new BezierContactFrames(values);
	}

	static BezierContactFrames read(double[] values) {
		if (values.length != 18)
			throw new IllegalArgumentException("Two endpoint rotations are required");
		return new BezierContactFrames(values);
	}

	double[] snapshot() {
		return rotations.clone();
	}

	/** Transports an edited world offset by Rnew * Rold-transpose; never uses contact-plane origins. */
	public Vector3d transport(int endpoint, Vector3d control, Vector3d oldCenter, Vector3d newCenter,
			BezierContactFrames target) {
		if (endpoint < 0 || endpoint > 1)
			throw new IllegalArgumentException("Endpoint must be zero or one");
		int base = endpoint * 9;
		Vector3d offset = control.minus(oldCenter);
		if (java.util.Arrays.equals(rotations, target.rotations))
			return newCenter.plus(offset);
		double[] world = {offset.x, offset.y, offset.z};
		double[] local = new double[3], moved = new double[3];
		for (int col = 0; col < 3; col++)
			for (int row = 0; row < 3; row++)
				local[col] += rotations[base + row * 3 + col] * world[row];
		for (int row = 0; row < 3; row++)
			for (int col = 0; col < 3; col++)
				moved[row] += target.rotations[base + row * 3 + col] * local[col];
		return newCenter.plus(new Vector3d(moved[0], moved[1], moved[2]));
	}
}
