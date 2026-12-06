package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.manifold3d.CSGManifold3d;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Extrude;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.SliceRegions;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import javafx.scene.transform.Affine;

public class BezierLoftContactProfilesTest {
	@Test
	public void excludesMaterialContinuingBeyondContactPlane() throws Throwable {
		CSGManifold3d backend = new CSGManifold3d();
		try {
			CSG stepped = backend.union(new Cube(10, 10, 2).toCSG().movez(-1), new Cube(4, 10, 4).toCSG().movex(3));
			List<Polygon> contours = BezierLoftContactProfiles.extract(stepped, new Transform());
			assertEquals(1, contours.size());
			assertEquals(-5, contours.get(0).getBounds().getMinX(), 1e-8);
			assertEquals(1 - .001, contours.get(0).getBounds().getMaxX(), 1e-8);
		} finally {
			backend.close();
		}
	}

	@Test
	public void thinAndScaledCapsRemainPlanar() throws Throwable {
		for (double thickness : new double[]{1e-5, 1e-4, .001, 1, 100}) {
			CSG plate = new Cube(2, 3, 2).toCSG().transformed(new Transform().scaleZ(thickness / 2));
			List<Polygon> contours = BezierLoftContactProfiles.extract(plate,
					new Transform().translateZ(thickness / 2));
			assertEquals(1, contours.size());
			assertEquals(2, contours.get(0).getBounds().getBounds().x, 1e-7);
			for (Vector3d p : contours.get(0).getPoints())
				assertEquals(0, p.z, 0);
		}
	}

	@Test
	public void manipulatorAndRotatedPlaneCancelInContactCoordinates() throws Throwable {
		CSG plate = new Cube(2, 4, 2).toCSG();
		Transform placement = new Transform().translate(20, 30, 40).rotY(90);
		Affine manipulator = new Affine();
		TransformFactory.nrToAffine(TransformFactory.csgToNR(placement), manipulator);
		plate.setManipulator(manipulator);
		List<Polygon> contours = BezierLoftContactProfiles.extract(plate,
				new Transform().apply(placement).translateZ(1));
		assertEquals(1, contours.size());
		assertEquals(-1, contours.get(0).getBounds().getMinX(), 1e-7);
		assertEquals(2, contours.get(0).getBounds().getMaxY(), 1e-7);
	}

	@Test
	public void outsideHolesAreNotCuttersAndInsideHolesRemainHoles() throws Throwable {
		List<Polygon> inside = Arrays.asList(square(5, true), square(1, false));
		List<Polygon> outside = Arrays.asList(square(5, true), square(3, false));
		List<Polygon> exposed = SliceRegions.exposed(inside, outside, .001);
		assertEquals(2, exposed.size());
		assertTrue(Extrude.isCCW(exposed.get(0)));
		assertFalse(Extrude.isCCW(exposed.get(1)));
		assertEquals(2.999, exposed.get(0).getBounds().getMaxX(), 1e-8);
		assertEquals(1, exposed.get(1).getBounds().getMaxX(), 1e-8);
	}

	@Test
	public void nestedMaterialIslandSurvivesHoleAssembly() throws Throwable {
		List<Polygon> exposed = SliceRegions.exposed(Arrays.asList(square(1, true), square(5, true), square(3, false)),
				Collections.emptyList(), .001);
		assertEquals(3, exposed.size());
		int holes = 0;
		for (Polygon contour : exposed)
			if (!Extrude.isCCW(contour))
				holes++;
		assertEquals(1, holes);
	}

	@Test(expected = IllegalArgumentException.class)
	public void interiorPlaneIsNotAnExposedFace() throws Throwable {
		BezierLoftContactProfiles.extract(new Cube(2).toCSG(), new Transform());
	}

	private static Polygon square(double radius, boolean solid) throws Exception {
		List<Vector3d> points = Arrays.asList(new Vector3d(-radius, -radius, 0), new Vector3d(radius, -radius, 0),
				new Vector3d(radius, radius, 0), new Vector3d(-radius, radius, 0));
		if (!solid)
			Collections.reverse(points);
		return Polygon.fromPoints(points);
	}
}
