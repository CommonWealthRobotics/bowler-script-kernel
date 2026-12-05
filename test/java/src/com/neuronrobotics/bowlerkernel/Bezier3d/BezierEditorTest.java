package com.neuronrobotics.bowlerkernel.Bezier3d;

import org.junit.*;
import static org.junit.Assert.*;
import javafx.application.Platform;
import eu.mihosoft.vrl.v3d.*;
import java.io.File;
import java.util.concurrent.*;

public class BezierEditorTest {
	@Test
	public void sharedStartCanBeAttachedDuringAHandleEvent() throws Throwable {
		File firstFile = BezierPersistenceTest.file(), secondFile = BezierPersistenceTest.file();
		firstFile.delete();
		secondFile.delete();
		BezierEditor first = editor(firstFile), second = editor(secondFile);
		fx(() -> {
			first.getEndManip().addEventListener(event -> second.setStartManip(first.getEndManip()));
			first.setEnd(1, 2, 3);
			first.setEnd(4, 5, 6);
		});
		assertSame(first.getEndManip(), second.getStartManip());
		assertEquals(4, second.getStartManip().getX(), 0);
		first.awaitSaves();
	}

	@Test
	public void tinyProfilesRemainVisibleAndRefreshCachedBounds() throws Throwable {
		File file = BezierPersistenceTest.file();
		file.delete();
		BezierEditor e = editor(file);
		CSG preview = e.getPartsInternal().get(1);
		preview.getBounds();
		Polygon tiny = profile(0.00001);
		fx(() -> {
			e.setStart(0, 0, 0);
			e.setCP1(0, 0, 10);
			e.setCP2(0, 0, 20);
			e.setEnd(0, 0, 30);
			e.setProfiles(tiny, tiny);
		});
		e.awaitGeometry();
		fx(() -> {
		});
		assertEquals(BezierEditor.GeometryState.READY, e.getGeometryState());
		assertSame(preview, e.getPartsInternal().get(1));
		assertEquals(30, e.getArcLength(), 1e-9);
		assertTrue("The display extrusion must retain its tiny profile", preview.getTriCount() > 0);
		assertEquals(0.00001, preview.getTotalX(), 1e-10);
		assertEquals(0.1, preview.getTotalZ(), 1e-10);
		e.awaitSaves();
	}

	@BeforeClass
	public static void toolkit() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		try {
			Platform.startup(started::countDown);
		} catch (IllegalStateException e) {
			started.countDown();
		}
		assertTrue(started.await(30, TimeUnit.SECONDS));
	}

	private static void fx(Runnable action) throws Exception {
		FutureTask<Void> task = new FutureTask<>(action, null);
		Platform.runLater(task);
		task.get(60, TimeUnit.SECONDS);
	}

	private static Polygon profile(double size) throws Exception {
		return Polygon.fromPoints(new Vector3d(10, 20, 0), new Vector3d(10 + size, 20, 0),
				new Vector3d(10 + size, 20 + size, 0), new Vector3d(10, 20 + size, 0));
	}

	private static BezierEditor editor(File file) throws Exception {
		final BezierEditor[] holder = new BezierEditor[1];
		fx(() -> holder[0] = new BezierEditor(file, 3));
		return holder[0];
	}

	@Test
	public void profilesPersistPreviewRetainsIdentityAndLatestCurveInvalidates() throws Throwable {
		File file = BezierPersistenceTest.file();
		file.delete();
		BezierEditor e = editor(file);
		Polygon first = profile(4), second = profile(8);
		java.util.concurrent.atomic.AtomicInteger refreshes = new java.util.concurrent.atomic.AtomicInteger();
		e.addRefreshListener(refreshes::incrementAndGet);
		fx(() -> {
			e.setStart(0, 0, 0);
			e.setCP1(0, 0, 10);
			e.setCP2(0, 0, 20);
			e.setEnd(0, 0, 30);
			e.setProfiles(first, second);
			e.setDisplayThickness(0.2);
		});
		e.awaitGeometry();
		fx(() -> {
		});
		assertEquals(BezierEditor.GeometryState.READY, e.getGeometryState());
		CSG station = e.getPartsInternal().get(1);
		javafx.scene.transform.Affine pose = station.getManipulator();
		final javafx.scene.shape.MeshView[] mesh = new javafx.scene.shape.MeshView[1];
		fx(() -> mesh[0] = station.getMesh());
		assertEquals(15, e.getCSG().size());
		assertTrue(station.isWireFrame());
		assertNull(station.prepMfg());
		CSG finalSolid = e.getLoft();
		assertFalse(finalSolid.getPolygons().isEmpty());
		assertFalse(finalSolid.isWireFrame());
		assertSame(finalSolid, finalSolid.prepMfg());
		int beforeMove = refreshes.get();
		fx(() -> e.setCP1(3, 0, 10));
		e.awaitGeometry();
		fx(() -> {
		});
		assertSame(station, e.getPartsInternal().get(1));
		assertSame(mesh[0], station.getCurrentMeshView());
		assertSame(pose, station.getManipulator());
		assertTrue(pose.getTx() > 0);
		Transform frame = e.transforms().get(1);
		Vector3d tangent = new Vector3d(0, 0, 1).transformed(frame).minus(new Vector3d(0, 0, 0).transformed(frame));
		javafx.geometry.Point3D displayedNormal = pose.deltaTransform(0, 0, 1);
		assertEquals(tangent.x, displayedNormal.getX(), 1e-10);
		assertEquals(tangent.y, displayedNormal.getY(), 1e-10);
		assertEquals(tangent.z, displayedNormal.getZ(), 1e-10);
		assertTrue("Listeners must observe geometry changes even when the section count is unchanged",
				refreshes.get() > beforeMove);
		assertEquals(10, first.getVertices().get(0).pos.x, 0);
		e.save();
		e.awaitSaves();
		BezierEditor reloaded = editor(file);
		reloaded.awaitGeometry();
		fx(() -> {
		});
		assertTrue(reloaded.hasProfiles());
		assertEquals(3, reloaded.getSectionCount());
		assertEquals(0.2, reloaded.getDisplayThickness(), 0);
		assertEquals(3, reloaded.cp1Manip.getX(), 0);
		assertEquals(10, reloaded.getFirstProfile().getVertices().get(0).pos.x, 0);
		fx(() -> e.setSectionCount(5));
		e.awaitGeometry();
		fx(() -> {
		});
		assertEquals(5, e.getPartsInternal().size());
		assertEquals(17, e.getCSG().size());
		e.awaitSaves();
		assertEquals(5, editor(file).getSectionCount());
		fx(() -> {
			e.setStart(0, 0, 0);
			e.setCP1(0, 0, 0);
			e.setCP2(0, 0, 0);
			e.setEnd(0, 0, 0);
		});
		e.awaitGeometry();
		fx(() -> {
		});
		assertEquals(BezierEditor.GeometryState.INVALID, e.getGeometryState());
		assertNotNull(e.getGeometryFailure());
		try {
			e.getLoft();
			fail("Invalid latest curve must not return previous solid");
		} catch (IllegalStateException expected) {
		}
		assertFalse(e.updating);
		fx(() -> {
			e.setCP1(0, 0, 10);
			e.setCP2(0, 0, 20);
			e.setEnd(0, 0, 30);
		});
		e.awaitGeometry();
		assertEquals(BezierEditor.GeometryState.READY, e.getGeometryState());
		e.awaitSaves();
	}

	@Test
	public void legacyCountAndMalformedDocument() throws Exception {
		File file = BezierPersistenceTest.file();
		java.nio.file.Files.write(file.toPath(),
				("{\"extension\":42,\"bezier\":{" + "\"start point\":[1,2,3],\"control one\":[4,5,6],"
						+ "\"control two\":[7,8,9],\"end point\":[10,11,12],\"number of points\":[5]}}")
						.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		BezierEditor e = editor(file);
		assertFalse(e.hasProfiles());
		assertEquals(5, e.getSectionCount());
		assertEquals(BezierEditor.GeometryState.UNCONFIGURED, e.getGeometryState());
		assertEquals(1, e.getStartManip().getX(), 0);
		e.save();
		e.awaitSaves();
		assertTrue(new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8)
				.contains("extension"));
		java.nio.file.Files.write(file.toPath(),
				"{\"bezier\":{\"profile first\":[1,2,3]}}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
		try {
			new BezierEditor(file, 3);
			fail("Malformed profile must fail");
		} catch (IllegalArgumentException expected) {
		}
	}

	@Test
	public void orderedSavesAndSharedHandleListeners() throws Throwable {
		File file = BezierPersistenceTest.file();
		file.delete();
		File other = BezierPersistenceTest.file();
		other.delete();
		BezierEditor a = editor(file), b = editor(other);
		final int[] calls = {0};
		fx(() -> {
			a.getEndManip().addEventListener(event -> calls[0]++);
			a.addBezierToTheEnd(b);
			for (int i = 0; i < 12; i++)
				a.setEnd(i, 2, 3);
		});
		a.awaitSaves();
		b.awaitSaves();
		assertTrue(calls[0] > 0);
		assertSame(a.getEndManip(), b.getStartManip());
		BezierEditor loaded = editor(file);
		assertEquals(11, loaded.getEndManip().getX(), 0);
		assertEquals(3, loaded.getSectionCount());
	}
}
