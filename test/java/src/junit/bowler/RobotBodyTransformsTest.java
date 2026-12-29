package junit.bowler;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerstudio.creature.ControllerOption;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.Group;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MoveCenter;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.MakeRobot;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotBodyTransforms;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.scene.transform.Affine;
import javafx.application.Platform;
import java.util.concurrent.FutureTask;

public class RobotBodyTransformsTest {
	private static final double EPS = 0.00001;

	@Test
	public void makeRobotPreservesWorldGeometryAndEarlierCachedBody() throws Exception {
		Fixture f = new Fixture();
		CSG original = new Cube(4).toCSG().movex(7).setName("original");
		Affine previous = new Affine();
		TransformFactory.nrToAffine(new TransformNR(12, -8, 3), previous);
		original.setManipulator(previous);
		CSG worldBefore = world(original);
		MakeRobot make = new MakeRobot() {
			@Override
			public MobileBaseBuilder getBuilder() {
				return f.builder;
			}

			@Override
			protected CSG createFiducial(String name, MobileBase base) {
				return new Cube(2).toCSG().setName(name).setIsHole(true).setManipulator(RobotBodyTransforms.root(base))
						.setNoScale(true).setIsMotionLock(true);
			}
		};
		make.setCaDoodleFile(f.file);
		make.setNames(Collections.singletonList("original"));
		CSG attached = make.process(Collections.singletonList(original)).get(0);
		assertNotSame(original, attached);
		assertSame(previous, original.getManipulator());
		assertFalse(original.getMobileBaseName().isPresent());
		assertSame(f.base.getRootListener(), attached.getManipulator());
		assertBounds(worldBefore, world(attached));
		RobotBodyTransforms.setPose(f.base, new TransformNR(99, 0, 0));
		CSG replay = make.process(Collections.singletonList(original)).get(0);
		assertBounds(worldBefore, world(replay));
	}

	@Test
	public void movesEachRobotOnceAndReplaysAbsoluteSnapshotsThroughCachedHistory() throws Exception {
		Fixture f = new Fixture();
		CSG a = f.body("a", 0);
		CSG b = f.body("b", 20);
		CSG limb = new Cube(2).toCSG().setName("limb");
		Affine link = new Affine();
		limb.setManipulator(link);
		limb.setLimbName("wheel");
		limb.setMobileBaseName("robot");
		limb.setIsMotionLock(true);
		List<CSG> initial = Arrays.asList(a, b, limb);
		f.cache(new Group(), initial);
		assertTrue(RobotBodyTransforms.selectedBases(f.file, Collections.singletonList("limb")).isEmpty());
		assertEquals(1, RobotBodyTransforms.selectedBases(f.file, Arrays.asList("a", "b")).size());
		TransformNR before = f.base.getFiducialToGlobalTransform().copy();
		TransformNR robotFrame = f.base.getRobotToFiducialTransform().copy();
		TransformNR delta = new TransformNR(3, 8, -2, new RotationNR(0, 0, 30));
		CSG expected = world(a).transformed(TransformFactory.nrToCSG(delta));
		MoveCenter move = new MoveCenter().setNames(Arrays.asList("a", "b", "limb"), f.file).setLocation(delta);
		move.setCaDoodleFile(f.file);
		List<CSG> moved = move.process(initial);
		f.cache(move, moved);
		assertPose(delta.times(before), f.base.getFiducialToGlobalTransform());
		assertPose(robotFrame, f.base.getRobotToFiducialTransform());
		assertBounds(expected, world(a));
		assertSame(link, CaDoodleFile.getByName(moved, "limb").getManipulator());
		for (int i = 0; i < 3; i++) {
			f.file.back();
			assertPose(before, f.base.getFiducialToGlobalTransform());
			f.file.forward();
			assertPose(delta.times(before), f.base.getFiducialToGlobalTransform());
			move.process(initial);
			assertPose(delta.times(before), f.base.getFiducialToGlobalTransform());
		}
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
		MoveCenter loaded = gson.fromJson(gson.toJson(move), MoveCenter.class);
		loaded.setCaDoodleFile(f.file);
		loaded.undo();
		assertPose(before, f.base.getFiducialToGlobalTransform());
		loaded.process(initial);
		loaded.redo();
		loaded.pruneCleanup();
		assertPose(delta.times(before), f.base.getFiducialToGlobalTransform());
	}

	@Test
	public void groupsChooseRootRegardlessOfOrderAndAttachHiddenOrdinaryMembers() throws Exception {
		for (boolean reverse : new boolean[]{false, true}) {
			Fixture f = new Fixture();
			CSG body = f.body("body", 0);
			CSG ordinary = new Cube(2).toCSG().movex(20).setName("ordinary");
			Affine ordinaryFrame = new Affine();
			ordinaryFrame.setTy(5);
			ordinary.setManipulator(ordinaryFrame);
			CSG before = world(ordinary);
			List<CSG> input = reverse ? Arrays.asList(ordinary, body) : Arrays.asList(body, ordinary);
			Group group = new Group().setNames(Arrays.asList("ordinary", "body"));
			group.setCaDoodleFile(f.file);
			List<CSG> grouped = group.process(input);
			CSG result = CaDoodleFile.getByName(grouped, group.getGroupID());
			CSG hidden = CaDoodleFile.getByName(grouped, "ordinary");
			assertSame(f.base.getRootListener(), result.getManipulator());
			assertSame(f.base.getRootListener(), hidden.getManipulator());
			assertBounds(before, world(hidden));
			assertSame(ordinaryFrame, ordinary.getManipulator());
			f.cache(group, grouped);
			MoveCenter move = new MoveCenter().setNames(Collections.singletonList(group.getGroupID()), f.file)
					.setLocation(new TransformNR(9, 0, 0));
			move.setCaDoodleFile(f.file);
			List<CSG> moved = move.process(grouped);
			assertBounds(before.movex(9), world(CaDoodleFile.getByName(moved, "ordinary")));
		}
	}

	@Test
	public void limbOnlyGroupsDoNotAcquireRootOwnership() throws Exception {
		Fixture f = new Fixture();
		CSG limb = new Cube(2).toCSG().setName("limb");
		Affine link = new Affine();
		limb.setManipulator(link);
		limb.setMobileBaseName("robot");
		limb.setLimbName("wheel");
		limb.setIsMotionLock(true);
		Group group = new Group().setNames(Collections.singletonList("limb"));
		group.setCaDoodleFile(f.file);
		List<CSG> grouped = group.process(Collections.singletonList(limb));
		f.cache(group, grouped);
		assertSame(link, CaDoodleFile.getByName(grouped, group.getGroupID()).getManipulator());
		assertTrue(RobotBodyTransforms.selectedBases(f.file, Collections.singletonList(group.getGroupID())).isEmpty());
	}

	@Test
	public void controllerPlacementIsLocalizedOnceAndReplayedInTheMovedRoot() throws Exception {
		Fixture f = new Fixture();
		CSG body = f.body("body", 0);
		ControllerOption script = mock(ControllerOption.class);
		when(script.getVitaminNumber()).thenReturn(1);
		when(script.getVitaminCSG(f.file.getCsgDBinstance(), 0)).thenReturn(new Cube(2).toCSG());
		when(script.getVitaminPose(0)).thenReturn(new TransformNR(2, 0, 0));
		TransformNR placement = new TransformNR(40, 10, 8);
		AddRobotController controller = new AddRobotController().setController(script)
				.setNames(Collections.singletonList("body")).setLocation(placement);
		controller.setCaDoodleFile(f.file);
		CSG first = controller.process(Collections.singletonList(body)).get(1);
		assertSame(f.base.getRootListener(), first.getManipulator());
		CSG before = world(first);
		assertBounds(
				new Cube(2).toCSG().transformed(TransformFactory.nrToCSG(placement.times(new TransformNR(2, 0, 0)))),
				before);
		RobotBodyTransforms.setPose(f.base, new TransformNR(7, 0, 0).times(f.base.getFiducialToGlobalTransform()));
		CSG replay = controller.process(Collections.singletonList(body)).get(1);
		assertSame(f.base.getRootListener(), replay.getManipulator());
		assertBounds(before.movex(7), world(replay));
	}

	@Test
	public void dropUsesWorldBoundsAndSetPoseCopiesItsArgument() throws Exception {
		Fixture f = new Fixture();
		CSG body = f.body("body", 30);
		f.cache(new Group(), Collections.singletonList(body));
		MoveCenter move = new MoveCenter().setNames(Collections.singletonList("body"), f.file)
				.setDropMode(new TransformNR());
		move.setCaDoodleFile(f.file);
		move.process(Collections.singletonList(body));
		assertEquals(0, world(body).getMinZ(), EPS);
		TransformNR pose = new TransformNR(10, 20, 30);
		Object root = f.base.getRootListener();
		RobotBodyTransforms.setPose(f.base, pose);
		pose.setX(900);
		assertEquals(10, f.base.getFiducialToGlobalTransform().getX(), EPS);
		assertSame(root, f.base.getRootListener());
		drainFx();
		assertPose(RobotBodyTransforms.worldFromRoot(f.base), TransformFactory.affineToNr((Affine) root));
	}

	@Test
	public void legacyWorldLimbPlacementIsLocalizedOnceAtTheMovedBase() throws Exception {
		Fixture f = new Fixture();
		MobileBaseBuilder builder = mock(MobileBaseBuilder.class);
		when(builder.getMobileBase()).thenReturn(f.base);
		when(builder.build(any(CSGDatabaseInstance.class))).thenReturn(f.base);
		com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager cad = mock(
				com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager.class);
		when(builder.getCadManager()).thenReturn(cad);
		f.file.getRobots().put("robot", builder);
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
		TransformNR world = new TransformNR(70, -15, 8);
		com.google.gson.JsonObject json = new com.google.gson.JsonObject();
		json.addProperty("builderName", "robot");
		json.addProperty("name", "placed-leg");
		json.add("location", gson.toJsonTree(world));
		com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb add = gson.fromJson(json,
				com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb.class);
		add.setCaDoodleFile(f.file);
		com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics leg = mock(
				com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics.class);
		when(leg.getScriptingName()).thenReturn(add.getName());
		f.base.getLegs().add(leg);
		when(cad.generateCad(any(CSGDatabaseInstance.class), same(leg))).thenReturn(new ArrayList<CSG>());
		TransformNR expected = RobotBodyTransforms.worldFromRoot(f.base).inverse().times(world);
		add.process(Collections.<CSG>emptyList());
		assertPose(expected, add.getLocation());
		f.base.setGlobalToFiducialTransform(new TransformNR(100, 200, 300));
		add.process(Collections.<CSG>emptyList());
		assertPose(expected, add.getLocation());
		com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb loaded = gson.fromJson(gson.toJson(add),
				com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb.class);
		assertPose(expected, loaded.getLocation());
	}

	@Test
	public void legacyMeshMoveDoesNotReinterpretSavedControllerPlacementAsRobotMotion() throws Exception {
		Fixture f = new Fixture();
		CSG body = f.body("body", 0);
		CSG controller = f.body("controller", 20);
		List<CSG> initial = Arrays.asList(body, controller);
		f.cache(new Group(), initial);
		TransformNR before = f.base.getFiducialToGlobalTransform().copy();
		CSG originalWorld = world(controller);
		TransformNR delta = new TransformNR(13, 0, 0);
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();
		com.google.gson.JsonObject json = new com.google.gson.JsonObject();
		json.addProperty("name", "legacy-controller-move");
		json.add("location", gson.toJsonTree(delta));
		json.add("names", gson.toJsonTree(Collections.singletonList("controller")));
		MoveCenter legacy = gson.fromJson(json, MoveCenter.class);
		legacy.setCaDoodleFile(f.file);
		List<CSG> moved = legacy.process(initial);
		assertPose(before, f.base.getFiducialToGlobalTransform());
		CSG movedController = CaDoodleFile.getByName(moved, "controller");
		assertBounds(originalWorld.transformed(TransformFactory.nrToCSG(delta)), world(movedController));
		assertSame(f.base.getRootListener(), movedController.getManipulator());
		f.cache(legacy, moved);
		MoveCenter fresh = new MoveCenter().setNames(Collections.singletonList("controller"), f.file)
				.setLocation(delta);
		fresh.setCaDoodleFile(f.file);
		fresh.process(moved);
		assertPose(delta.times(before), f.base.getFiducialToGlobalTransform());
	}

	private static CSG world(CSG c) {
		drainFx();
		return c.transformed(TransformFactory.nrToCSG(RobotBodyTransforms.worldFromLocal(c)));
	}

	private static void drainFx() {
		if (Platform.isFxApplicationThread())
			return;
		FutureTask<Void> task = new FutureTask<Void>(() -> {
		}, null);
		try {
			Platform.runLater(task);
		} catch (IllegalStateException offline) {
			return;
		}
		try {
			task.get();
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	private static void assertBounds(CSG expected, CSG actual) {
		assertEquals(expected.getMinX(), actual.getMinX(), EPS);
		assertEquals(expected.getMaxX(), actual.getMaxX(), EPS);
		assertEquals(expected.getMinY(), actual.getMinY(), EPS);
		assertEquals(expected.getMaxY(), actual.getMaxY(), EPS);
		assertEquals(expected.getMinZ(), actual.getMinZ(), EPS);
		assertEquals(expected.getMaxZ(), actual.getMaxZ(), EPS);
	}

	private static void assertPose(TransformNR expected, TransformNR actual) {
		for (int i = 0; i < 4; i++)
			for (int j = 0; j < 4; j++)
				assertEquals(expected.getMatrixTransform().get(i, j), actual.getMatrixTransform().get(i, j), EPS);
	}

	private static class Fixture {
		final CaDoodleFile file = new CaDoodleFile();
		final MobileBase base = new MobileBase();
		final MobileBaseBuilder builder;

		Fixture() {
			base.setGitSelfSource(new String[]{"offline", "robot.xml"});
			base.setRobotToFiducialTransform(new TransformNR(3, 4, 5, new RotationNR(0, 0, 20)));
			RobotBodyTransforms.setPose(base, new TransformNR(10, -5, 12, new RotationNR(0, 0, 40)));
			builder = new MobileBaseBuilder(file.getCsgDBinstance(), base) {
				@Override
				public MobileBase build(CSGDatabaseInstance db) {
					// Skip device connections and remote CAD generation at the build boundary.
					return base;
				}
			};
			file.getRobots().put("robot", builder);
		}

		CSG body(String name, double x) {
			return RobotBodyTransforms.attach(file, new Cube(2).toCSG().movex(x).setName(name), "robot", base);
		}

		void cache(CaDoodleOperation operation, List<CSG> state) throws Exception {
			operation.setCaDoodleFile(file);
			file.getOperations().add(operation);
			Method cache = CaDoodleFile.class.getDeclaredMethod("storeResultInCache", CaDoodleOperation.class,
					List.class);
			cache.setAccessible(true);
			cache.invoke(file, operation, new ArrayList<CSG>(state));
			file.setCurrentIndex(file.getOperations().size());
		}
	}
}
