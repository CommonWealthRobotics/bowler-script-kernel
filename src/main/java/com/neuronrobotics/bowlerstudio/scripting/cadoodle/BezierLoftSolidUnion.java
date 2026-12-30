package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.ArrayList;
import java.util.List;

import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.ext.quickhull3d.HullUtil;
import eu.mihosoft.vrl.v3d.loft.BezierLoft;

/** Unions convex hulls between adjacent Bezier sections; overlapping bends retain their controls. */
final class BezierLoftSolidUnion {
	private BezierLoftSolidUnion() {
	}

	static BezierLoftCollection.Result generate(List<BezierLoftContours.Pair> pairs, BezierEditor curve,
			Transform firstPlane, Transform secondPlane) throws Throwable {
		List<CSG> meshes = new ArrayList<>();
		List<BezierLoft> prepared = new ArrayList<>();
		List<Integer> stations = new ArrayList<>();
		for (int i = 0; i < curve.getSectionCount(); i++)
			stations.add(i);
		for (BezierLoftContours.Pair pair : pairs) {
			if (pair.hole)
				throw new IllegalArgumentException("Solid-section union requires outside convex profiles");
			BezierLoft loft = BezierLoft.prepare(pair.first, pair.second, curve.getStartPoint(), curve.getControlOne(),
					curve.getControlTwo(), curve.getEndPoint(), curve.getSectionCount(), curve.getDisplayThickness(),
					firstPlane, secondPlane);
			List<Polygon> sections = loft.getSections();
			List<CSG> segments = new ArrayList<>();
			for (int i = 1; i < sections.size(); i++) {
				List<Vector3d> vertices = new ArrayList<>(sections.get(i - 1).getPoints());
				vertices.addAll(sections.get(i).getPoints());
				segments.add(HullUtil.hull(vertices));
			}
			meshes.add(CSG.unionAll(segments));
			prepared.add(loft);
		}
		return new BezierLoftCollection.Result(meshes, stations, prepared);
	}

}
