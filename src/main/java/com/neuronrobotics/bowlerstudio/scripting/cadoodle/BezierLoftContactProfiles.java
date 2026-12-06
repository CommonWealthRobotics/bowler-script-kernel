package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import eu.mihosoft.vrl.v3d.loft.LoftTiming;

import java.util.ArrayList;
import java.util.List;

import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.manifold3d.CSGManifold3d;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Slice;
import eu.mihosoft.vrl.v3d.SliceRegions;
import eu.mihosoft.vrl.v3d.Transform;

/** Exposed contact-plane material in contact-local coordinates. */
final class BezierLoftContactProfiles {
	// Match Linear Extrude/Sweep surface clearance; cap the sample depth for thin solids;
	private static final double SURFACE_CLEARANCE = 0.001;

	private BezierLoftContactProfiles() {
	}

	static List<Polygon> extract(CSG source, Transform plane) throws Throwable {
		try (LoftTiming.Scope timing = LoftTiming.section(
				"contact.extract source=" + source.getName() + " triangles=" + source.getNumberOfTriangles())) {
			CSG world = source;
			if (source.hasManipulator())
				world = source
						.transformed(TransformFactory.nrToCSG(TransformFactory.affineToNr(source.getManipulator())));
			CSG local;
			try (LoftTiming.Scope phase = LoftTiming.section("contact.transform")) {
				local = world.transformed(plane.inverse());
			}
			double depth = -local.getBounds().getMinZ();
			if (!(depth > 0))
				throw new IllegalArgumentException("No material inside contact plane for " + source.getName());
			double sampleDepth = Math.min(SURFACE_CLEARANCE, depth / 4);
			CSGManifold3d backend = new CSGManifold3d();
			try {
				List<Polygon> inside;
				try (LoftTiming.Scope phase = LoftTiming.section("contact.slice-inside")) {
					inside = Slice.atHeight(local, -sampleDepth, backend);
				}
				if (inside.isEmpty())
					throw new IllegalArgumentException("Contact plane does not intersect " + source.getName());
				List<Polygon> outside;
				try (LoftTiming.Scope phase = LoftTiming.section("contact.slice-outside")) {
					outside = Slice.atHeight(local, sampleDepth, backend);
				}
				List<Polygon> exposed;
				try (LoftTiming.Scope phase = LoftTiming
						.section("contact.exposed-regions inside=" + inside.size() + " outside=" + outside.size())) {
					exposed = SliceRegions.exposed(inside, outside, SURFACE_CLEARANCE);
				}
				if (exposed.isEmpty())
					throw new IllegalArgumentException("No exposed face at contact plane for " + source.getName());
				List<Polygon> result = new ArrayList<>();
				try (LoftTiming.Scope phase = LoftTiming.section("contact.clean-contours count=" + exposed.size())) {
					for (Polygon contour : exposed)
						result.add(BezierLoftContours.removeCollinearKnots(contour));
				}
				return result;
			} finally {
				backend.close();
			}

		}
	}
}
