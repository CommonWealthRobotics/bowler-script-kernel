package com.neuronrobotics.bowlerstudio.physics;

import java.util.Map;
import java.util.OptionalDouble;

/** Output-shaft vitamin ratings translated to MuJoCo actuator coordinates. */
public final class VitaminMotorConfiguration {
	static final double DEFAULT_GEAR_RATIO = 660.0;
	static final double POSITION_GAIN = 0.000006;
	private static final double DEFAULT_TORQUE = 0.0980665 * 3.5;
	private static final double DEFAULT_DAMPING = 0.00000001;
	private final double gearRatio;
	private final double torque;
	private final OptionalDouble freeSpeed;
	private final double positionGain;
	private final double velocityGain;

	public VitaminMotorConfiguration(Map<String, Object> configuration) {
		gearRatio = positive(configuration, "GearRatio").orElse(DEFAULT_GEAR_RATIO);
		torque = positive(configuration, "MaxTorqueNewtonmeters").orElse(DEFAULT_TORQUE);
		freeSpeed = positive(configuration, "MaxFreeSpeedRadPerSec");
		positionGain = positive(configuration, "Kp").orElse(POSITION_GAIN);
		double derivedDamping = freeSpeed.isPresent()
				? torque / freeSpeed.getAsDouble() / gearRatio / gearRatio
				: DEFAULT_DAMPING;
		velocityGain = nonNegative(configuration, "Kv").orElse(derivedDamping);
	}

	private static OptionalDouble positive(Map<String, Object> configuration, String key) {
		OptionalDouble value = nonNegative(configuration, key);
		return value.isPresent() && value.getAsDouble() > 0 ? value : OptionalDouble.empty();
	}

	private static OptionalDouble nonNegative(Map<String, Object> configuration, String key) {
		Object value = configuration.get(key);
		if (value == null)
			return OptionalDouble.empty();
		try {
			double number = Double.parseDouble(value.toString());
			if (Double.isFinite(number) && number >= 0)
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

	/** Actuator-coordinate Kp; output stiffness is Kp multiplied by gear ratio squared. */
	public double positionGain() {
		return positionGain;
	}

	/** Actuator-coordinate Kv; output damping is Kv multiplied by gear ratio squared. */
	public double damping() {
		return velocityGain;
	}

	double controlTarget(double requestedRadians, double actualRadians) {
		double requested = requestedRadians * gearRatio;
		if (!freeSpeed.isPresent())
			return requested;
		// Bound proportional drive before velocity feedback; the cap follows the configured Kp.
		double actual = actualRadians * gearRatio;
		double maxError = actuatorForceLimit() / positionGain;
		return actual + Math.max(-maxError, Math.min(maxError, requested - actual));
	}
}
