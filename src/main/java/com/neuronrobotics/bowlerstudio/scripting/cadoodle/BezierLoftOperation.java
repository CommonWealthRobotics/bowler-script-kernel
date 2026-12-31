package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import eu.mihosoft.vrl.v3d.loft.LoftTiming;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor;
import com.neuronrobotics.bowlerkernel.Bezier3d.BezierContactFrames;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.manifold3d.CSGManifold3d;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Plane;
import eu.mihosoft.vrl.v3d.Polygon;
import eu.mihosoft.vrl.v3d.Slice;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.parametrics.LengthParameter;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

/** Adds solid and hole lofts between two named objects' contact slices. */
public class BezierLoftOperation extends AbstractAddFrom {
	public BezierLoftOperation() {
	}

	/** Stable identity for a curve owned by a multi-output operation. */
	public BezierLoftOperation(String identity) {
		name = requireName(identity);
	}

	@Expose
	private double initialHandleLengthRatio = 0.5;
	@Expose
	private boolean preserveControlOffsets;
	public enum ControlFrameMode {
		WORLD_OFFSET, CONTACT_LOCAL
	}
	@Expose
	private ControlFrameMode controlFrameMode = ControlFrameMode.WORLD_OFFSET;

	/** Contact-local controls retain their full edited vector under endpoint rotation. */
	public BezierLoftOperation setControlFrameMode(ControlFrameMode mode) {
		controlFrameMode = Objects.requireNonNull(mode, "control frame mode");
		return this;
	}

	public ControlFrameMode getControlFrameMode() {
		return controlFrameMode;
	}

	public enum AssemblyMode {
		CLOSED_LOFT, UNION_CONVEX_SECTIONS
	}
	@Expose
	private AssemblyMode assemblyMode = AssemblyMode.CLOSED_LOFT;

	public BezierLoftOperation setAssemblyMode(AssemblyMode mode) {
		assemblyMode = Objects.requireNonNull(mode, "assembly mode");
		return this;
	}

	/** Keep edited offsets during regeneration, including unsuccessful geometry attempts. */
	public BezierLoftOperation setPreserveControlOffsets(boolean preserve) {
		preserveControlOffsets = preserve;
		return this;
	}

	public BezierLoftOperation setInitialHandleLengthRatio(double ratio) {
		if (!Double.isFinite(ratio) || ratio <= 0)
			throw new IllegalArgumentException("Handle length ratio must be positive and finite");
		initialHandleLengthRatio = ratio;
		return this;
	}

	public double getInitialHandleLengthRatio() {
		return initialHandleLengthRatio;
	}

	private static final String SLICE_PARAMETER_SUFFIX = "_CaDoodle_BezierLoft_Slices";
	/** Failed outward-normal curves may test one endpoint-distance candidate; valid controls are unchanged. */
	public enum HandleExtensionPolicy {
		DISABLED, EXTEND_OUTWARD_TO_ENDPOINT_DISTANCE
	}
	@Expose
	private HandleExtensionPolicy handleExtensionPolicy = HandleExtensionPolicy.EXTEND_OUTWARD_TO_ENDPOINT_DISTANCE;

	public BezierLoftOperation setHandleExtensionPolicy(HandleExtensionPolicy policy) {
		handleExtensionPolicy = Objects.requireNonNull(policy, "policy");
		return this;
	}

	public HandleExtensionPolicy getHandleExtensionPolicy() {
		return handleExtensionPolicy;
	}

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
	private transient Optional<BezierSliceParameter> sliceParameter = Optional.empty();
	private transient Optional<BezierEditor> editor = Optional.empty();
	private transient Optional<File> editorFile = Optional.empty();
	private transient Optional<BezierLoftPoseSnapshot> preparedPreview = Optional.empty();
	private transient Optional<List<Integer>> retainedSectionIndices = Optional.empty();
	/** Last control points that generated successfully; failures retry with these so the loft never disappears. */
	private transient Optional<List<Vector3d>> lastValidControls = Optional.empty();

	/** World-space display slices for every solid and hole contour; does not change or save the curve. */
	public List<CSG> previewControlPoints(Vector3d control1, Vector3d control2) {
		return previewControlPoints(control1, control2, Collections.emptyMap());
	}

	/** Displays each contour in its own current affine frame; controls remain in generation coordinates. */
	public List<CSG> previewControlPoints(Vector3d control1, Vector3d control2,
			Map<String, Transform> displayTransforms) {
		BezierLoftPoseSnapshot prepared = preparedPreview
				.orElseThrow(() -> new IllegalStateException("Generate the operation before previewing controls"));
		return prepared.preview(editor.get(), control1, control2, displayTransforms);
	}

	/** A failed or absent historical connection has no usable drag preview. */
	public void clearPreviewContext() {
		na.clear();
		preparedPreview = Optional.empty();
		retainedSectionIndices = Optional.empty();
	}

	/** Immutable generation pose and prepared slices; excludes historical control vectors. */
	public Optional<BezierLoftPoseSnapshot> capturePose() {
		return preparedPreview;
	}

	/** Restores contact-local controls from the live editor/source without geometry generation or writes. */
	public void restorePose(BezierLoftPoseSnapshot snapshot) {
		BezierEditor.withoutPersistence(() -> {
			setFirst(snapshot.firstObject, TransformFactory.csgToNR(snapshot.firstContact));
			setSecond(snapshot.secondObject, TransformFactory.csgToNR(snapshot.secondContact));
			try {
				initializeEditor(snapshot.start, snapshot.end, snapshot.firstContact, snapshot.secondContact);
			} catch (Exception failure) {
				throw new IllegalStateException("Cannot restore Bezier loft " + getName(), failure);
			}
			preparedPreview = Optional.of(snapshot);
			retainedSectionIndices = Optional.of(snapshot.indices);
			na.clear();
			na.addAll(snapshot.outputNames());
			return snapshot;
		});
	}

	/** Persists a completed drag once; the caller regenerates the operation after release. */
	public void commitControlPoints(Vector3d control1, Vector3d control2) throws Exception {
		previewControlPoints(control1, control2);
		BezierEditor curve = editor.get();
		curve.commitControlPoints(control1, control2);
		curve.awaitSaves();
	}

	/** Original station indices shared by every output after successful assembly. */
	public Optional<List<Integer>> getRetainedSectionIndices() {
		return retainedSectionIndices.map(indices -> java.util.Collections.unmodifiableList(new ArrayList<>(indices)));
	}

	public BezierLoftOperation setFirst(String objectName, TransformNR contactPlane) {
		lastValidControls = Optional.empty();
		object1 = requireName(objectName);
		contact1 = Objects.requireNonNull(contactPlane, "contactPlane").copy();
		firstState = ContactState.CONFIGURED;
		return this;
	}

	public BezierLoftOperation setSecond(String objectName, TransformNR contactPlane) {
		lastValidControls = Optional.empty();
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
		BezierSliceParameter.validate(count);
		if (sliceParameter.isPresent())
			slices().setMM(count);
		else
			synchronizeSectionCount(count);
		return this;
	}

	public static boolean isSliceParameterKey(String key) {
		return key != null && key.endsWith(SLICE_PARAMETER_SUFFIX);
	}

	public boolean ownsSliceParameterKey(String key) {
		return (getName() + SLICE_PARAMETER_SUFFIX).equals(key);
	}

	/** One document-backed station count shared by all solids and holes. */
	public LengthParameter slices() {
		CSGDatabaseInstance db = getDb();
		String key = getName() + SLICE_PARAMETER_SUFFIX;
		if (sliceParameter.isPresent()
				&& (sliceParameter.get().getInstance() != db || db.get(key) != sliceParameter.get()))
			detachSliceParameter();
		if (!sliceParameter.isPresent()) {
			int fallback = sectionCount;
			if (db.get(key) == null && getFile().exists()) {
				try {
					fallback = BezierEditor.readSectionCount(getFile(), sectionCount);
				} catch (Exception e) {
					throw new IllegalStateException("Cannot load Bezier slice count", e);
				}
			}
			sliceParameter = Optional.of(new BezierSliceParameter(db, key, fallback, this::synchronizeSectionCount));
		}
		return sliceParameter.get();
	}

	private void synchronizeSectionCount(int count) {
		try (LoftTiming.Scope timing = LoftTiming.section("editor.synchronize-slices count=" + count)) {
			sectionCount = count;
			if (editor.isPresent() && editorFile.isPresent() && editorFile.get().equals(getFile())
					&& editor.get().getSectionCount() != count) {
				editor.get().setSectionCount(count);
				try {
					editor.get().awaitSaves();
				} catch (Exception e) {
					throw new IllegalStateException("Cannot save Bezier slice count", e);
				}
			}

		}
	}

	private void detachSliceParameter() {
		sliceParameter.ifPresent(BezierSliceParameter::detach);
		sliceParameter = Optional.empty();
	}

	@Override
	public void setCaDoodleFile(CaDoodleFile file) {
		if (file != getCaDoodleFile())
			detachSliceParameter();
		super.setCaDoodleFile(file);
	}

	/** Available after the first successful contact-slice initialization. */
	public Optional<BezierEditor> getEditor() {
		return editor;
	}

	public Optional<BezierEditor> getBezierEditor() {
		return getEditor();
	}

	/**
	 * Invalidates cached controls without writing; the next process call reads the source file.
	 * Call before externally triggered regeneration, with no internal edits or saves pending;
	 * do not use for internal handle commits or reuse references to the previous editor.
	 */
	public void reloadSource() {
		editor = Optional.empty();
		editorFile = Optional.empty();
		preparedPreview = Optional.empty();
		retainedSectionIndices = Optional.empty();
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
		clearPreviewContext();
		try (BezierLoftTiming capture = new BezierLoftTiming(getName(), "operation.process")) {
			CSG first = find(incoming, getObject1()), second = find(incoming, getObject2());
			Transform firstPlane = TransformFactory.nrToCSG(contact1);
			Transform secondPlane = TransformFactory.nrToCSG(contact2);
			try {
				List<Polygon> firstSlice;
				try (LoftTiming.Scope phase = LoftTiming.section("contact.first")) {
					firstSlice = BezierLoftContactProfiles.extract(first, firstPlane);
				}
				List<Polygon> secondSlice;
				try (LoftTiming.Scope phase = LoftTiming.section("contact.second")) {
					secondSlice = BezierLoftContactProfiles.extract(second, secondPlane);
				}
				Vector3d firstCenter = Sweep.getBounds(firstSlice).getCenter();
				Vector3d secondCenter = Sweep.getBounds(secondSlice).getCenter();
				List<BezierLoftContours.Pair> pairs;
				try (LoftTiming.Scope phase = LoftTiming.section("contact.center-and-pair")) {
					pairs = BezierLoftContours.pair(center(firstSlice, firstCenter), center(secondSlice, secondCenter),
							new Transform().apply(firstPlane).translate(firstCenter.x, firstCenter.y, firstCenter.z),
							new Transform().apply(secondPlane).translate(secondCenter.x, secondCenter.y,
									secondCenter.z));
				}
				Vector3d start = firstCenter.transformed(firstPlane), end = secondCenter.transformed(secondPlane);
				initializeEditor(start, end, firstPlane, secondPlane);
				nameIndex = 0;
				na.clear();
				List<CSG> result = new ArrayList<>(incoming);
				List<String> outputNames = new ArrayList<>();
				for (int i = 0; i < pairs.size(); i++)
					outputNames.add(getOrderedName());
				result.addAll(generateAll(pairs, first, firstPlane, secondPlane, outputNames));
				return result;
			} catch (Throwable e) {
				// The loft must never disappear; a total failure rebuilds it from the convex hull of the incoming shapes.
				try (LoftTiming.Scope failover = LoftTiming
						.section("operation.hull-failover reason=" + e.getMessage())) {
					return hullFailover(incoming, first, second, firstPlane, secondPlane);
				} catch (Throwable hullFailure) {
					e.addSuppressed(hullFailure);
				}
				try (LoftTiming.Scope failure = LoftTiming.section(
						"operation.failure type=" + e.getClass().getSimpleName() + " reason=" + e.getMessage())) {
				}
				if (e instanceof Error)
					throw (Error) e;
				if (e instanceof RuntimeException)
					throw (RuntimeException) e;
				throw new IllegalStateException("Cannot generate Bezier loft " + getName(), e);
			}

		}
	}

	private List<CSG> generateAll(List<BezierLoftContours.Pair> pairs, CSG source, Transform firstPlane,
			Transform secondPlane, List<String> outputNames) throws Throwable {
		try (LoftTiming.Scope generation = LoftTiming.section("operation.generate-all pairs=" + pairs.size())) {
			LengthParameter count = slices();
			synchronizeSectionCount(BezierSliceParameter.validate(count.getMM()));
			BezierEditor curve = editor.get();
			BezierLoftCollection.Result assembled;
			try {
				assembled = assemblyMode == AssemblyMode.UNION_CONVEX_SECTIONS
						? BezierLoftSolidUnion.generate(pairs, curve, firstPlane, secondPlane)
						: BezierLoftNormalHandleFit.generate(pairs, curve, firstPlane, secondPlane,
								controlFrameMode != ControlFrameMode.CONTACT_LOCAL
										&& handleExtensionPolicy == HandleExtensionPolicy.EXTEND_OUTWARD_TO_ENDPOINT_DISTANCE);
			} catch (IllegalArgumentException failure) {
				if (preserveControlOffsets || controlFrameMode == ControlFrameMode.CONTACT_LOCAL)
					throw failure;
				// A failed configuration must never remove the loft; retry the last working controls,
				// then the default contact-normal handles, and only then report the original failure.
				List<List<Vector3d>> candidates = new ArrayList<>();
				List<String> labels = new ArrayList<>();
				if (lastValidControls.isPresent()) {
					candidates.add(lastValidControls.get());
					labels.add("previous-controls");
				}
				BezierLoftHandles defaults = BezierLoftHandles.between(curve.getStartPoint(), curve.getEndPoint(),
						firstPlane, secondPlane, initialHandleLengthRatio);
				candidates.add(java.util.Arrays.asList(defaults.first, defaults.second));
				labels.add("default-controls");
				IllegalArgumentException reported = failure;
				assembled = null;
				for (int attempt = 0; attempt < candidates.size() && assembled == null; attempt++) {
					List<Vector3d> controls = candidates.get(attempt);
					try (LoftTiming.Scope fallback = LoftTiming.section(
							"operation.fallback-" + labels.get(attempt) + " reason=" + reported.getMessage())) {
						curve.setCP1(controls.get(0));
						curve.setCP2(controls.get(1));
						curve.awaitSaves();
						try {
							assembled = BezierLoftNormalHandleFit.generate(pairs, editor.get(), firstPlane, secondPlane,
									controlFrameMode != ControlFrameMode.CONTACT_LOCAL
											&& handleExtensionPolicy == HandleExtensionPolicy.EXTEND_OUTWARD_TO_ENDPOINT_DISTANCE);
						} catch (IllegalArgumentException rejected) {
							rejected.addSuppressed(reported);
							reported = rejected;
						}
					}
				}
				if (assembled == null)
					throw reported;
			}
			lastValidControls = Optional
					.of(java.util.Arrays.asList(curve.getControlOne().clone(), curve.getControlTwo().clone()));
			List<CSG> results = new ArrayList<>();
			for (int i = 0; i < pairs.size(); i++) {
				final int index = i;
				String outputName = outputNames.get(index);
				CSG result = assembled.meshes.get(index);
				BezierLoftTransform.initialize(result);
				result.setName(outputName).setUserDefinedName("loft_" + (index + 1)).setColor(source.getColor())
						.setIsHole(pairs.get(index).hole);
				result.setParameter(getDb(), count);
				result.setRegenerate(previous -> {
					try (BezierLoftTiming capture = new BezierLoftTiming(getName(), "operation.csg-regenerate")) {
						return generateAll(pairs, source, firstPlane, secondPlane, outputNames).get(index);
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
				results.add(result);
			}
			preparedPreview = Optional.of(new BezierLoftPoseSnapshot(this, assembled));
			retainedSectionIndices = Optional.of(assembled.indices);
			com.neuronrobotics.sdk.common.Log.debug("[BezierLoft result] operation=" + getName() + " start="
					+ curve.getStartPoint() + " control1=" + curve.getControlOne() + " control2="
					+ curve.getControlTwo() + " end=" + curve.getEndPoint() + " retainedSections=" + assembled.indices);
			return results;

		}
	}

	private void initializeEditor(Vector3d start, Vector3d end, Transform firstPlane, Transform secondPlane)
			throws Exception {
		try (LoftTiming.Scope timing = LoftTiming.section("editor.initialize")) {
			LengthParameter count = slices();
			File data = getFile();
			boolean reuse = editor.isPresent() && editorFile.isPresent() && editorFile.get().equals(data);
			boolean existing = data.exists() || reuse;
			BezierEditor curve;
			try (LoftTiming.Scope phase = LoftTiming.section("editor.acquire reuse=" + reuse)) {
				curve = reuse ? editor.get() : new BezierEditor(data, sectionCount);
			}
			if (!existing && editor.isPresent()) {
				BezierEditor previous = editor.get();
				previous.awaitSaves();
				curve.commitCurve(previous.getStartPoint(), previous.getControlOne(), previous.getControlTwo(),
						previous.getEndPoint(), previous.getContactFrames());
				curve.setSectionCount(previous.getSectionCount());
				existing = true;
			}
			Optional<BezierContactFrames> frames = controlFrameMode == ControlFrameMode.CONTACT_LOCAL
					? Optional.of(BezierContactFrames.from(firstPlane, secondPlane))
					: Optional.empty();
			Vector3d control1, control2;
			if (!existing) {
				BezierLoftHandles handles = BezierLoftHandles.between(start, end, firstPlane, secondPlane,
						initialHandleLengthRatio);
				control1 = handles.first;
				control2 = handles.second;
			} else if (frames.isPresent() && curve.getContactFrames().isPresent()) {
				BezierContactFrames previous = curve.getContactFrames().get();
				control1 = previous.transport(0, curve.getControlOne(), curve.getStartPoint(), start, frames.get());
				control2 = previous.transport(1, curve.getControlTwo(), curve.getEndPoint(), end, frames.get());
			} else {
				// Legacy curves bootstrap the current rotation without guessing their historical frame;
				control1 = curve.getControlOne().plus(start.minus(curve.getStartPoint()));
				control2 = curve.getControlTwo().plus(end.minus(curve.getEndPoint()));
			}
			curve.commitCurve(start, control1, control2, end, frames);
			try (LoftTiming.Scope phase = LoftTiming.section("editor.await-saves")) {
				curve.awaitSaves();
			}
			editor = Optional.of(curve);
			editorFile = Optional.of(data);
			synchronizeSectionCount(BezierSliceParameter.validate(count.getMM()));

		}
	}

	/**
	 * Last-resort rebuild: each contact object is hulled separately, then a new slice of its hull is
	 * taken at its own contact plane; these replace the polygons that caused the failure and the
	 * rest of the loft proceeds exactly as a success.
	 */
	private List<CSG> hullFailover(List<CSG> incoming, CSG first, CSG second, Transform firstPlane,
			Transform secondPlane) throws Throwable {
		List<Polygon> firstSlice = slice(CSG.hullAll(first), firstPlane);
		List<Polygon> secondSlice = slice(CSG.hullAll(second), secondPlane);
		Vector3d firstCenter = Sweep.getBounds(firstSlice).getCenter();
		Vector3d secondCenter = Sweep.getBounds(secondSlice).getCenter();
		List<BezierLoftContours.Pair> pairs = BezierLoftContours.pair(center(firstSlice, firstCenter),
				center(secondSlice, secondCenter),
				new Transform().apply(firstPlane).translate(firstCenter.x, firstCenter.y, firstCenter.z),
				new Transform().apply(secondPlane).translate(secondCenter.x, secondCenter.y, secondCenter.z));
		initializeEditor(firstCenter.transformed(firstPlane), secondCenter.transformed(secondPlane), firstPlane,
				secondPlane);
		nameIndex = 0;
		na.clear();
		List<String> outputNames = new ArrayList<>();
		for (int i = 0; i < pairs.size(); i++)
			outputNames.add(getOrderedName());
		List<CSG> result = new ArrayList<>(incoming);
		result.addAll(generateAll(pairs, first, firstPlane, secondPlane, outputNames));
		com.neuronrobotics.sdk.common.Log
				.debug("[BezierLoft result] operation=" + getName() + " hull-failover contours=" + pairs.size());
		return result;
	}

	static List<Polygon> slice(CSG source, Transform plane) throws Throwable {
		CSG world = source;
		if (source.hasManipulator())
			world = source.transformed(TransformFactory.nrToCSG(TransformFactory.affineToNr(source.getManipulator())));
		CSG local = world.transformed(plane.inverse());
		CSGManifold3d backend = new CSGManifold3d();
		try {
			double min = local.getBounds().getMinZ(), max = local.getBounds().getMaxZ();
			double epsilon = Plane.getEPSILON();
			double offset = Math.min(epsilon * 2, (max - min) / 4);
			double height = 0;
			// Cap grazing can return partial, nonempty loops; sample the nearest boundary's interior;
			if (offset > 0 && Math.min(Math.abs(min), Math.abs(max)) <= epsilon)
				height = Math.abs(min) <= Math.abs(max) ? min + offset : max - offset;
			List<Polygon> contours = Slice.atHeight(local, height, backend);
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
