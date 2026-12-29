package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.file.Path;
import java.util.ArrayList;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mujoco.MuJoCoModelManager;
import org.mujoco.xml.Body;
import org.mujoco.xml.KwGeomtype;
import org.mujoco.xml.KwJointtype;

import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;

public class MuJoCoPhysicsManagerTimingTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();
	private MuJoCoPhysicsManager manager;
	private int controllerCalls;

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Before
	public void setUp() throws Exception {
		Path directory = temporary.getRoot().toPath();
		manager = new MuJoCoPhysicsManager(new CSGDatabaseInstance(directory.resolve("csg.json").toFile()),
				"frame-timing", new ArrayList<MobileBase>(), new ArrayList<CSG>(), new ArrayList<CSG>(),
				directory.toFile()) {
			@Override
			public void controlStep(MuJoCoModelManager runtime) {
				controllerCalls++;
				super.controlStep(runtime);
			}

			@Override
			protected void animateBody(String name, TransformNR pose) {
				// Native body poses are checked directly; no rendered geometry in this fixture.
			}
		};
	}

	@After
	public void tearDown() {
		if (manager != null) {
			manager.close();
		}
	}

	@Test
	public void publicFrameAdvancesClockAndControllerAtNativeRateAndRefreshesFinalPose() throws Exception {
		build();
		install();
		assertEquals(0.005, manager.getTimestep(), 0);
		assertEquals(0.0005, manager.getIntegrationTimestepSeconds(), 0);
		assertEquals(5L, manager.getTimestepMilliSeconds());
		manager.timeSinceUIUpdate = 0;
		manager.step();
		assertEquals(0.005, manager.getCurrentSimulationTimeSeconds(), 1e-15);
		assertEquals(10, controllerCalls);
		MuJoCoModelManager runtime = manager.getmRuntime();
		assertTrue(runtime.getData().qpos().get(0) < 0);
		assertEquals(1 + runtime.getData().qpos().get(0), runtime.getBodyPose("falling")[2], 1e-15);
		manager.step();
		assertEquals(0.010, manager.getCurrentSimulationTimeSeconds(), 1e-15);
		assertEquals(20, controllerCalls);
	}

	@Test
	public void requestedEditsAndNewBuilderDoNotChangeInstalledSchedule() throws Exception {
		build();
		manager.setTimestep(0.0012);
		install();
		manager.step();
		assertEquals(10, controllerCalls);
		assertEquals(0.005, manager.getCurrentSimulationTimeSeconds(), 1e-15);
		assertEquals(5L, manager.getTimestepMilliSeconds());
		build();
		manager.timestep = 0.008;
		manager.step();
		assertEquals(20, controllerCalls);
		assertEquals(0.010, manager.getCurrentSimulationTimeSeconds(), 1e-15);
		assertEquals(0.0005, manager.getIntegrationTimestepSeconds(), 0);
		MuJoCoModelManager oldRuntime = manager.getmRuntime();
		install();
		oldRuntime.close();
		assertEquals(0.0012 / 3, manager.getIntegrationTimestepSeconds(), 0);
		assertEquals(1L, manager.getTimestepMilliSeconds());
		manager.step();
		assertEquals(23, controllerCalls);
		assertEquals(0.0012, manager.getCurrentSimulationTimeSeconds(), 1e-15);
		assertEquals(0.008, manager.getTimestep(), 0);
	}

	@Test
	public void directFieldChangesAreValidatedOnBuildWithoutAlteringActiveSchedule() throws Exception {
		build();
		install();
		manager.timestep = Double.NaN;
		try {
			build();
			fail("Invalid direct timestep must be rejected at build time");
		} catch (IllegalArgumentException expected) {
			assertEquals(5L, manager.getTimestepMilliSeconds());
		}
		manager.step();
		assertEquals(10, controllerCalls);
		assertEquals(0.005, manager.getCurrentSimulationTimeSeconds(), 1e-15);
	}

	@Test
	public void runtimeInstallationRequiresBuiltSnapshotAndMatchingNativeTimestep() throws Exception {
		build();
		install();
		MuJoCoModelManager installed = manager.getmRuntime();
		manager.setTimestep(0.00025);
		build();
		try {
			manager.setmRuntime(installed);
			fail("Runtime from an incompatible build must be rejected");
		} catch (IllegalArgumentException expected) {
			assertSame(installed, manager.getmRuntime());
			assertEquals(5L, manager.getTimestepMilliSeconds());
		}
		MuJoCoPhysicsManager unbuilt = new MuJoCoPhysicsManager(
				new CSGDatabaseInstance(temporary.getRoot().toPath().resolve("unbuilt.json").toFile()), "unbuilt",
				new ArrayList<MobileBase>(), new ArrayList<CSG>(), new ArrayList<CSG>(), temporary.getRoot());
		try {
			unbuilt.setmRuntime(installed);
			fail("A matching timestep cannot replace a missing build snapshot");
		} catch (IllegalStateException expected) {
			assertSame(manager, installed.getController());
		} finally {
			unbuilt.close();
		}
	}

	private void build() {
		manager.initializeModel("frame-timing");
		Body.Builder<?> body = manager.globalFrameBody.addBody().withName("falling").withPos(0d, 0d, 1d);
		body.addJoint().withName("vertical").withType(KwJointtype.SLIDE).withAxis(0d, 0d, 1d);
		body.addGeom().withType(KwGeomtype.SPHERE).withSize(0.01).withMass(1d);
	}

	private void install() throws Exception {
		manager.setmRuntime(new MuJoCoModelManager(manager.getXMLFile()));
	}
}
