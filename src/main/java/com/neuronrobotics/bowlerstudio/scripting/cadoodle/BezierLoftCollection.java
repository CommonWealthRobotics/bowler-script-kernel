package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.loft.BezierLoft;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Prunes whole cross-sections, keeping every outer and hole contour on the same stations. */
final class BezierLoftCollection {
	private BezierLoftCollection() {
	}

	static final class Result {
		final List<CSG> meshes;
		final List<BezierLoft> prepared;
		final List<Integer> indices;
		Result(List<CSG> meshes, List<Integer> indices, List<BezierLoft> prepared) {
			this.prepared = Collections.unmodifiableList(new ArrayList<>(prepared));
			this.meshes = Collections.unmodifiableList(new ArrayList<>(meshes));
			this.indices = Collections.unmodifiableList(new ArrayList<>(indices));
		}
	}

	static Result generate(List<BezierLoftContours.Pair> pairs, BezierEditor curve, Transform firstPlane,
			Transform secondPlane) throws Throwable {
		Vector3d start = curve.getStartPoint(), control1 = curve.getControlOne(), control2 = curve.getControlTwo(),
				end = curve.getEndPoint();
		int count = curve.getSectionCount();
		double thickness = curve.getDisplayThickness();
		return generate(pairs, start, control1, control2, end, count, thickness, firstPlane, secondPlane);
	}

	static Result generate(List<BezierLoftContours.Pair> pairs, Vector3d start, Vector3d control1, Vector3d control2,
			Vector3d end, int count, double thickness, Transform firstPlane, Transform secondPlane) throws Throwable {
		List<BezierLoft> prepared = new ArrayList<>();
		for (BezierLoftContours.Pair pair : pairs)
			prepared.add(BezierLoft.prepare(pair.first, pair.second, start, control1, control2, end, count, thickness,
					firstPlane, secondPlane));
		return assemble(prepared);
	}

	static Result assemble(List<BezierLoft> prepared) throws Throwable {
		if (prepared.isEmpty())
			throw new IllegalArgumentException("Bezier loft requires at least one contour pair");
		int count = prepared.get(0).getSectionCount();
		for (BezierLoft loft : prepared)
			if (loft.getSectionCount() != count)
				throw new IllegalArgumentException("Bezier loft contours must share requested stations");
		List<Integer> shared = new ArrayList<>();
		for (int i = 0; i < count; i++)
			shared.add(i);
		while (true) {
			List<CSG> meshes = new ArrayList<>();
			for (BezierLoft loft : prepared) {
				CSG mesh = loft.toCSG(shared);
				List<Integer> retained = loft.getRetainedSectionIndices().get();
				if (!retained.equals(shared)) {
					// Every restart drops stations; rebuild earlier contours against the smaller common set;
					shared = new ArrayList<>(retained);
					break;
				}
				meshes.add(mesh);
			}
			if (meshes.size() == prepared.size())
				return new Result(meshes, shared, prepared);
		}
	}
}
