package junit.bowler;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.BezierLoftTransform;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleJsonOperationAdapterFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.Resize;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.Bounds;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Transform;
import javafx.scene.transform.Affine;

public class RobotBodyResizeTest {
	private static final double EPS = 0.00001;

	@Test
	public void translatedRootTopHandleKeepsBottomAndRequestedHeight() throws Exception {
		Fixture f = new Fixture(new TransformNR(13, -7, 31));
		CSG body = f.body("body", new Cube(4, 6, 8).toCSG().movez(5));
		CSG original = body.clone();
		CSG world = transform(body, f.root);
		Bounds bounds = world.getBounds();
		Resize resize = f.resize(Collections.singletonList("body"), new TransformNR(), bounds, 1, 1, 2);
		CSG result = resize.process(Collections.singletonList(body)).get(0);
		CSG resizedWorld = transform(result, f.root);
		assertEquals(world.getMinZ(), resizedWorld.getMinZ(), EPS);
		assertEquals(world.getTotalZ() * 2, resizedWorld.getTotalZ(), EPS);
		assertBounds(expected(world, bounds, 1, 1, 2), resizedWorld);
		assertBounds(original, body);
		assertOwnership(f, body, result);
	}

	@Test
	public void selectedBoundsUseModelRootRatherThanStaleDisplayAffine() {
		Fixture f = new Fixture(new TransformNR(18, -9, 27, new RotationNR(17, 23, 41)));
		TransformNR plane = new TransformNR(-4, 8, 3, new RotationNR(13, -29, 11));
		CSG body = f.body("body", new Cube(4, 6, 8).toCSG().movex(3));
		Resize resize = new Resize().setWorkplane(plane);
		resize.setCaDoodleFile(f.file);
		assertBounds(transform(body, plane.inverse().times(f.root)).getBounds(),
				resize.getSellectedBounds(Collections.singletonList(body)));
	}

	@Test
	public void topHandleAnchorsActualBottomBelowAndAcrossWorkplane() {
		for (double rootZ : new double[]{-20, 0, 4}) {
			Fixture f = new Fixture(new TransformNR(13, -7, rootZ));
			CSG body = f.body("body", new Cube(4, 6, 8).toCSG());
			TransformNR plane = new TransformNR(0, 0, 3);
			TransformNR p = plane.inverse().times(f.root);
			CSG before = transform(body, p);
			Bounds bounds = before.getBounds();
			Resize resize = f.resize(Collections.singletonList("body"), plane, bounds, 1, 1, 1.5);
			CSG after = transform(resize.process(Collections.singletonList(body)).get(0), p);
			assertEquals(before.getMinZ(), after.getMinZ(), EPS);
			assertEquals(before.getTotalZ() * 1.5, after.getTotalZ(), EPS);
			assertBounds(expected(before, bounds, 1, 1, 1.5), after);
		}
	}

	@Test
	public void rotatedRootAndWorkplanePreserveLocalLoftDeltaAndReplay() throws Exception {
		Fixture f = new Fixture(new TransformNR(18, -9, 27, new RotationNR(17, 23, 41)));
		TransformNR plane = new TransformNR(-4, 8, 3, new RotationNR(13, -29, 11));
		CSG body = f.body("body", new Cube(4, 6, 8).toCSG().movex(3));
		BezierLoftTransform.initialize(body);
		CSG original = body.clone();
		TransformNR planeFromLocal = plane.inverse().times(f.root);
		Bounds bounds = transform(body, planeFromLocal).getBounds();
		Resize resize = f.resize(Collections.singletonList("body"), plane, bounds, 1.3, 0.7, 1.8);
		CSG result = resize.process(Collections.singletonList(body)).get(0);
		CSG expectedLocal = transform(expected(transform(body, planeFromLocal), bounds, 1.3, 0.7, 1.8),
				planeFromLocal.inverse());
		assertBounds(expectedLocal, result);
		assertBounds(expectedLocal, body.transformed(BezierLoftTransform.get(result)));
		assertBounds(original, body.transformed(BezierLoftTransform.get(body)));
		assertOwnership(f, body, result);
		Gson gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
				.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
		Resize loaded = gson.fromJson(gson.toJson(resize), Resize.class);
		loaded.setCaDoodleFile(f.file);
		assertBounds(expectedLocal, loaded.process(Collections.singletonList(body)).get(0));
	}

	@Test
	public void mixedSelectionUsesEachShapesOwnFrameIncludingNoManipulator() throws Exception {
		Fixture f = new Fixture(new TransformNR(12, -6, 20, new RotationNR(11, 27, 35)));
		TransformNR plane = new TransformNR(3, 4, -2, new RotationNR(7, 13, 19));
		CSG body = f.body("body", new Cube(4).toCSG());
		CSG ordinary = new Cube(6).toCSG().movex(-15).setName("ordinary");
		CSG attached = new Cube(3).toCSG().setName("attached");
		TransformNR otherFrame = new TransformNR(-12, 17, 9, new RotationNR(5, 9, 21));
		Affine affine = new Affine();
		TransformFactory.nrToAffine(otherFrame, affine);
		attached.setManipulator(affine);
		List<CSG> input = Arrays.asList(body, ordinary, attached);
		TransformNR[] frames = {f.root, new TransformNR(), otherFrame};
		CSG envelope = transform(body, plane.inverse().times(f.root)).union(transform(ordinary, plane.inverse()))
				.union(transform(attached, plane.inverse().times(otherFrame)));
		Bounds bounds = envelope.getBounds();
		Resize resize = f.resize(Arrays.asList("body", "ordinary", "attached"), plane, bounds, 1.2, 0.8, 1.6);
		List<CSG> result = resize.process(input);
		for (int i = 0; i < input.size(); i++) {
			TransformNR p = plane.inverse().times(frames[i]);
			assertBounds(expected(transform(input.get(i), p), bounds, 1.2, 0.8, 1.6), transform(result.get(i), p));
		}
		assertOwnership(f, body, result.get(0));
		assertFalse(result.get(1).hasManipulator());
		assertSame(affine, result.get(2).getManipulator());
	}

	@Test
	public void nestedHiddenGroupMembersReceiveScaleOnceInTheirOwnFrames() throws Exception {
		Fixture f = new Fixture(new TransformNR(12, -6, 20, new RotationNR(11, 27, 35)));
		TransformNR plane = new TransformNR(3, 4, -2, new RotationNR(7, 13, 19));
		CSG group = f.body("group", new Cube(20).toCSG());
		group.addIsGroupResult("group");
		CSG nested = f.body("nested", new Cube(8).toCSG());
		nested.addIsGroupResult("nested");
		nested.addGroupMembership("group");
		CSG child = new Cube(2).toCSG().movez(14).setName("child");
		child.addGroupMembership("nested");
		BezierLoftTransform.initialize(child);
		CSG original = child.clone();
		Bounds bounds = transform(group, plane.inverse().times(f.root)).getBounds();
		Resize resize = f.resize(Collections.singletonList("group"), plane, bounds, 1.2, 0.8, 1.6);
		List<CSG> input = Arrays.asList(group, nested, child);
		List<CSG> result = resize.process(input);
		for (int i = 0; i < input.size(); i++) {
			TransformNR p = plane.inverse().times(i == 2 ? new TransformNR() : f.root);
			assertBounds(expected(transform(input.get(i), p), bounds, 1.2, 0.8, 1.6), transform(result.get(i), p));
		}
		assertOwnership(f, nested, result.get(1));
		assertBounds(result.get(2), child.transformed(BezierLoftTransform.get(result.get(2))));
		assertBounds(original, child);
		assertTrue(result.get(2).checkGroupMembership("nested"));
	}

	@Test
	public void ordinaryShapeStillResizesInWorkplane() {
		Fixture f = new Fixture(new TransformNR());
		CSG shape = new Cube(4, 6, 8).toCSG().movez(5).setName("ordinary");
		TransformNR plane = new TransformNR(3, 4, -2, new RotationNR(7, 13, 19));
		Bounds bounds = transform(shape, plane.inverse()).getBounds();
		Resize resize = f.resize(Collections.singletonList("ordinary"), plane, bounds, 1.2, 0.8, 1.6);
		CSG result = resize.process(Collections.singletonList(shape)).get(0);
		assertBounds(expected(transform(shape, plane.inverse()), bounds, 1.2, 0.8, 1.6),
				transform(result, plane.inverse()));
	}

	private static CSG expected(CSG inPlane, Bounds bounds, double x, double y, double z) {
		return inPlane.transformed(new Transform().scale(x, y, z)).movex(bounds.getMin().x * (1 - x))
				.movey(bounds.getMin().y * (1 - y)).movez(bounds.getMin().z * (1 - z));
	}

	private static CSG transform(CSG shape, TransformNR pose) {
		return shape.transformed(TransformFactory.nrToCSG(pose));
	}

	private static void assertOwnership(Fixture f, CSG source, CSG result) throws Exception {
		assertNotSame(source, result);
		assertSame(f.displayRoot, source.getManipulator());
		assertSame(f.displayRoot, result.getManipulator());
		assertEquals(source.getMobileBaseName(), result.getMobileBaseName());
		assertEquals(source.getName(), result.getName());
		verify(f.base, never()).setGlobalToFiducialTransform(any(TransformNR.class));
		verify(f.base, never()).setRobotToFiducialTransform(any(TransformNR.class));
	}

	private static void assertBounds(CSG expected, CSG actual) {
		assertBounds(expected.getBounds(), actual.getBounds());
	}

	private static void assertBounds(Bounds expected, Bounds actual) {
		assertEquals(expected.getMin().x, actual.getMin().x, EPS);
		assertEquals(expected.getMin().y, actual.getMin().y, EPS);
		assertEquals(expected.getMin().z, actual.getMin().z, EPS);
		assertEquals(expected.getMax().x, actual.getMax().x, EPS);
		assertEquals(expected.getMax().y, actual.getMax().y, EPS);
		assertEquals(expected.getMax().z, actual.getMax().z, EPS);
	}

	private static class Fixture {
		final CaDoodleFile file = new CaDoodleFile();
		final MobileBase base = mock(MobileBase.class);
		final Affine displayRoot = new Affine();
		final TransformNR root;

		Fixture(TransformNR root) {
			this.root = root;
			// Deliberately stale display root; resize must read the model pose.
			when(base.getRootListener()).thenReturn(displayRoot);
			when(base.getFiducialToGlobalTransform()).thenReturn(root);
			when(base.getRobotToFiducialTransform()).thenReturn(new TransformNR());
			MobileBaseBuilder builder = mock(MobileBaseBuilder.class);
			when(builder.getMobileBase()).thenReturn(base);
			file.getRobots().put("robot", builder);
		}

		CSG body(String name, CSG geometry) {
			geometry.setName(name);
			geometry.setMobileBaseName("robot");
			geometry.setManipulator(displayRoot);
			return geometry;
		}

		Resize resize(List<String> names, TransformNR plane, Bounds bounds, double x, double y, double z) {
			Resize resize = new Resize().setNames(names).setWorkplane(plane).setResize(
					new TransformNR(0, 0, bounds.getMin().z + bounds.getBounds().z * z),
					new TransformNR(bounds.getMin().x + bounds.getBounds().x * x,
							bounds.getMin().y + bounds.getBounds().y * y, bounds.getMin().z),
					new TransformNR(bounds.getMin().x, bounds.getMin().y, bounds.getMin().z));
			resize.setCaDoodleFile(file);
			return resize;
		}
	}
}
