package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.junit.BeforeClass;
import org.mockito.ArgumentCaptor;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.creature.IRenderSynchronizationEvent;

import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.scene.transform.Affine;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;

public class CaDoodlePhysicsManagerTest {
	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	private static void onFx(Callable<Void> action) throws Exception {
		FutureTask<Void> task = new FutureTask<Void>(action);
		Platform.runLater(task);
		task.get(10, TimeUnit.SECONDS);
	}

	private static class FakeEngine implements CaDoodlePhysicsManager.Engine {
		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch initializeGate = new CountDownLatch(1);
		final CountDownLatch closed = new CountDownLatch(1);
		final CountDownLatch stepped;
		final AtomicInteger ticks = new AtomicInteger();
		final AtomicInteger closeCount = new AtomicInteger();
		final AtomicInteger restores = new AtomicInteger();
		final AtomicInteger forcedFrames = new AtomicInteger();
		volatile boolean failStep;
		volatile boolean failInitialize;
		FakeEngine(boolean blocked) {
			this(blocked, new CountDownLatch(1));
		}

		FakeEngine(boolean blocked, CountDownLatch stepped) {
			this.stepped = stepped;
			if (!blocked)
				initializeGate.countDown();
		}

		public void initialize() throws Exception {
			entered.countDown();
			assertTrue(initializeGate.await(5, TimeUnit.SECONDS));
			if (failInitialize)
				throw new IllegalStateException("initialization failed");
		}

		public void activate() {
		}

		public void deactivate() {
		}

		public void step(boolean forceDisplay) {
			if (forceDisplay)
				forcedFrames.incrementAndGet();
			ticks.incrementAndGet();
			if (failStep)
				throw new IllegalStateException("step failed");
			// Publish success after the failure check; a waiting test may arm the next step.
			stepped.countDown();
		}

		public long timestepMillis() {
			return 1;
		}

		public void close() {
			closeCount.incrementAndGet();
			closed.countDown();
		}

		public void restore() {
			restores.incrementAndGet();
		}
	}

	private static class Manager extends CaDoodlePhysicsManager {
		final Queue<FakeEngine> engines = new ArrayDeque<FakeEngine>();
		Manager(FakeEngine... engines) {
			super(mock(CaDoodleFile.class), null);
			this.engines.addAll(Arrays.asList(engines));
		}

		@Override
		protected Engine createEngine() {
			return engines.remove();
		}

		@Override
		protected void runOnDisplayAndWait(Runnable action) {
			action.run();
		}
	}

	private static CountDownLatch observe(final Manager manager, final CaDoodlePhysicsManager.State target,
			final boolean pauseWhenRunning) {
		final CountDownLatch reached = new CountDownLatch(1);
		manager.addListener(new CaDoodlePhysicsManager.Listener() {
			public void onStateChanged(CaDoodlePhysicsManager.State state) {
				if (pauseWhenRunning && reached.getCount() > 0 && state == CaDoodlePhysicsManager.State.RUNNING)
					manager.pause();
				if (state == target)
					reached.countDown();
			}

			public void onError(Throwable error) {
			}
		});
		return reached;
	}

	@Test
	public void stopDuringStartupDoesNotWaitForModelAndOldStartupCannotPublish() throws Exception {
		FakeEngine first = new FakeEngine(true);
		FakeEngine second = new FakeEngine(false);
		try (Manager manager = new Manager(first, second)) {
			CountDownLatch running = observe(manager, CaDoodlePhysicsManager.State.RUNNING, true);
			manager.start();
			assertTrue(first.entered.await(5, TimeUnit.SECONDS));
			manager.stop();
			assertEquals(CaDoodlePhysicsManager.State.STOPPED, manager.getState());
			assertEquals(0, first.closeCount.get());
			manager.start();
			first.initializeGate.countDown();
			assertTrue(running.await(5, TimeUnit.SECONDS));
			assertTrue(first.closed.await(5, TimeUnit.SECONDS));
			assertEquals(1, first.closeCount.get());
			assertEquals(0, first.ticks.get());
			assertEquals(CaDoodlePhysicsManager.State.PAUSED, manager.getState());
			manager.stop();
			manager.stop();
			assertEquals(1, second.closeCount.get());
			assertEquals(1, second.restores.get());
		} finally {
			first.initializeGate.countDown();
		}
	}

	@Test
	public void pausedStepRunsOnceAndFailureRestoresAndNotifies() throws Exception {
		CountDownLatch finishFirstStep = new CountDownLatch(1);
		CountDownLatch firstStepSignal = new CountDownLatch(1) {
			@Override
			public void countDown() {
				super.countDown();
				// Hold this notification until the next-step failure has been armed;
				try {
					assertTrue("Test must release the first step", finishFirstStep.await(5, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			}
		};
		FakeEngine engine = new FakeEngine(false, firstStepSignal);
		try (Manager manager = new Manager(engine)) {
			try {
				CountDownLatch paused = observe(manager, CaDoodlePhysicsManager.State.PAUSED, true);
				CountDownLatch failed = observe(manager, CaDoodlePhysicsManager.State.ERROR, false);
				CountDownLatch error = new CountDownLatch(1);
				manager.addListener(new CaDoodlePhysicsManager.Listener() {
					public void onStateChanged(CaDoodlePhysicsManager.State state) {
					}

					public void onError(Throwable failure) {
						error.countDown();
					}
				});
				manager.start();
				assertTrue(paused.await(5, TimeUnit.SECONDS));
				assertEquals(0, engine.ticks.get());
				manager.step();
				assertTrue(engine.stepped.await(5, TimeUnit.SECONDS));
				assertEquals(1, engine.ticks.get());
				engine.failStep = true;
				manager.step();
				finishFirstStep.countDown();
				assertTrue(failed.await(5, TimeUnit.SECONDS));
				assertTrue(error.await(5, TimeUnit.SECONDS));
				assertEquals(2, engine.ticks.get());
				assertEquals(2, engine.forcedFrames.get());
				assertEquals(1, engine.closeCount.get());
				assertEquals(1, engine.restores.get());
			} finally {
				finishFirstStep.countDown();
			}
		}
	}

	@Test
	public void failedInitializationClosesPartialResourcesAndCanRestart() throws Exception {
		FakeEngine failedEngine = new FakeEngine(false);
		failedEngine.failInitialize = true;
		FakeEngine nextEngine = new FakeEngine(false);
		try (Manager manager = new Manager(failedEngine, nextEngine)) {
			CountDownLatch failed = observe(manager, CaDoodlePhysicsManager.State.ERROR, false);
			CountDownLatch paused = observe(manager, CaDoodlePhysicsManager.State.PAUSED, true);
			manager.start();
			assertTrue(failed.await(5, TimeUnit.SECONDS));
			assertEquals(1, failedEngine.closeCount.get());
			manager.start();
			assertTrue(paused.await(5, TimeUnit.SECONDS));
			manager.resume();
			assertTrue(nextEngine.stepped.await(5, TimeUnit.SECONDS));
			manager.stop();
			assertEquals(1, nextEngine.closeCount.get());
			assertEquals(0, nextEngine.forcedFrames.get());
		}
	}

	@Test
	public void fixedThresholdIsStrictAndManipulatorsTakePrecedence() {
		assertTrue(CaDoodlePhysicsManager.isFixed(partAt(-2)));
		assertTrue(CaDoodlePhysicsManager.isFixed(partAt(0)));
		assertTrue(CaDoodlePhysicsManager.isFixed(partAt(0.000999)));
		assertFalse(CaDoodlePhysicsManager.isFixed(partAt(0.001)));
		assertFalse(CaDoodlePhysicsManager.isFixed(partAt(2)));
		CSG articulated = partAt(-2).setManipulator(new Affine());
		assertFalse(CaDoodlePhysicsManager.isFixed(articulated));
	}

	@Test
	public void mixedSceneUsesOnlyVisibleRobotCadAndDoesNotDuplicateOtherParts() throws Exception {
		Affine root = new Affine();
		CSG robotPart = partAt(0).setManipulator(root);
		CSG ground = partAt(-2);
		CSG firstFree = partAt(2).setName("same-name");
		CSG secondFree = partAt(4).setName("same-name");
		CSG hidden = mock(CSG.class);
		when(hidden.isHide()).thenReturn(true);
		CSG grouped = mock(CSG.class);
		when(grouped.isInGroup()).thenReturn(true);
		MobileBase robot = base(root);
		MobileBase invisibleRobot = base(new Affine());
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState())
				.thenReturn(Arrays.asList(robotPart, ground, firstFree, secondFree, hidden, grouped));
		when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>(Arrays.asList(robot, invisibleRobot)));
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, null);
		assertEquals(Collections.singletonList(robot), scene.bases);
		assertEquals(Collections.singletonList(robotPart), scene.getBaseCad(null, robot));
		assertEquals(Collections.singletonList(ground), scene.fixedObjects);
		assertEquals(2, scene.freeObjects.size());
		assertFalse(scene.freeObjects.get(0).getName().equals(scene.freeObjects.get(1).getName()));
		assertEquals("same-name", firstFree.getName());
		assertEquals("same-name", secondFree.getName());
	}

	@Test
	public void originalManipulatorUsesBodyLocalOffsetAndRestores() throws Exception {
		onFx(() -> {
			Affine root = new Affine();
			root.setTx(13);
			CSG part = partAt(0).setManipulator(root);
			MobileBase robot = base(root);
			CaDoodleFile file = mock(CaDoodleFile.class);
			when(file.getCurrentState()).thenReturn(Collections.singletonList(part));
			when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>(Collections.singletonList(robot)));
			CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, null);
			scene.registerAnimation(part, "body", new TransformNR(2, 3, 4));
			scene.verifyBindings();
			scene.activate();
			scene.animateBody("body", new TransformNR(10, 20, 30));
			assertEquals(12, root.getTx(), 0.000001);
			assertEquals(23, root.getTy(), 0.000001);
			assertEquals(34, root.getTz(), 0.000001);
			assertSame(root, part.getManipulator());
			scene.deactivate();
			scene.restore();
			scene.animateBody("body", new TransformNR(99, 99, 99));
			assertEquals(13, root.getTx(), 0.000001);
			assertEquals(0, root.getTy(), 0.000001);
			scene.close();
			return null;
		});
	}

	@Test(expected = IllegalArgumentException.class)
	public void unknownManipulatorIsNotSilentlyTurnedIntoFreeGeometry() throws Exception {
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState()).thenReturn(Collections.singletonList(partAt(1).setManipulator(new Affine())));
		when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>());
		new CaDoodlePhysicsManager.Scene(file, null);
	}

	@Test
	public void articulatedFramesIncludeAncestorsAndFollowersButNotHiddenTrailingLinks() throws Exception {
		onFx(() -> {
			Affine rootFrame = new Affine();
			Affine chainFrame = new Affine();
			Affine linkFrame = new Affine();
			Affine followerFrame = new Affine();
			CSG rootPart = partAt(0).setManipulator(rootFrame);
			CSG chainPart = partAt(0).setManipulator(chainFrame);
			CSG linkPart = partAt(0).setManipulator(linkFrame);
			CSG followerPart = partAt(0).setManipulator(followerFrame);
			MobileBase robot = base(rootFrame);
			MobileBase follower = base(followerFrame);
			DHParameterKinematics chain = mock(DHParameterKinematics.class);
			when(chain.getRootListener()).thenReturn(chainFrame);
			when(chain.getNumberOfLinks()).thenReturn(3);
			when(robot.getAllDHChains())
					.thenReturn(new ArrayList<DHParameterKinematics>(Collections.singletonList(chain)));
			AbstractLink ancestor = link(new Affine());
			AbstractLink visibleLink = link(linkFrame);
			AbstractLink trailing = link(new Affine());
			when(chain.getAbstractLink(0)).thenReturn(ancestor);
			when(chain.getAbstractLink(1)).thenReturn(visibleLink);
			when(chain.getAbstractLink(2)).thenReturn(trailing);
			when(chain.getFollowerMobileBase(visibleLink)).thenReturn(follower);
			CSG hiddenAncestorCad = mock(CSG.class);
			when(hiddenAncestorCad.isHide()).thenReturn(true);
			CaDoodleFile file = mock(CaDoodleFile.class);
			when(file.getCurrentState())
					.thenReturn(Arrays.asList(rootPart, chainPart, linkPart, followerPart, hiddenAncestorCad));
			when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>(Arrays.asList(robot, follower)));
			CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, null);
			assertEquals(Collections.singletonList(robot), scene.bases);
			assertEquals(Arrays.asList(rootPart, chainPart), scene.getBaseCad(null, robot));
			assertEquals(Collections.singletonList(followerPart), scene.getBaseCad(null, follower));
			assertEquals(Collections.singletonList(linkPart),
					scene.getLinkCad(null, visibleLink.getLinkConfiguration()));
			assertTrue(scene.getLinkCad(null, ancestor.getLinkConfiguration()).isEmpty());
			assertTrue(scene.checkLinkPhysics(null, ancestor.getLinkConfiguration()));
			assertTrue(scene.checkLinkPhysics(null, visibleLink.getLinkConfiguration()));
			assertFalse(scene.checkLinkPhysics(null, trailing.getLinkConfiguration()));
			assertTrue(scene.freeObjects.isEmpty());
			assertTrue(scene.fixedObjects.isEmpty());
			assertFalse(scene.getMujocoName(robot).equals(scene.getMujocoName(follower)));
			scene.registerAnimation(rootPart, scene.getMujocoName(robot), new TransformNR());
			scene.registerAnimation(chainPart, scene.getMujocoName(robot), new TransformNR(0, 10, 0));
			scene.registerAnimation(linkPart, scene.getLinkName(robot, chain, 1), new TransformNR(0, 0, 20));
			scene.registerAnimation(followerPart, scene.getMujocoName(follower), new TransformNR());
			scene.verifyBindings();
			scene.activate();
			scene.animateBody(scene.getMujocoName(robot), new TransformNR(1, 2, 3));
			scene.animateBody(scene.getLinkName(robot, chain, 1), new TransformNR(4, 5, 6));
			scene.animateBody(scene.getMujocoName(follower), new TransformNR(7, 8, 9));
			assertEquals(1, rootFrame.getTx(), 0.000001);
			assertEquals(12, chainFrame.getTy(), 0.000001);
			assertEquals(26, linkFrame.getTz(), 0.000001);
			assertEquals(7, followerFrame.getTx(), 0.000001);
			scene.deactivate();
			scene.restore();
			scene.close();
			return null;
		});
	}

	@Test
	public void emptyKinematicFramesHaveFinitePositiveInertiaAndNoCollisionGeometry() throws Exception {
		for (double mass : new double[]{0.001, 1, 1000, Double.MAX_VALUE}) {
			CaDoodlePhysicsManager.Scene scene = emptyScene();
			scene.initializeModel("inertia-test");
			scene.addEmptyFrameInertia(scene.globalFrameBody.addBody().withName("empty-frame"), mass);
			Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
					.parse(new InputSource(new StringReader(scene.getXML())));
			assertEquals(0, document.getElementsByTagName("geom").getLength());
			assertEquals(1, document.getElementsByTagName("inertial").getLength());
			Element inertial = (Element) document.getElementsByTagName("inertial").item(0);
			assertEquals(mass, Double.parseDouble(inertial.getAttribute("mass")), 0);
			String[] components = inertial.getAttribute("fullinertia").trim().split("\\s+");
			assertEquals(6, components.length);
			for (int i = 0; i < 3; i++) {
				double value = Double.parseDouble(components[i]);
				assertTrue(value > 0);
				assertFalse(Double.isNaN(value));
				assertFalse(Double.isInfinite(value));
			}
			for (int i = 3; i < 6; i++)
				assertEquals(0, Double.parseDouble(components[i]), 0);
			scene.close();
		}
	}

	@Test
	public void emptyKinematicFramesRejectInvalidOrUnrepresentableMass() throws Exception {
		for (double mass : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
				Double.MIN_VALUE}) {
			CaDoodlePhysicsManager.Scene scene = emptyScene();
			scene.initializeModel("invalid-inertia-test");
			try {
				scene.addEmptyFrameInertia(scene.globalFrameBody.addBody(), mass);
				fail("Accepted invalid empty-frame mass " + mass);
			} catch (IllegalArgumentException expected) {
				assertTrue(expected.getMessage().contains("mass"));
			} finally {
				scene.close();
			}
		}
	}

	private static CaDoodlePhysicsManager.Scene emptyScene() throws Exception {
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>());
		when(file.getCurrentState()).thenReturn(Collections.<CSG>emptyList());
		return new CaDoodlePhysicsManager.Scene(file, null);
	}

	private static AbstractLink link(Affine frame) {
		AbstractLink link = mock(AbstractLink.class);
		when(link.getGlobalPositionListener()).thenReturn(frame);
		when(link.getLinkConfiguration()).thenReturn(mock(LinkConfiguration.class));
		return link;
	}

	@Test
	public void kinematicRenderReappliesPausedPhysicsPoseAndDetachesOnStop() throws Exception {
		onFx(() -> {
			Affine frame = new Affine();
			frame.setTx(3);
			CSG part = partAt(0).setManipulator(frame);
			MobileBase robot = base(frame);
			CaDoodleFile file = mock(CaDoodleFile.class);
			when(file.getCurrentState()).thenReturn(Collections.singletonList(part));
			when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>(Collections.singletonList(robot)));
			CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, null);
			MobileBaseCadManager cadManager = mock(MobileBaseCadManager.class);
			scene.loadCadForMobileBase(null, cadManager);
			scene.registerAnimation(part, "body", new TransformNR(0, 2, 0));
			scene.activate();
			scene.animateBody("body", new TransformNR(10, 20, 30));
			ArgumentCaptor<IRenderSynchronizationEvent> capture = ArgumentCaptor
					.forClass(IRenderSynchronizationEvent.class);
			verify(cadManager).addIRenderSynchronizationEvent(capture.capture());
			IRenderSynchronizationEvent synchronization = capture.getValue();
			// No additional physics tick; emulate a controller's kinematic write while paused.
			frame.setTx(999);
			frame.setTy(999);
			synchronization.event(cadManager);
			assertEquals(10, frame.getTx(), 0.000001);
			assertEquals(22, frame.getTy(), 0.000001);
			scene.animateBody("body", new TransformNR(40, 50, 60));
			verify(cadManager, times(1)).addIRenderSynchronizationEvent(synchronization);
			frame.setTx(999);
			synchronization.event(cadManager);
			assertEquals(40, frame.getTx(), 0.000001);
			scene.deactivate();
			scene.restore();
			verify(cadManager).removeIRenderSynchronizationEvent(synchronization);
			assertEquals(3, frame.getTx(), 0.000001);
			frame.setTx(7);
			synchronization.event(cadManager);
			assertEquals(7, frame.getTx(), 0.000001);
			verify(cadManager, never()).run();
			scene.close();
			return null;
		});
	}

	private static CSG partAt(double z) {
		return new Cube(1).toCSG().toZMin().movez(z);
	}

	private static MobileBase base(Affine root) {
		MobileBase base = mock(MobileBase.class);
		when(base.getRootListener()).thenReturn(root);
		when(base.getAllDHChains()).thenReturn(new ArrayList<DHParameterKinematics>());
		return base;
	}
}
