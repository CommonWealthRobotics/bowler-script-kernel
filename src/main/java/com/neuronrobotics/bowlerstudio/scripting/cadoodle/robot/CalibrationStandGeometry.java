package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.ArrayList;
import java.util.List;

import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.VitaminFrame;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.ext.quickhull3d.HullUtil;

/** Stand dimensions and world-space contact frames; lengths are millimeters. */
final class CalibrationStandGeometry {
	static final double BASE_SIZE = 20;
	static final double SUPPORT_SIZE = 16;
	static final double PAD_THICKNESS = 8;
	static final double CONE_HEIGHT = 5;
	static final double CONE_DIAMETER = 11;

	private CalibrationStandGeometry() {
	}

	static TransformNR limbFiducial(DHParameterKinematics limb, CSG centeredPin) {
		TransformNR tip = limb.getCurrentTaskSpaceTransform();
		int count = limb.getNumberOfLinks();
		if (count == 0)
			return tip;
		LinkConfiguration last = limb.getLinkConfiguration(count - 1);
		for (VitaminLocation vitamin : last.getVitamins()) {
			if (!"linkFiducialPin".equals(vitamin.getName()))
				continue;
			if (!"ElecFreakPin".equals(vitamin.getType()) || !"RoundRound".equals(vitamin.getSize())
					|| vitamin.getFrame() != VitaminFrame.DefaultFrame)
				throw new IllegalArgumentException(
						"The limb fiducial must be an ElecFreakPin/RoundRound in its link-tip frame");
			// The registered vitamin uses its bottom as origin; the support meets the exposed half;
			return tip.times(vitamin.getLocation()).times(new TransformNR(0, 0, -centeredPin.getMinZ()));
		}
		return tip.times(last.getLinkFiducialTransform());
	}

	static CSG base(List<CSG> worldParts) {
		if (worldParts.isEmpty())
			throw new IllegalArgumentException("A calibration stand requires robot parts");
		double minX = Double.POSITIVE_INFINITY, minY = minX;
		double maxX = Double.NEGATIVE_INFINITY, maxY = maxX;
		for (CSG part : worldParts) {
			minX = Math.min(minX, part.getMinX());
			minY = Math.min(minY, part.getMinY());
			maxX = Math.max(maxX, part.getMaxX());
			maxY = Math.max(maxY, part.getMaxY());
		}
		return new Cube(BASE_SIZE).toCSG().movex((minX + maxX) / 2).movey((minY + maxY) / 2).movez(BASE_SIZE / 2);
	}

	static TransformNR closestFace(CSG cube, Vector3d target) {
		double[] min = {cube.getMinX(), cube.getMinY(), cube.getMinZ()};
		double[] max = {cube.getMaxX(), cube.getMaxY(), cube.getMaxZ()};
		double[] point = {target.x, target.y, target.z};
		double best = Double.POSITIVE_INFINITY;
		double bestCenter = Double.POSITIVE_INFINITY;
		int face = 0;
		for (int candidate = 0; candidate < 6; candidate++) {
			int axis = candidate / 2;
			double distance = 0;
			double centerDistance = 0;
			for (int coordinate = 0; coordinate < 3; coordinate++) {
				double closest = coordinate == axis
						? (candidate % 2 == 0 ? min[coordinate] : max[coordinate])
						: Math.max(min[coordinate], Math.min(max[coordinate], point[coordinate]));
				double delta = point[coordinate] - closest;
				distance += delta * delta;
				double faceCenter = coordinate == axis ? closest : (min[coordinate] + max[coordinate]) / 2;
				double centerDelta = point[coordinate] - faceCenter;
				centerDistance += centerDelta * centerDelta;
			}
			if (distance < best || (distance == best && centerDistance < bestCenter)) {
				best = distance;
				bestCenter = centerDistance;
				face = candidate;
			}
		}
		double[] center = {(min[0] + max[0]) / 2, (min[1] + max[1]) / 2, (min[2] + max[2]) / 2};
		center[face / 2] = face % 2 == 0 ? min[face / 2] : max[face / 2];
		Transform plane = new Transform().translate(center[0], center[1], center[2]);
		switch (face) {
			case 0 :
				plane.rotY(90);
				break;
			case 1 :
				plane.rotY(-90);
				break;
			case 2 :
				plane.rotX(-90);
				break;
			case 3 :
				plane.rotX(90);
				break;
			case 4 :
				plane.rotX(180);
				break;
			default :
				break;
		}
		return TransformFactory.csgToNR(plane);
	}

	static CSG pad(CSG localHole) {
		double x = (localHole.getMinX() + localHole.getMaxX()) / 2;
		double y = (localHole.getMinY() + localHole.getMaxY()) / 2;
		return new Cube(SUPPORT_SIZE, SUPPORT_SIZE, PAD_THICKNESS).toCSG().movex(x).movey(y).movez(PAD_THICKNESS / 2);
	}

	static CSG cone(CSG centeredPin) {
		double tipRadius = Math.max(centeredPin.getMaxX() - centeredPin.getMinX(),
				centeredPin.getMaxY() - centeredPin.getMinY()) / 2;
		double radius = CONE_DIAMETER / 2;
		if (!(tipRadius > 0 && tipRadius < radius))
			throw new IllegalArgumentException("The fiducial pin must fit within the 11 mm support");
		List<Vector3d> points = new ArrayList<>();
		// Sample the quadratic meridian; the hull closes its two planar ends;
		for (int station = 0; station <= 24; station++) {
			double z = CONE_HEIGHT * station / 24.0;
			double r = Math.sqrt(tipRadius * tipRadius + (radius * radius - tipRadius * tipRadius) * z / CONE_HEIGHT);
			for (int side = 0; side < 48; side++) {
				double angle = 2 * Math.PI * side / 48;
				points.add(new Vector3d(r * Math.cos(angle), r * Math.sin(angle), -z));
			}
		}
		return HullUtil.hull(points);
	}

	static TransformNR coneBack(TransformNR fiducial) {
		return fiducial.times(TransformFactory.csgToNR(new Transform().translateZ(-CONE_HEIGHT).rotX(180)));
	}

}
