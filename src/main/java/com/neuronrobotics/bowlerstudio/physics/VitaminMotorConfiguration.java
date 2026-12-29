package com.neuronrobotics.bowlerstudio.physics;

import java.util.Map;
import java.util.OptionalDouble;

/** Output-shaft vitamin ratings translated to MuJoCo actuator coordinates. */
final class VitaminMotorConfiguration {
	static final double DEFAULT_GEAR_RATIO = 660.0;
	static final double POSITION_GAIN = 0.000006;
	private static final double DEFAULT_TORQUE = 0.0980665 * 3.5;
	private static final double DEFAULT_DAMPING = 0.00000001;
	private final double gearRatio;
	private final double torque;
	private final OptionalDouble freeSpeed;

	VitaminMotorConfiguration(Map<String, Object> configuration) {
		gearRatio = positive(configuration, "GearRatio").orElse(DEFAULT_GEAR_RATIO);
		torque = positive(configuration, "MaxTorqueNewtonmeters").orElse(DEFAULT_TORQUE);
		freeSpeed = positive(configuration, "MaxFreeSpeedRadPerSec");
	}

	private static OptionalDouble positive(Map<String, Object> configuration, String key) {
		Object value = configuration.get(key);
		if (value == null)
			return OptionalDouble.empty();
		try {
			double number = Double.parseDouble(value.toString());
			if (Double.isFinite(number) && number > 0)
				return OptionalDouble.of(number);
		} catch (NumberFormatException ignored) {
			// Invalid legacy measurements retain the physics defaults.
		}
		return OptionalDouble.empty();
	}

	double gearRatio() {
		return gearRatio;
	}

	double actuatorForceLimit() {
		return torque / gearRatio;
	}

	double damping() {
		return freeSpeed.isPresent() ? torque / freeSpeed.getAsDouble() / gearRatio / gearRatio : DEFAULT_DAMPING;
	}

	double controlTarget(double requestedRadians, double actualRadians) {
		double requested = requestedRadians * gearRatio;
		if (!freeSpeed.isPresent())
			return requested;
		// Bound the drive term before velocity feedback; stall torque falls to zero at free speed.
		double actual = actualRadians * gearRatio;
		double maxError = actuatorForceLimit() / POSITION_GAIN;
		return actual + Math.max(-maxError, Math.min(maxError, requested - actual));
	}
}
