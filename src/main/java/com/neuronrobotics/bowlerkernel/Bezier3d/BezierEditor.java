package com.neuronrobotics.bowlerkernel.Bezier3d;

import eu.mihosoft.vrl.v3d.loft.BezierLoft;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.Future;
import java.util.concurrent.CopyOnWriteArrayList;
import javafx.event.EventHandler;
import javafx.scene.input.MouseEvent;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;

import com.neuronrobotics.bowlerstudio.BowlerKernel;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import javafx.application.Platform;
import javafx.scene.transform.Affine;
import com.neuronrobotics.bowlerstudio.scripting.ScriptingEngine;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.InvalidRemoteException;
import org.eclipse.jgit.api.errors.TransportException;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cylinder;
import eu.mihosoft.vrl.v3d.Extrude;
import eu.mihosoft.vrl.v3d.MissingManipulatorException;
import eu.mihosoft.vrl.v3d.Plane;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import javafx.scene.shape.Line;

public class BezierEditor {
	File cachejson;
	TransformNR end = new TransformNR();
	TransformNR cp1 = new TransformNR();
	TransformNR cp2 = new TransformNR();
	TransformNR strt = new TransformNR();
	private volatile ArrayList<CSG> partsInternal = null;
	CSG displayPart = new Cylinder(5, 0, 20, 10).toCSG().toZMax().roty(-90);

	private CartesianManipulator endManip;
	CartesianManipulator cp1Manip;
	CartesianManipulator cp2Manip;
	private CartesianManipulator start;
	private BezierPersistence database;
	private static final String CONTACT_FRAMES = "contact frame rotations";
	private static final ThreadLocal<Boolean> transientUpdate = ThreadLocal.withInitial(() -> false);
	private Optional<BezierContactFrames> contactFrames = Optional.empty();
	boolean updating = false;
	private String url;
	private String gitfile;
	public enum GeometryState {
		UNCONFIGURED, PENDING, READY, INVALID
	}
	private volatile GeometryState geometryState = GeometryState.UNCONFIGURED;
	private Polygon firstProfile, secondProfile;
	private volatile BezierLoft prepared;
	private volatile Throwable geometryFailure;
	private final ExecutorService geometryWorker = Executors.newSingleThreadExecutor(r -> {
		Thread thread = new Thread(r, "bezier-geometry");
		thread.setDaemon(true);
		return thread;
	});
	private final AtomicLong generation = new AtomicLong();
	private volatile Future<?> geometryTask;
	private int sectionCount;
	private double displayThickness = BezierLoft.DEFAULT_DISPLAY_THICKNESS;
	private final List<Runnable> refreshListeners = new CopyOnWriteArrayList<>();
	private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
		Thread thread = new Thread(r, "bezier-save");
		thread.setDaemon(true);
		return thread;
	});
	private Future<?> latestSave;
	private final Runnable startSaveListener = () -> save();
	private final EventHandler<MouseEvent> startMoveListener = e -> update();
	private ArrayList<BezierEditor> nextBez = new ArrayList<>();
	private Line cp1Line = new Line();
	private Line cp2Line = new Line();
	private Affine cp1LinePose = new Affine();
	private Affine cp2LinePose = new Affine();

	public BezierEditor(String URL, String file, int numPoints)
			throws InvalidRemoteException, TransportException, GitAPIException, IOException {
		this(ScriptingEngine.fileFromGit(URL, file), numPoints);
		url = URL;
		gitfile = file;
	}

	public BezierEditor(File data, int numPoints) {
		cachejson = data;
		database = new BezierPersistence(data);
		sectionCount = database.count(numPoints);
		if (database.has(CONTACT_FRAMES))
			contactFrames = Optional.of(BezierContactFrames.read(database.read(CONTACT_FRAMES, 18)));
		loadPoint("end point", end, 100, 100, 100);
		loadPoint("control one", cp1, 50, -50, 50);
		loadPoint("control two", cp2, 0, 50, -50);
		loadPoint("start point", strt, 0, 0, 0);
		if (database.has("profile first") != database.has("profile second"))
			throw new IllegalArgumentException("Both endpoint profiles are required");
		if (database.has("profile first")) {
			firstProfile = database.profile("profile first");
			secondProfile = database.profile("profile second");
		}
		if (database.has("display thickness"))
			displayThickness = database.read("display thickness", 1)[0];
		validateThickness(displayThickness);

		endManip = new CartesianManipulator(end);
		cp1Manip = new CartesianManipulator(cp1);

		cp2Manip = new CartesianManipulator(cp2);
		endManip.addDependant(cp2Manip);
		setStartManip(new CartesianManipulator(strt));

		endManip.addSaveListener(() -> {
			save();
		});
		endManip.addEventListener(e -> {
			update();
		});

		cp1Manip.addSaveListener(() -> {
			save();
		});
		cp1Manip.addEventListener(e -> {
			update();
		});

		cp2Manip.addSaveListener(() -> {
			save();
		});
		cp2Manip.addEventListener(e -> {
			update();
		});
		ArrayList<CSG> parts = new ArrayList<>();
		for (int i = 0; i < sectionCount; i++) {
			CSG part = displayPart.clone();
			parts.add(part);
		}
		setPartsInternal(parts);
		cp1Line.setStrokeWidth(5);
		cp2Line.setStrokeWidth(5);

		cp2Line.getTransforms().addAll(endManip.manipulationMatrix, cp2LinePose);
		update();
	}

	private void loadPoint(String key, TransformNR point, double x, double y, double z) {
		double[] xyz = database.has(key) ? database.read(key, 3) : new double[]{x, y, z};
		point.setX(xyz[0]);
		point.setY(xyz[1]);
		point.setZ(xyz[2]);
	}

	public BezierEditor(File data, int count, Polygon first, Polygon second) {
		this(data, count);
		setProfiles(first, second);
	}

	public synchronized void setProfiles(Polygon first, Polygon second) {
		if (first == null || second == null)
			throw new IllegalArgumentException("Both profiles are required");
		if (!hasProfiles())
			sectionCount = getNumParts();
		firstProfile = first.clone();
		secondProfile = second.clone();
		update();
		save();
	}

	public boolean hasProfiles() {
		return firstProfile != null;
	}

	public Polygon getFirstProfile() {
		if (!hasProfiles())
			throw new IllegalStateException("Profiles are not configured");
		return firstProfile.clone();
	}

	public Polygon getSecondProfile() {
		if (!hasProfiles())
			throw new IllegalStateException("Profiles are not configured");
		return secondProfile.clone();
	}

	public GeometryState getGeometryState() {
		return geometryState;
	}

	public double getArcLength() {
		synchronized (generation) {
			requireGeometry();
			return prepared.getArcLength();
		}
	}

	public Throwable getGeometryFailure() {
		synchronized (generation) {
			if (geometryState != GeometryState.INVALID)
				throw new IllegalStateException("Geometry is not invalid");
			return geometryFailure;
		}
	}

	public int getSectionCount() {
		return firstProfile == null ? getNumParts() : sectionCount;
	}

	/** Reads the persisted count without constructing editor nodes. */
	public static int readSectionCount(File file, int fallback) {
		return new BezierPersistence(file).count(fallback);
	}

	public synchronized void setSectionCount(int count) {
		if (count < 2)
			throw new IllegalArgumentException("Section count must be >= 2");
		sectionCount = count;
		if (!hasProfiles()) {
			ArrayList<CSG> parts = new ArrayList<>();
			for (int i = 0; i < count; i++)
				parts.add(displayPart.clone());
			setPartsInternal(parts);
			notifyRefresh();
		} else
			update();
		save();
	}

	public double getDisplayThickness() {
		return displayThickness;
	}

	private static void validateThickness(double value) {
		if (!Double.isFinite(value) || value <= Plane.getEPSILON())
			throw new IllegalArgumentException("Display thickness must exceed model resolution");
	}

	public synchronized void setDisplayThickness(double value) {
		validateThickness(value);
		displayThickness = value;
		update();
		save();
	}

	public void addRefreshListener(Runnable listener) {
		refreshListeners.add(Objects.requireNonNull(listener));
	}

	public void removeRefreshListener(Runnable listener) {
		refreshListeners.remove(listener);
	}

	private void notifyRefresh() {
		for (Runnable listener : refreshListeners)
			listener.run();
	}

	private static Vector3d point(CartesianManipulator m) {
		return new Vector3d(m.getX(), m.getY(), m.getZ());
	}

	private void requireGeometry() {
		if (geometryState != GeometryState.READY)
			throw new IllegalStateException("Bezier geometry is " + geometryState, geometryFailure);
	}

	/** Manufacturing solid; preview skeleton metadata is never propagated. */
	public CSG getLoft() throws Throwable {
		final BezierLoft current;
		final long version;
		synchronized (generation) {
			requireGeometry();
			current = prepared;
			version = generation.get();
		}
		CSG result = current.toCSG();
		if (generation.get() != version)
			throw new IllegalStateException("Curve changed during loft generation");
		return result;
	}

	public CSG toCSG() throws Throwable {
		return getLoft();
	}

	public void awaitGeometry() throws Exception {
		Future<?> task = geometryTask;
		if (task != null)
			task.get();
	}

	private void refreshGeometry() {
		final long version;
		synchronized (generation) {
			version = generation.incrementAndGet();
			prepared = null;
			geometryFailure = null;
			geometryState = GeometryState.PENDING;
		}
		final Polygon first = firstProfile.clone(), second = secondProfile.clone();
		final Vector3d p0 = point(start), p1 = point(cp1Manip), p2 = point(cp2Manip), p3 = point(endManip);
		final int count = sectionCount;
		final double thickness = displayThickness;
		hidePreview(version);
		geometryTask = geometryWorker.submit(() -> {
			if (generation.get() != version)
				return;
			try {
				final BezierLoft result = BezierLoft.prepare(first, second, p0, p1, p2, p3, count, thickness);
				synchronized (generation) {
					if (generation.get() != version)
						return;
					prepared = result;
					geometryFailure = null;
					geometryState = GeometryState.READY;
				}
				Platform.runLater(() -> {
					if (applyPreparedGeometry(result, version))
						notifyRefresh();
				});
			} catch (Throwable failure) {
				synchronized (generation) {
					if (generation.get() != version)
						return;
					geometryFailure = failure;
					prepared = null;
					geometryState = GeometryState.INVALID;
				}
				Platform.runLater(() -> {
					if (generation.get() == version)
						notifyRefresh();
				});
			}
		});
	}

	private synchronized boolean applyPreparedGeometry(BezierLoft result, long version) {
		if (generation.get() != version)
			return false;
		List<CSG> sections = result.getDisplaySections();
		List<Transform> frames = result.getTransforms();
		if (partsInternal.size() != sections.size())
			installParts(new ArrayList<>(sections));
		try {
			for (int i = 0; i < sections.size(); i++) {
				CSG target = partsInternal.get(i), section = sections.get(i);
				target.setVertices(section.getVertices().clone());
				target.setTriangles(section.getTriangles().clone());
				target.setVolume(section.getVolume());
				target.setSurfaceArea(section.getSurfaceArea());
				TransformFactory.nrToAffine(TransformFactory.csgToNR(frames.get(i)), target.getManipulator());
				if (target.getCurrentMeshView() != null) {
					target.getCurrentMeshView().setMesh(target.newMesh().getMesh());
					target.getCurrentMeshView().setVisible(true);
				}
			}
		} catch (Exception e) {
			throw new IllegalStateException("Cannot refresh section mesh", e);
		}
		return true;
	}

	private void hidePreview(long version) {
		final ArrayList<CSG> targets = new ArrayList<>(partsInternal);
		Platform.runLater(() -> {
			if (generation.get() != version)
				return;
			for (CSG target : targets)
				target.getMesh().setVisible(false);
		});
	}

	public ArrayList<CSG> getCSG() {

		ArrayList<CSG> back = new ArrayList<>();
		back.addAll(getEndManip().get());
		back.addAll(cp1Manip.get());
		back.addAll(cp2Manip.get());
		back.addAll(getStartManip().get());
		back.addAll(getPartsInternal());

		return back;
	}

	public ArrayList<Object> get() {

		ArrayList<Object> back = new ArrayList<>();
		back.addAll(getCSG());
		back.add(cp2Line);
		back.add(cp1Line);

		return back;
	}

	public synchronized void update() {
		if (updating) {
			return;
		}
		updating = true;
		try {
			if (firstProfile != null)
				refreshGeometry();
			ArrayList<Transform> transforms = firstProfile != null ? new ArrayList<>() : transforms();
			for (int i = 0; i < transforms.size(); i++) {
				TransformNR nr = TransformFactory.csgToNR(transforms.get(i));
				Affine partsGetGetManipulator;
				try {
					partsGetGetManipulator = getPartsInternal().get(i).getManipulator();
					BowlerKernel.runLater(() -> {
						TransformFactory.nrToAffine(nr, partsGetGetManipulator);
					});
				} catch (MissingManipulatorException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}

			}

			updateLines(start, cp1Manip, cp1Line, cp1LinePose);

			TransformNR endVector = updateLines(endManip, cp2Manip, cp2Line, cp2LinePose);
			if (!endManip.isMoving())
				for (BezierEditor b : nextBez) {
					CartesianManipulator m = b.cp1Manip;
					CartesianManipulator p = endManip;

					double cp1XDiff = m.getX() - p.getX();
					double cp1Ydiff = m.getY() - p.getY();
					double cp1ZDiff = m.getZ() - p.getZ();
					double distCP1 = Math.sqrt(Math.pow(cp1XDiff, 2) + Math.pow(cp1Ydiff, 2) + Math.pow(cp1ZDiff, 2));
					TransformNR vect = endVector.times(new TransformNR(0, distCP1, 0, new RotationNR()));
					double newX = vect.getX() + p.getX();
					double newY = vect.getY() + p.getY();
					double newZ = vect.getZ() + p.getZ();
					m.set(newX, newY, newZ);

				}

		} finally {
			updating = false;
		}
	}

	private TransformNR updateLines(CartesianManipulator m, CartesianManipulator p, Line l, Affine poseAF) {
		double cp1XDiff = m.getX() - p.getX();
		double cp1Ydiff = m.getY() - p.getY();
		double cp1ZDiff = m.getZ() - p.getZ();
		TransformNR vect = new TransformNR(cp1XDiff, cp1Ydiff, cp1ZDiff, new RotationNR());

		double distCP1 = Math.sqrt(Math.pow(cp1XDiff, 2) + Math.pow(cp1Ydiff, 2) + Math.pow(cp1ZDiff, 2));
		double xyRot = Math.toDegrees(Math.atan2(cp1Ydiff, cp1XDiff)) - 90;

		TransformNR az = new TransformNR(0, 0, 0, new RotationNR(0, -xyRot, 0));
		TransformNR reoriented = az.times(vect);
		// com.neuronrobotics.sdk.common.Log.error("CP1 "+reoriented.getX()+"
		// "+reoriented.getY()+"
		// "+reoriented.getZ());
		double xzRot = Math.toDegrees(Math.atan2(reoriented.getZ(), reoriented.getY()));

		TransformNR pose = new TransformNR(0, 0, 0, new RotationNR(xzRot, xyRot, 0));

		Platform.runLater(() -> {
			TransformFactory.nrToAffine(pose, poseAF);

			l.setStartX(0);
			l.setStartY(0);
			l.setEndY(-distCP1);
			l.setEndX(0);
		});
		return pose;
	}

	public void setEnd(double newX, double newY, double newZ) {
		endManip.set(newX, newY, newZ);
		save();
	}

	public void setStart(double newX, double newY, double newZ) {
		getStartManip().set(newX, newY, newZ);
		save();

	}

	public synchronized Optional<BezierContactFrames> getContactFrames() {
		return contactFrames;
	}

	/** Saves endpoints, controls and their reference rotations as one coherent snapshot. */
	public synchronized void commitCurve(Vector3d first, Vector3d control1, Vector3d control2, Vector3d last,
			Optional<BezierContactFrames> frames) {
		Objects.requireNonNull(frames, "contact frames");
		validatePoints(first, control1, control2, last);
		boolean wasUpdating = updating;
		updating = true;
		try {
			start.set(first.x, first.y, first.z);
			endManip.set(last.x, last.y, last.z);
			cp1Manip.set(control1.x, control1.y, control1.z);
			cp2Manip.set(control2.x, control2.y, control2.z);
			contactFrames = frames;
		} finally {
			updating = wasUpdating;
		}
		try {
			if (!wasUpdating)
				update();
		} finally {
			save();
		}
	}

	/** Commits both controls as one persistence snapshot; leaves geometry generation to the caller. */
	public synchronized void commitControlPoints(Vector3d first, Vector3d second) {
		validatePoints(first, second);
		cp1Manip.set(first.x, first.y, first.z);
		cp2Manip.set(second.x, second.y, second.z);
		save();
	}

	private static void validatePoints(Vector3d... points) {
		for (Vector3d point : points) {
			Objects.requireNonNull(point, "curve point");
			if (!Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z))
				throw new IllegalArgumentException("Curve points must be finite");
		}
	}

	public void setCP1(double newX, double newY, double newZ) {
		cp1Manip.set(newX, newY, newZ);
		save();

	}

	public void setCP2(double newX, double newY, double newZ) {
		cp2Manip.set(newX, newY, newZ);
		save();
	}

	public void setStart(Vector3d point) {
		this.setStart(point.x, point.y, point.z);
	}

	public void setCP1(Vector3d point) {
		this.setCP1(point.x, point.y, point.z);
	}

	public void setCP2(Vector3d point) {
		this.setCP2(point.x, point.y, point.z);
	}

	public void setEnd(Vector3d point) {
		this.setEnd(point.x, point.y, point.z);
	}

	public synchronized ArrayList<Transform> transforms() {
		if (firstProfile != null) {
			synchronized (generation) {
				requireGeometry();
				return new ArrayList<>(prepared.getTransforms());
			}
		}
		ArrayList<Transform> tf = Extrude.bezierToTransforms(
				new Vector3d(cp1Manip.getX() - getStartManip().getX(), cp1Manip.getY() - getStartManip().getY(),
						cp1Manip.getZ() - getStartManip().getZ()), // Control point one
				new Vector3d(cp2Manip.getX() - getStartManip().getX(), cp2Manip.getY() - getStartManip().getY(),
						cp2Manip.getZ() - getStartManip().getZ()), // Control point two
				new Vector3d(getEndManip().getX() - getStartManip().getX(),
						getEndManip().getY() - getStartManip().getY(), getEndManip().getZ() - getStartManip().getZ()), // Endpoint
				getNumParts()// Iterations
		);

		for (int i = 0; i < tf.size(); i++) {
			tf.set(i, tf.get(i).movex(getStartManip().getX()).movey(getStartManip().getY())
					.movez(getStartManip().getZ()));
		}
		return tf;
	}

	private int getNumParts() {
		return getPartsInternal().size();
	}

	/** History navigation repositions editors without changing their persistent control configuration. */
	public static <T> T withoutPersistence(Supplier<T> update) {
		boolean previous = transientUpdate.get();
		transientUpdate.set(true);
		try {
			return update.get();
		} finally {
			if (previous)
				transientUpdate.set(true);
			else
				transientUpdate.remove();
		}
	}

	public synchronized void save() {
		if (transientUpdate.get())
			return;
		if (contactFrames.isPresent())
			database.put(CONTACT_FRAMES, contactFrames.get().snapshot());
		else
			database.remove(CONTACT_FRAMES);
		database.put("control one", cp1Manip.getX(), cp1Manip.getY(), cp1Manip.getZ());
		database.put("control two", cp2Manip.getX(), cp2Manip.getY(), cp2Manip.getZ());
		database.put("end point", endManip.getX(), endManip.getY(), endManip.getZ());
		database.put("start point", start.getX(), start.getY(), start.getZ());
		database.put("number of points", firstProfile == null ? getNumParts() : sectionCount);
		database.put("display thickness", displayThickness);
		if (firstProfile != null) {
			database.profile("profile first", firstProfile);
			database.profile("profile second", secondProfile);
		} else {
			database.remove("profile first");
			database.remove("profile second");
		}
		final String snapshot = database.snapshot();
		final String saveUrl = url, savePath = gitfile;
		latestSave = writer.submit(() -> {
			try {
				if (saveUrl != null) {
					ScriptingEngine.pushCodeToGit(saveUrl, ScriptingEngine.getFullBranch(saveUrl), savePath, snapshot,
							"Saving Bezier");
				} else {
					File parent = cachejson.getAbsoluteFile().getParentFile();
					Files.createDirectories(parent.toPath());
					Files.write(cachejson.toPath(), snapshot.getBytes(StandardCharsets.UTF_8));
				}
			} catch (Exception e) {
				IllegalStateException failure = new IllegalStateException("Cannot save Bezier", e);
				failure.printStackTrace();
				throw failure;
			}
		});
		for (BezierEditor b : nextBez)
			b.save();
	}

	public void awaitSaves() throws Exception {
		Future<?> pending;
		synchronized (this) {
			pending = latestSave;
		}
		if (pending != null)
			pending.get();
	}

	public synchronized Vector3d getStartPoint() {
		return new Vector3d(start.getX(), start.getY(), start.getZ());
	}

	public synchronized Vector3d getControlOne() {
		return new Vector3d(cp1Manip.getX(), cp1Manip.getY(), cp1Manip.getZ());
	}

	public synchronized Vector3d getControlTwo() {
		return new Vector3d(cp2Manip.getX(), cp2Manip.getY(), cp2Manip.getZ());
	}

	public synchronized Vector3d getEndPoint() {
		return new Vector3d(endManip.getX(), endManip.getY(), endManip.getZ());
	}

	public CartesianManipulator getEndManip() {
		return endManip;
	}

	// private void setEndManip(CartesianManipulator endManip) {
	// this.endManip = endManip;
	// }
	public CartesianManipulator getStartManip() {
		return start;
	}

	public synchronized void setStartManip(CartesianManipulator start) {
		if (this.start != null) {
			this.start.removeSaveListener(startSaveListener);
			this.start.removeEventListener(startMoveListener);
			this.start.removeDependant(cp1Manip);
		}
		this.start = start;
		start.addSaveListener(startSaveListener);
		start.addEventListener(startMoveListener);
		start.addDependant(cp1Manip);
		Platform.runLater(() -> {
			synchronized (BezierEditor.this) {
				if (this.start != start)
					return;
				cp1Line.getTransforms().clear();
				cp1Line.getTransforms().addAll(start.manipulationMatrix, cp1LinePose);
			}
		});

	}

	public synchronized void addBezierToTheEnd(BezierEditor b) {
		nextBez.add(b);
		b.setStartManip(endManip);
		b.update();
	}

	public ArrayList<CSG> getPartsInternal() {
		return partsInternal;
	}

	public synchronized void setPartsInternal(ArrayList<CSG> partsInternal) {
		installParts(partsInternal);
		update();
	}

	private void installParts(ArrayList<CSG> partsInternal) {
		this.partsInternal = partsInternal;
		for (int i = 0; i < partsInternal.size(); i++) {
			partsInternal.get(i).setManipulator(new Affine());
			partsInternal.get(i).setMfg(incoming -> null);
			partsInternal.get(i).getStorage().set("skeleton", true);
		}
	}
}
