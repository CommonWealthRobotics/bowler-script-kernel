package com.neuronrobotics.bowlerstudio.physics;

/** Immutable timing snapshot for one public physics frame. */
public final class PhysicsStepSchedule {
	private final double frameTimestepSeconds;
	private final double integrationTimestepSeconds;
	private final int substepCount;

	public PhysicsStepSchedule(double frameTimestepSeconds, double maximumIntegrationTimestepSeconds) {
		requirePositiveFinite(frameTimestepSeconds, "Frame timestep");
		requirePositiveFinite(maximumIntegrationTimestepSeconds, "Maximum integration timestep");
		double count = Math.max(1.0, Math.ceil(frameTimestepSeconds / maximumIntegrationTimestepSeconds));
		if (count > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Substep count must fit in an int");
		}
		int steps = (int) count;
		// Division can round a quotient down to an integer; never exceed the native cap.
		if (frameTimestepSeconds / steps > maximumIntegrationTimestepSeconds) {
			if (steps == Integer.MAX_VALUE) {
				throw new IllegalArgumentException("Substep count must fit in an int");
			}
			steps++;
		}
		this.frameTimestepSeconds = frameTimestepSeconds;
		this.substepCount = steps;
		this.integrationTimestepSeconds = frameTimestepSeconds / steps;
	}

	private static void requirePositiveFinite(double value, String description) {
		if (!Double.isFinite(value) || value <= 0) {
			throw new IllegalArgumentException(description + " must be finite and positive");
		}
	}

	public double getFrameTimestepSeconds() {
		return frameTimestepSeconds;
	}

	public double getIntegrationTimestepSeconds() {
		return integrationTimestepSeconds;
	}

	public int getSubstepCount() {
		return substepCount;
	}

	public long getFrameTimestepMilliSeconds() {
		return Math.max(1L, Math.round(frameTimestepSeconds * 1000.0));
	}
}
