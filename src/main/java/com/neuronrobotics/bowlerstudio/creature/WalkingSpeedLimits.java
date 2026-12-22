package com.neuronrobotics.bowlerstudio.creature;

import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

/** Full-stick walking limits; translation and rotation have independent caps. */
public final class WalkingSpeedLimits {
	private WalkingSpeedLimits() {
	}

	public static void validateMetersPerSecond(double metersPerSecond) {
		if (!Double.isFinite(metersPerSecond) || metersPerSecond <= 0) {
			throw new IllegalArgumentException("Walking speed must be finite and positive");
		}
	}

	/** Maximum home-foot XY radius in the base frame; no legs means zero radius. */
	public static double supportRadiusMeters(MobileBase base) {
		double radius = 0;
		for (DHParameterKinematics leg : base.getLegs()) {
			TransformNR home = base.inverseOffset(base.calcHome(leg));
			double distance = Math.hypot(home.getX(), home.getY());
			if (!Double.isFinite(distance)) {
				throw new IllegalArgumentException("Home-foot radius must be finite");
			}
			radius = Math.max(radius, distance);
		}
		return radius / 1000.0;
	}

	/** Builds a millimeter/degree DriveArc delta; zero radius disables yaw, not translation. */
	public static TransformNR driveDelta(MobileBase base, double forward, double strafe, double turn, double seconds,
			double metersPerSecond) {
		validateMetersPerSecond(metersPerSecond);
		if (!Double.isFinite(seconds) || seconds < 0) {
			throw new IllegalArgumentException("Drive duration must be finite and nonnegative");
		}
		forward = normalizedAxis(forward);
		strafe = normalizedAxis(strafe);
		turn = normalizedAxis(turn);
		double magnitude = Math.max(1, Math.hypot(forward, strafe));
		double distanceMeters = metersPerSecond * seconds;
		double distance = distanceMeters * 1000;
		double radius = supportRadiusMeters(base);
		double yaw = radius > 0 ? Math.toDegrees(turn * distanceMeters / radius) : 0;
		if (!Double.isFinite(distance) || !Double.isFinite(yaw)) {
			throw new IllegalArgumentException("Walking displacement must be finite");
		}
		return new TransformNR(forward / magnitude * distance, strafe / magnitude * distance, 0,
				new RotationNR(0, yaw, 0));
	}

	private static double normalizedAxis(double value) {
		if (!Double.isFinite(value)) {
			throw new IllegalArgumentException("Walking input must be finite");
		}
		return Math.max(-1, Math.min(1, value));
	}
}
