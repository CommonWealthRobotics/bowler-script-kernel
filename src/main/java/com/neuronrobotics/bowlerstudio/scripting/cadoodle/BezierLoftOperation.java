package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.manifold3d.CSGManifold3d;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Plane;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Slice;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.loft.BezierLoft;

/** Adds solid and hole lofts between two named objects' contact slices. */
public class BezierLoftOperation extends AbstractAddFrom {
	private enum ContactState {
		UNCONFIGURED, CONFIGURED
	}
	@Expose
	private ContactState firstState = ContactState.UNCONFIGURED;
	@Expose
	private ContactState secondState = ContactState.UNCONFIGURED;
	@Expose
	private String object1;
	@Expose
	private String object2;
	@Expose
	private TransformNR contact1 = new TransformNR();
	@Expose
	private TransformNR contact2 = new TransformNR();
	@Expose
	private int sectionCount = 12;
	private transient Optional<BezierEditor> editor = Optional.empty();
	private transient Optional<File> editorFile = Optional.empty();

	public BezierLoftOperation setFirst(String objectName, TransformNR contactPlane) {
		object1 = requireName(objectName);
		contact1 = Objects.requireNonNull(contactPlane, "contactPlane").copy();
		firstState = ContactState.CONFIGURED;
		return this;
	}

	public BezierLoftOperation setSecond(String objectName, TransformNR contactPlane) {
		object2 = requireName(objectName);
		contact2 = Objects.requireNonNull(contactPlane, "contactPlane").copy();
		secondState = ContactState.CONFIGURED;
		return this;
	}

	public String getObject1() {
		requireConfigured(firstState);
		return object1;
	}

	public String getObject2() {
		requireConfigured(secondState);
		return object2;
	}

	public TransformNR getContact1() {
		requireConfigured(firstState);
		return contact1.copy();
	}

	public TransformNR getContact2() {
		requireConfigured(secondState);
		return contact2.copy();
	}

	public BezierLoftOperation setSectionCount(int count) {
		if (count < 2)
			throw new IllegalArgumentException("At least two sections are required");
		sectionCount = count;
		if (editor.isPresent())
			editor.get().setSectionCount(count);
		return this;
	}

	/** Available after the first successful contact-slice initialization. */
	public Optional<BezierEditor> getEditor() {
		return editor;
	}

	public Optional<BezierEditor> getBezierEditor() {
		return getEditor();
	}

	@Override
	public String getType() {
		return "BezierLoft";
	}

	@Override
	public File getFile() {
		if (getCaDoodleFile() == null || getCaDoodleFile().getSelf() == null)
			throw new IllegalStateException("Bezier loft requires a saved CaDoodle file");
		return new File(getCaDoodleFile().getSelf().getAbsoluteFile().getParentFile(), getName() + ".bez");
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		CSG first = find(incoming, getObject1()), second = find(incoming, getObject2());
		try {
			Transform firstPlane = TransformFactory.nrToCSG(contact1);
			Transform secondPlane = TransformFactory.nrToCSG(contact2);
			List<Polygon> firstSlice = slice(first, firstPlane), secondSlice = slice(second, secondPlane);
			Vector3d firstCenter = Sweep.getBounds(firstSlice).getCenter();
			Vector3d secondCenter = Sweep.getBounds(secondSlice).getCenter();
			List<BezierLoftContours.Pair> pairs = BezierLoftContours.pair(center(firstSlice, firstCenter),
					center(secondSlice, secondCenter),
					new Transform().apply(firstPlane).translate(firstCenter.x, firstCenter.y, firstCenter.z),
					new Transform().apply(secondPlane).translate(secondCenter.x, secondCenter.y, secondCenter.z));
			Vector3d start = firstCenter.transformed(firstPlane), end = secondCenter.transformed(secondPlane);
			initializeEditor(start, end, firstPlane, secondPlane);
			nameIndex = 0;
			na.clear();
			List<CSG> result = new ArrayList<>(incoming);
			for (int i = 0; i < pairs.size(); i++) {
				String outputName = getOrderedName();
				result.add(generate(pairs.get(i), first, firstPlane, secondPlane, outputName, i));
			}
			return result;
		} catch (RuntimeException e) {
			throw e;
		} catch (Throwable e) {
			if (e instanceof Error)
				throw (Error) e;
			throw new IllegalStateException("Cannot generate Bezier loft " + getName(), e);
		}
	}

	private CSG generate(BezierLoftContours.Pair pair, CSG source, Transform firstPlane, Transform secondPlane,
			String outputName, int index) throws Throwable {
		BezierEditor curve = editor.get();
		CSG result = BezierLoft.prepare(pair.first, pair.second, curve.getStartPoint(), curve.getControlOne(),
				curve.getControlTwo(), curve.getEndPoint(), curve.getSectionCount(), curve.getDisplayThickness(),
				firstPlane, secondPlane).toCSG();
		result.setName(outputName).setUserDefinedName("loft_" + (index + 1)).setColor(source.getColor())
				.setIsHole(pair.hole);
		result.setRegenerate(previous -> {
			try {
				return generate(pair, source, firstPlane, secondPlane, outputName, index);
			} catch (RuntimeException e) {
				throw e;
			} catch (Throwable e) {
				if (e instanceof Error)
					throw (Error) e;
				throw new IllegalStateException("Cannot regenerate Bezier loft " + outputName, e);
			}
		});
		Vector3d origin = new Vector3d(0, 0, 0).transformed(firstPlane);
		Vector3d shift = curve.getStartPoint().minus(origin);
		MoveCenter.set(getName(), result, new Transform().translate(shift).apply(firstPlane));
		return result;
	}

	private void initializeEditor(Vector3d start, Vector3d end, Transform firstPlane, Transform secondPlane)
			throws Exception {
		File data = getFile();
		boolean reuse = editor.isPresent() && editorFile.isPresent() && editorFile.get().equals(data);
		boolean existing = data.exists() || reuse;
		BezierEditor curve = reuse ? editor.get() : new BezierEditor(data, sectionCount);
		if (!existing && editor.isPresent()) {
			BezierEditor previous = editor.get();
			previous.awaitSaves();
			curve.setStart(previous.getStartPoint());
			curve.setEnd(previous.getEndPoint());
			curve.setCP1(previous.getControlOne());
			curve.setCP2(previous.getControlTwo());
			curve.setSectionCount(previous.getSectionCount());
			existing = true;
		}
		if (!existing) {
			Vector3d delta = end.minus(start);
			double handleLength = delta.magnitude() / 3;
			if (!(handleLength > 0))
				throw new IllegalArgumentException("Contact-slice centers must be distinct");
			curve.setStart(start);
			curve.setEnd(end);
			curve.setCP1(start.plus(forwardNormal(firstPlane, delta).times(handleLength)));
			curve.setCP2(end.minus(forwardNormal(secondPlane, delta).times(handleLength)));
		} else {
			Vector3d firstShift = start.minus(curve.getStartPoint());
			Vector3d secondShift = end.minus(curve.getEndPoint());
			Vector3d control1 = curve.getControlOne().plus(firstShift);
			Vector3d control2 = curve.getControlTwo().plus(secondShift);
			curve.setStart(start);
			curve.setEnd(end);
			curve.setCP1(control1);
			curve.setCP2(control2);
		}
		curve.awaitSaves();
		editor = Optional.of(curve);
		editorFile = Optional.of(data);
	}

	private static Vector3d forwardNormal(Transform frame, Vector3d forward) {
		Vector3d normal = new Vector3d(0, 0, 1).transformed(frame).minus(new Vector3d(0, 0, 0).transformed(frame))
				.normalized();
		return normal.dot(forward) < 0 ? normal.times(-1) : normal;
	}

	static List<Polygon> slice(CSG source, Transform plane) throws Throwable {
		CSG world = source;
		if (source.hasManipulator())
			world = source.transformed(TransformFactory.nrToCSG(TransformFactory.affineToNr(source.getManipulator())));
		CSG local = world.transformed(plane.inverse());
		CSGManifold3d backend = new CSGManifold3d();
		try {
			List<Polygon> contours = Slice.atHeight(local, 0, backend);
			if (contours.isEmpty()) {
				double extent = local.getBounds().getMaxZ() - local.getBounds().getMinZ();
				double epsilon = Plane.getEPSILON();
				double offset = Math.min(epsilon * 2, extent / 4);
				// Native slices are half-open at end faces; sample only an adjacent boundary's interior;
				if (offset > 0 && Math.abs(local.getBounds().getMaxZ()) <= epsilon)
					contours = Slice.atHeight(local, -offset, backend);
				else if (offset > 0 && Math.abs(local.getBounds().getMinZ()) <= epsilon)
					contours = Slice.atHeight(local, offset, backend);
			}
			if (contours.isEmpty())
				throw new IllegalArgumentException("Contact plane does not intersect " + source.getName());
			List<Polygon> planar = new ArrayList<>();
			for (Polygon polygon : contours) {
				List<Vector3d> points = new ArrayList<>();
				for (Vector3d p : polygon.getPoints())
					points.add(new Vector3d(p.x, p.y, 0));
				planar.add(BezierLoftContours.removeCollinearKnots(Polygon.fromPoints(points)));
			}
			return planar;
		} finally {
			backend.close();
		}
	}

	private static List<Polygon> center(List<Polygon> polygons, Vector3d center) throws Exception {
		List<Polygon> result = new ArrayList<>();
		Transform translation = new Transform().translate(-center.x, -center.y, -center.z);
		for (Polygon polygon : polygons)
			result.add(polygon.transformed(translation));
		return result;
	}

	private static CSG find(List<CSG> incoming, String name) {
		Optional<CSG> result = Optional.empty();
		for (CSG csg : incoming) {
			if (name.equals(csg.getName())) {
				if (result.isPresent())
					throw new IllegalArgumentException("Ambiguous object name: " + name);
				result = Optional.of(csg);
			}
		}
		if (!result.isPresent())
			throw new IllegalArgumentException("Object not found: " + name);
		return result.get();
	}

	private static void requireConfigured(ContactState state) {
		if (state != ContactState.CONFIGURED)
			throw new IllegalStateException("Both object names and contact planes must be configured");
	}

	private static String requireName(String name) {
		if (name == null || name.trim().isEmpty())
			throw new IllegalArgumentException("Object name is required");
		return name;
	}
}
