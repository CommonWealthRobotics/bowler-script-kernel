package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class PhysicsStepScheduleTest {
	@Test
	public void defaultFrameUsesTenEqualNativeSteps() {
		assertSchedule(0.005, 0.0005, 10);
		assertEquals(5L, new PhysicsStepSchedule(0.005, 0.0005).getFrameTimestepMilliSeconds());
	}

	@Test
	public void framesAtOrBelowCapUseOneStep() {
		assertSchedule(0.0005, 0.0005, 1);
		assertSchedule(0.00025, 0.0005, 1);
		assertSchedule(Double.MIN_VALUE, Double.MIN_VALUE, 1);
		assertSchedule(Double.MIN_VALUE, Double.MAX_VALUE, 1);
		assertSchedule(Double.MAX_VALUE, Double.MAX_VALUE, 1);
	}

	@Test
	public void nonDivisibleFramesRetainTheirDuration() {
		assertSchedule(0.0051, 0.0005, 11);
		assertSchedule(0.00075, 0.0005, 2);
	}

	@Test
	public void integerBoundariesRespectNativeCap() {
		assertSchedule(Math.nextDown(0.005), 0.0005, 10);
		assertSchedule(Math.nextUp(0.005), 0.0005, 11);
		assertSchedule(Math.nextUp(0.0005), 0.0005, 2);
		assertSchedule(Integer.MAX_VALUE, 1, Integer.MAX_VALUE);
		reject(Math.nextUp((double) Integer.MAX_VALUE), 1);
	}

	@Test
	public void pollingUsesRoundedOuterMillisecondsWithOneMillisecondMinimum() {
		assertEquals(1L, new PhysicsStepSchedule(Double.MIN_VALUE, 1).getFrameTimestepMilliSeconds());
		assertEquals(1L, new PhysicsStepSchedule(0.00149, 1).getFrameTimestepMilliSeconds());
		assertEquals(2L, new PhysicsStepSchedule(0.0015, 1).getFrameTimestepMilliSeconds());
		assertEquals(6L, new PhysicsStepSchedule(0.0055, 0.0005).getFrameTimestepMilliSeconds());
	}

	@Test
	public void invalidSettingsAndUnrepresentableCountsAreRejected() {
		for (double value : new double[]{0, -0.0, -1, Double.NaN, Double.POSITIVE_INFINITY,
				Double.NEGATIVE_INFINITY}) {
			reject(value, 0.0005);
			reject(0.005, value);
		}
		reject(Double.MAX_VALUE, Double.MIN_VALUE);
		reject(1, Double.MIN_VALUE);
		reject((double) Integer.MAX_VALUE + 1, 1);
	}

	private static void assertSchedule(double frame, double cap, int steps) {
		PhysicsStepSchedule schedule = new PhysicsStepSchedule(frame, cap);
		assertEquals(frame, schedule.getFrameTimestepSeconds(), 0);
		assertEquals(steps, schedule.getSubstepCount());
		assertEquals(frame / steps, schedule.getIntegrationTimestepSeconds(), 0);
		assertTrue(schedule.getIntegrationTimestepSeconds() > 0);
		assertTrue(schedule.getIntegrationTimestepSeconds() <= cap);
		assertEquals(frame, schedule.getIntegrationTimestepSeconds() * steps, Math.ulp(frame));
	}

	private static void reject(double frame, double cap) {
		try {
			new PhysicsStepSchedule(frame, cap);
			fail("Expected invalid schedule to be rejected");
		} catch (IllegalArgumentException expected) {
			// Expected validation failure.
		}
	}
}
