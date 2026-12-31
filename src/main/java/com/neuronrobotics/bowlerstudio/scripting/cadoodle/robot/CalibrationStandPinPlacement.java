package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.VitaminFrame;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;

/** Distinguishes the fiducial center plane from the raw vitamin's placement origin. */
final class CalibrationStandPinPlacement {
	private final TransformNR centerPose;
	private final TransformNR rawPinPose;

	private CalibrationStandPinPlacement(TransformNR centerPose, TransformNR rawPinPose) {
		this.centerPose = centerPose.copy();
		this.rawPinPose = rawPinPose.copy();
	}

	static CalibrationStandPinPlacement forLimb(DHParameterKinematics limb, CSG rawPin) {
		TransformNR centerOffset = new TransformNR((rawPin.getMinX() + rawPin.getMaxX()) / 2,
				(rawPin.getMinY() + rawPin.getMaxY()) / 2, (rawPin.getMinZ() + rawPin.getMaxZ()) / 2);
		TransformNR tip = limb.getCurrentTaskSpaceTransform();
		int count = limb.getNumberOfLinks();
		if (count == 0)
			return centeredAt(tip, centerOffset);
		LinkConfiguration last = limb.getLinkConfiguration(count - 1);
		for (VitaminLocation vitamin : last.getVitamins()) {
			if (!"linkFiducialPin".equals(vitamin.getName()))
				continue;
			if (!"ElecFreakPin".equals(vitamin.getType()) || !"RoundRound".equals(vitamin.getSize())
					|| vitamin.getFrame() != VitaminFrame.DefaultFrame)
				throw new IllegalArgumentException(
						"The limb fiducial must be an ElecFreakPin/RoundRound in its link-tip frame");
			TransformNR rawPose = tip.times(vitamin.getLocation());
			return new CalibrationStandPinPlacement(rawPose.times(centerOffset), rawPose);
		}
		return centeredAt(tip.times(last.getLinkFiducialTransform()), centerOffset);
	}

	private static CalibrationStandPinPlacement centeredAt(TransformNR center, TransformNR centerOffset) {
		return new CalibrationStandPinPlacement(center, center.times(centerOffset.inverse()));
	}

	TransformNR getCenterPose() {
		return centerPose.copy();
	}

	TransformNR getRawPinPose() {
		return rawPinPose.copy();
	}
}
