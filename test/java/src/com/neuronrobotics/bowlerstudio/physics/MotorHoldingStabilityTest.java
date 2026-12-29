package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Arrays;
import java.util.Collection;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import org.mujoco.MuJoCoModelManager;

import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

@RunWith(Parameterized.class)
public class MotorHoldingStabilityTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();
	private final double inertia;
	private final double initialAngle;
	private final boolean hasSpeedRating;

	public MotorHoldingStabilityTest(double inertia, double initialAngle, boolean hasSpeedRating) {
		this.inertia = inertia;
		this.initialAngle = initialAngle;
		this.hasSpeedRating = hasSpeedRating;
	}

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Parameterized.Parameters
	public static Collection<Object[]> disturbances() {
		return Arrays.asList(new Object[][]{{5e-5, 0.01, true}, {5e-5, -0.01, true}, {1e-5, 0.01, true},
				{1e-5, -0.01, true}, {1e-6, 0.01, true}, {1e-6, -0.01, true}, {1e-5, 0.01, false}});
	}

	@Test
	public void defaultIntegrationSettlesLightMotorShaft() throws Exception {
		Path directory = temporary.getRoot().toPath();
		MuJoCoPhysicsManager defaults = new MuJoCoPhysicsManager(
				new CSGDatabaseInstance(directory.resolve("csg.json").toFile()), "holding-stability",
				Collections.<MobileBase>emptyList(), Collections.<CSG>emptyList(), Collections.<CSG>emptyList(),
				directory.toFile());
		double timestep = defaults.getTimestep();
		Map<String, Object> ratings = new HashMap<>();
		ratings.put("GearRatio", 660.0);
		ratings.put("MaxTorqueNewtonmeters", 0.343);
		if (hasSpeedRating) {
			ratings.put("MaxFreeSpeedRadPerSec", 9.52);
			ratings.put("Kp", 0.000006);
			ratings.put("Kv", 0.343 / 9.52 / 660 / 660);
		}
		VitaminMotorConfiguration motor = new VitaminMotorConfiguration(ratings);
		String xml = "<mujoco><compiler angle='radian'/><option timestep='" + timestep + "' integrator='"
				+ defaults.getIntegratorType().value() + "' gravity='0 0 0'/>"
				+ "<worldbody><body><joint name='shaft' type='hinge' axis='0 0 1' frictionloss='0.01'/>"
				+ "<inertial pos='0 0 0' mass='0.02' diaginertia='" + inertia + " " + inertia + " " + inertia
				+ "'/></body></worldbody><actuator><position joint='shaft' name='motor' kp='" + motor.positionGain()
				+ "' kv='" + motor.damping() + "' gear='" + motor.gearRatio() + "' forcelimited='true' forcerange='"
				+ -motor.actuatorForceLimit() + " " + motor.actuatorForceLimit() + "'/></actuator></mujoco>";
		Path fixture = directory.resolve("holding.xml");
		Files.write(fixture, xml.getBytes(StandardCharsets.UTF_8));
		MuJoCoModelManager runtime = new MuJoCoModelManager(fixture.toFile());
		try {
			runtime.getData().qpos().put(0, initialAngle);
			// Isolated shaft fixture; exercise native stepping and the vitamin helper, not robot assembly.
			runtime.setController(manager -> manager.getData().ctrl().put(0,
					motor.controlTarget(0, manager.getData().qpos().get(0))));
			double tailMinimum = Double.POSITIVE_INFINITY;
			double tailMaximum = Double.NEGATIVE_INFINITY;
			int steps = (int) Math.ceil(3.0 / timestep);
			for (int step = 0; step < steps; step++) {
				runtime.step();
				double position = runtime.getData().qpos().get(0);
				assertTrue("Shaft position must remain finite", Double.isFinite(position));
				assertTrue("Shaft velocity must remain finite", Double.isFinite(runtime.getData().qvel().get(0)));
				if ((step + 1) * timestep >= 2.0) {
					tailMinimum = Math.min(tailMinimum, position);
					tailMaximum = Math.max(tailMaximum, position);
				}
			}
			assertEquals("Shaft must settle at the holding target after three simulated seconds", 0,
					runtime.getData().qpos().get(0), 1e-5);
			assertTrue("Last-second peak-to-peak motion must remain below 1e-5 radians; observed "
					+ (tailMaximum - tailMinimum), tailMaximum - tailMinimum <= 1e-5);
		} finally {
			runtime.close();
		}
	}
}
