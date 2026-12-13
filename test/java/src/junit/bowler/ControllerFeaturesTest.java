package junit.bowler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import com.google.gson.Gson;
import com.neuronrobotics.bowlerstudio.creature.ControllerFeatures;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotResourceUnavailible;

public class ControllerFeaturesTest {
	private static final Gson GSON = new Gson();
	private static final String[] FEATURES = { "servoChannels", "vexV5Motors", "hiwonderBus", "dynamixelBus",
			"steppers", "motorChannels", "analogSensorChannels", "cameras", "digitalSensorChannels",
			"inertialSensors", "distanceSensors", "pointCloudSensors" };

	@Test
	public void allocatesEachIndexedFeatureUpToCapacity() throws RobotResourceUnavailible {
		for (String feature : FEATURES) {
			ControllerFeatures unallocated = feature(feature, 3);
			ControllerFeatures available = new ControllerFeatures();
			ControllerFeatures provides = feature(feature, 2);

			assertEquals(feature, 0, ControllerFeatures.getNextIndex(unallocated, available, provides));
			assertFeatures(feature(feature, 2), unallocated);
			assertFeatures(feature(feature, 1), available);
			assertEquals(feature, 1, ControllerFeatures.getNextIndex(unallocated, available, provides));
			assertFeatures(feature(feature, 1), unallocated);
			assertFeatures(feature(feature, 2), available);
			assertFeatures(feature(feature, 2), provides);
			assertUnavailable(unallocated, available, provides);
		}
	}

	@Test
	public void skipsFullFeaturesAndUsesIndependentIndices() throws RobotResourceUnavailible {
		ControllerFeatures unallocated = fromJson("{servoChannels:1,motorChannels:2}");
		ControllerFeatures available = fromJson("{servoChannels:1,motorChannels:3}");
		ControllerFeatures provides = fromJson("{servoChannels:1,motorChannels:5}");

		assertEquals(3, ControllerFeatures.getNextIndex(unallocated, available, provides));
		assertFeatures(fromJson("{servoChannels:1,motorChannels:1}"), unallocated);
		assertFeatures(fromJson("{servoChannels:1,motorChannels:4}"), available);
		assertFeatures(fromJson("{servoChannels:1,motorChannels:5}"), provides);
	}

	@Test
	public void allocatesOnlyFirstRequestedFeatureInDeclarationOrder() throws RobotResourceUnavailible {
		ControllerFeatures unallocated = fromJson("{servoChannels:1,vexV5Motors:1}");
		ControllerFeatures available = new ControllerFeatures();
		ControllerFeatures provides = fromJson("{servoChannels:1,vexV5Motors:1}");

		assertEquals(0, ControllerFeatures.getNextIndex(unallocated, available, provides));
		assertFeatures(feature("vexV5Motors", 1), unallocated);
		assertFeatures(feature("servoChannels", 1), available);
		assertEquals(0, ControllerFeatures.getNextIndex(unallocated, available, provides));
		assertFeatures(new ControllerFeatures(), unallocated);
		assertFeatures(provides, available);
		assertUnavailable(unallocated, available, provides);
	}

	@Test
	public void ignoresPowerVoltageAndNonpositiveRequests() {
		ControllerFeatures unallocated = fromJson(
				"{servoChannels:-1,batteryPeakWatt:100,batteryWattHour:50,voltages:[12]}");
		ControllerFeatures provides = fromJson(
				"{servoChannels:5,motorChannels:5,batteryPeakWatt:200,batteryWattHour:100,voltages:[12]}");
		assertUnavailable(unallocated, new ControllerFeatures(), provides);
	}

	@Test
	public void rejectsMissingOrAlreadyExceededCapacityWithoutMutation() {
		assertUnavailable(feature("servoChannels", 1), new ControllerFeatures(), new ControllerFeatures());
		assertUnavailable(feature("servoChannels", 1), feature("servoChannels", 3), feature("servoChannels", 2));
	}

	@Test
	public void handlesLargestCapacityWithoutOverflow() throws RobotResourceUnavailible {
		ControllerFeatures unallocated = feature("servoChannels", 2);
		ControllerFeatures available = feature("servoChannels", Integer.MAX_VALUE - 1);
		ControllerFeatures provides = feature("servoChannels", Integer.MAX_VALUE);
		assertEquals(Integer.MAX_VALUE - 1, ControllerFeatures.getNextIndex(unallocated, available, provides));
		assertFeatures(provides, available);
		assertFeatures(feature("servoChannels", 1), unallocated);
		assertUnavailable(unallocated, available, provides);
	}

	private static ControllerFeatures feature(String name, int count) {
		return fromJson("{" + name + ":" + count + "}");
	}

	private static ControllerFeatures fromJson(String json) {
		return GSON.fromJson(json, ControllerFeatures.class);
	}

	private static void assertFeatures(ControllerFeatures expected, ControllerFeatures actual) {
		assertEquals(GSON.toJsonTree(expected), GSON.toJsonTree(actual));
	}

	private static void assertUnavailable(ControllerFeatures unallocated, ControllerFeatures available,
			ControllerFeatures provides) {
		String before = GSON.toJson(new ControllerFeatures[] { unallocated, available, provides });
		try {
			ControllerFeatures.getNextIndex(unallocated, available, provides);
			fail("Expected no available index");
		} catch (RobotResourceUnavailible expected) {
			assertEquals(before, GSON.toJson(new ControllerFeatures[] { unallocated, available, provides }));
		}
	}
}
