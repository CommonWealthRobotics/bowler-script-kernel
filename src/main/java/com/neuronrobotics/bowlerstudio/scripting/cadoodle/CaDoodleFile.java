package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;
import javafx.scene.image.WritableImage;
import javafx.scene.transform.Affine;

import org.apache.commons.io.FileUtils;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.Expose;
import com.google.gson.reflect.TypeToken;
import com.neuronrobotics.bowlerstudio.creature.ImagePorviderInterface;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.creature.ThumbnailImage;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.scripting.DownloadManager;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.MakeRobot;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.CalibrationStandRefresh;
import com.neuronrobotics.bowlerstudio.vitamins.VitaminBomManager;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.common.Log;
import com.neuronrobotics.sdk.common.TickToc;
import com.piro.bezier.BezierPath;

import eu.mihosoft.vrl.v3d.Bounds;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.MissingManipulatorException;
import eu.mihosoft.vrl.v3d.PropertyStorage;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import eu.mihosoft.vrl.v3d.parametrics.Parameter;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;

import static com.neuronrobotics.bowlerstudio.scripting.DownloadManager.*;

public class CaDoodleFile {
	public static final String NO_NAME = "NoName";
	// Snapshot-bound thumbnails use an independent cache namespace;
	private static final String TIMELINE_IMAGE_VERSION = "v2-";
	@Expose(serialize = true, deserialize = true)
	private ArrayList<CaDoodleOperation> opperations = new ArrayList<CaDoodleOperation>();
	@Expose(serialize = true, deserialize = true)
	private volatile int currentIndex = 0;
	@Expose(serialize = true, deserialize = true)
	private double TextResolutionPoints = 0.5;
	@Expose(serialize = true, deserialize = true)
	private long timeCreated = -1;
	@Expose(serialize = true, deserialize = true)
	private volatile long timeLastOpened = -1;
	@Expose(serialize = true, deserialize = true)
	private String projectName = NO_NAME;
	@Expose(serialize = true, deserialize = true)
	private TransformNR rulerLocation = new TransformNR();
	@Expose(serialize = true, deserialize = true)
	private TransformNR workplane = new TransformNR();
	@Expose(serialize = true, deserialize = true)
	private CaDoodleParameters parameters;
	@Expose(serialize = true, deserialize = true)
	private int frozenIndex = -1;
	@Expose(serialize = true, deserialize = true)
	private HashSet<Integer> frozenSteps;

	private HashMap<String, Bounds> boundsCache = new HashMap<String, Bounds>();
	private File self;
	// @Expose (serialize = false, deserialize = false)
	// private List<CSG> currentState = new ArrayList<CSG>();
	private volatile double percentInitialized = 0;
	private final HashMap<CaDoodleOperation, List<CSG>> cache = new HashMap<CaDoodleOperation, List<CSG>>();
	private final HashMap<Integer, FrozenRobotSnapshot.Capture> frozenRobotSnapshots = new HashMap<>();
	private Optional<OperationExecution> executingOperation = Optional.empty();

	private static final class OperationExecution {
		final CaDoodleOperation operation;
		final int index;
		OperationExecution(CaDoodleOperation operation, int index) {
			this.operation = operation;
			this.index = index;
		}
	}
	private static Type TT_CaDoodleFile = new TypeToken<CaDoodleFile>() {
	}.getType();
	private static Gson gson = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting()
			.excludeFieldsWithoutExposeAnnotation()
			.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();
	private final CopyOnWriteArrayList<ICaDoodleStateUpdate> listeners = new CopyOnWriteArrayList<ICaDoodleStateUpdate>();
	private final CopyOnWriteArrayList<Thread> operationRunner = new CopyOnWriteArrayList<>();
	private volatile boolean regenerating;
	private final CopyOnWriteArrayList<CaDoodleOperation> toProcess = new CopyOnWriteArrayList<CaDoodleOperation>();
	private javafx.scene.image.WritableImage img;
	private volatile boolean initializing;
	private volatile Optional<Throwable> initializationFailure = Optional.empty();
	private static HashMap<String, VitaminBomManager> bomManagers = new HashMap<>();
	private VitaminBomManager bom;
	private IAcceptPruneForward accept = null;
	private long timeOfLastUpdate = 0;
	private OperationResult result = OperationResult.APPEND;
	private static ImagePorviderInterface imageEngine = null;
	private ICadoodleSaveStatusUpdate defaultSaver = new ICadoodleSaveStatusUpdate() {
		@Override
		public void renderSplashFrame(int percent, String message) {
			com.neuronrobotics.sdk.common.Log.debug(percent + "% " + message);
		}
	};
	private ICadoodleSaveStatusUpdate saveUpdate = null;
	private boolean timelineOpen = false;
	private HashMap<String, MobileBaseBuilder> robots = new HashMap<String, MobileBaseBuilder>();
	private CSGDatabaseInstance csgDBinstance;
	private File objectDir;
	private File imageCacheDir;
	private volatile boolean saveing;
	private final transient ReentrantLock saveLock = new ReentrantLock();

	@Override
	public String toString() {
		return projectName;
	}

	public synchronized void deleteTailFromCurrent() {
		fireRegenerateStart(getCurrentOperation());
		IAcceptPruneForward oldAccept = getAccept();

		setAccept(() -> OperationResult.PRUNE);

		try {
			getUserPruneAppendDecision(getCurrentOperation());
		} catch (Exception ex) {
			reportFailure(ex);
		}

		setAccept(oldAccept);
		fireRegenerateDone();
	}

	public ArrayList<MobileBase> getMobileBases() {
		ArrayList<MobileBase> back = new ArrayList<MobileBase>();
		for (MobileBaseBuilder b : robots.values()) {
			back.add(b.getMobileBase());
		}
		return back;
	}

	public void close() {
		fireOperationStart(getCurrentOperation());
		// new Exception("CaDoodle File Closed here").printStackTrace();
		for (CaDoodleOperation op : getOperations()) {
			op.setCaDoodleFile(null);
		}
		// for (CaDoodleOperation op : cache.keySet()) {
		// clearCache(op);
		// }
		cache.clear();
		frozenRobotSnapshots.clear();
		clearListeners();
		toProcess.clear();
		img = null;
		for (Thread t : operationRunner)
			t.interrupt();

	}

	public int opToIndex(CaDoodleOperation op) {
		for (int i = 0; i < opperations.size(); i++) {
			if (op == opperations.get(i))
				return i;
		}
		throw new IndexOutOfBoundsException();
	}

	/** Exact executing occurrence, including histories containing the same operation instance twice. */
	public OptionalInt getExecutingOperationIndex(CaDoodleOperation operation) {
		return executingOperation.filter(execution -> execution.operation == operation)
				.map(execution -> OptionalInt.of(execution.index)).orElseGet(OptionalInt::empty);
	}

	private List<CSG> executeOperation(CaDoodleOperation operation, List<CSG> incoming, int index) {
		Optional<OperationExecution> previous = executingOperation;
		executingOperation = Optional.of(new OperationExecution(operation, index));
		try {
			return Objects.requireNonNull(operation.process(incoming),
					"Operation " + operation.getType() + " returned null state");
		} finally {
			executingOperation = previous;
		}
	}

	// private boolean inCache(CaDoodleOperation op) {
	// int opIndex = opToIndex(op);
	// File cacheFile = new File(getObjectDir().getAbsolutePath() + delim() +
	// opIndex);
	// return cacheFile.exists();
	// }
	public int getFrozenIndex() {
		return frozenIndex;
	}

	public synchronized void clearFrozenIndex(int fi) {
		if (fi > 0 && fi < getOperations().size()) {
			try {
				FrozenStepCache.delete(toOperationCacheFile(getOperations().get(fi)), fi);
			} catch (IOException failure) {
				throw new IllegalStateException("Unable to remove frozen step " + fi, failure);
			}
		}
		getFrozenSteps().remove(fi);
		int latest = -1;
		for (Integer index : getFrozenSteps()) {
			if (index != null && index > latest && index > 0 && index < getOperations().size())
				latest = index;
		}
		frozenIndex = latest;
		fireSaveSuggestion();
	}

	public synchronized void setFrozenIndex(int fi) {
		if (fi >= getOperations().size() || fi < -1)
			throw new IllegalArgumentException("Frozen boundary is outside the timeline: " + fi);
		if (fi > 0) {
			CaDoodleOperation operation = getOperations().get(fi - 1);
			FrozenRobotSnapshot.Capture captured = frozenRobotSnapshots.get(fi);
			List<CSG> objects = captured == null ? cache.get(operation) : captured.objects();
			if (objects == null)
				throw new IllegalStateException("Regenerate the step before freezing its geometry");
			if (captured == null) {
				if (!getRobots().isEmpty())
					throw new IllegalStateException("Regenerate the step before freezing its robot state");
				captured = FrozenRobotSnapshot.Capture.at(this, objects, fi);
			}
			objects = captured.objects();
			FrozenRobotSnapshot snapshot = captured.requireSnapshot();
			try {
				FrozenStepCache.write(toOperationCacheFile(getOperations().get(fi)), fi, objects, snapshot);
			} catch (IOException failure) {
				throw new IllegalStateException("Unable to save frozen step " + fi, failure);
			}
			for (int i = 0; i < fi - 1; i++) {
				List<CSG> old = cache.remove(getOperations().get(i));
				if (old != null && old != objects)
					old.clear();
			}
			frozenRobotSnapshots.keySet().removeIf(index -> index < fi);
			getFrozenSteps().add(fi);
		}
		frozenIndex = fi;
		fireSaveSuggestion();
	}

	public boolean isNameInFrozenCache(String name) {
		Optional<List<String>> names = getFrozenCacheNames();
		if (!names.isPresent())
			return false;
		for (String s : names.get()) {
			if (s.contentEquals(name))
				return true;
		}
		return false;
	}

	public Optional<List<String>> getFrozenCacheNames() {
		if (frozenIndex < 1 || frozenIndex >= getOperations().size())
			return Optional.empty();
		FrozenRobotSnapshot.Capture captured = frozenRobotSnapshots.get(frozenIndex);
		List<CSG> state = captured == null ? cache.get(getOperations().get(frozenIndex - 1)) : captured.objects();
		if (state == null || state.isEmpty())
			return Optional.empty();
		ArrayList<String> names = new ArrayList<String>();
		for (CSG c : state)
			names.add(c.getName());
		return Optional.of(names);
	}

	public Optional<List<CSG>> getFrozenCache() {
		if (frozenIndex < 1 || frozenIndex >= getOperations().size())
			return Optional.empty();
		File cacheFile = toOperationCacheFile(getOperations().get(frozenIndex));
		if (!cacheFile.isFile())
			return Optional.empty();
		try {
			FrozenStepCache.Loaded loaded = FrozenStepCache.read(cacheFile, frozenIndex);
			if (loaded.snapshot.isPresent()) {
				FrozenRobotSnapshot.Restored restored = loaded.snapshot.get().prepare(this, loaded.objects,
						frozenIndex);
				restored.install();
				try {
					initializeFrozenRobotRuntimes();
				} catch (RuntimeException runtimeFailure) {
					reportFailure(runtimeFailure);
				}
				frozenRobotSnapshots.put(frozenIndex,
						FrozenRobotSnapshot.Capture.loaded(loaded.snapshot.get(), loaded.objects));
			} else {
				for (int i = 0; i < frozenIndex; i++) {
					if (getOperations().get(i) instanceof MakeRobot) {
						Log.warning("Frozen robot cache has no frame mapping; replaying the timeline");
						return Optional.empty();
					}
				}
				for (CSG part : loaded.objects) {
					if (part.getMobileBaseName().isPresent())
						return Optional.empty();
				}
			}
			cache.put(getOperations().get(frozenIndex - 1), loaded.objects);
			Log.debug("Loaded frozen geometry and robot state from " + cacheFile.getAbsolutePath());
			return Optional.of(loaded.objects);
		} catch (IOException | ClassNotFoundException | RuntimeException failure) {
			Log.error(failure);
			return Optional.empty();
		}
	}

	/** Load live motion/render support without replaying frozen modeling operations or generating CAD. */
	protected void initializeFrozenRobotRuntimes() {
		for (MobileBaseBuilder builder : getRobots().values()) {
			if (!builder.getMobileBase().isAvailable())
				builder.getMobileBase().connect();
			builder.getCadManager();
		}
	}

	private static final Pattern NON_LATIN = Pattern.compile("[^\\w\\-.]");
	private static final Pattern WHITESPACE = Pattern.compile("[\\s]+");
	private static final Pattern MULTI_DASH = Pattern.compile("-{2,}");
	private static final Pattern EDGE_DASH = Pattern.compile("^-+|-+$");

	public static String slugify(String input) {
		if (input == null || input.isBlank()) {
			return "untitled";
		}

		// Normalize accented characters (é -> e, etc.)
		String normalized = Normalizer.normalize(input, Normalizer.Form.NFKD).replaceAll("\\p{M}", "");

		// Replace whitespace with dashes
		String noWhitespace = WHITESPACE.matcher(normalized.trim()).replaceAll("-");

		// Strip anything that isn't a word char, dash, or dot
		String slug = NON_LATIN.matcher(noWhitespace).replaceAll("");

		// Collapse multiple dashes, trim leading/trailing dashes
		slug = MULTI_DASH.matcher(slug).replaceAll("-");
		slug = EDGE_DASH.matcher(slug).replaceAll("");

		// Avoid empty result after stripping
		if (slug.isEmpty()) {
			slug = "untitled";
		}

		// Avoid leading dash/dot causing hidden-file or flag confusion
		while (slug.startsWith(".") || slug.startsWith("-")) {
			slug = slug.substring(1);
		}

		// Truncate to a safe length (255 bytes is the typical ext4/most-FS limit)
		byte[] bytes = slug.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		if (bytes.length > 255) {
			slug = new String(bytes, 0, 255, java.nio.charset.StandardCharsets.UTF_8);
			// Trim in case truncation split a multi-byte char or left a trailing dash/dot
			slug = slug.replaceAll("[-.]+$", "");
		}

		return slug.isEmpty() ? "untitled" : slug;
	}

	private File toOperationCacheFile(CaDoodleOperation op) {
		return new File(getObjectDir().getAbsolutePath() + delim() + (opToIndex(op) + 1) + "_" + slugify(op.toString())
				+ ".csglist");
	}

	private List<CSG> getCachedCSGs(CaDoodleOperation op) {
		try {
			if (Platform.isFxApplicationThread()) {
				// new RuntimeException("This should not be called from the UI
				// thread!").printStackTrace();
				;
			}
		} catch (Exception ex) {
			// skipping no toolkit exceptions
		}
		if (cache.get(op) == null && isInitialized()) {
			try {
				int opIndex = opToIndex(op);
				File cacheFile = new File(getObjectDir().getAbsolutePath() + delim() + opIndex + ".csg");
				if (cacheFile.exists()) {
					Log.debug("Loading Cached Objects from file: " + cacheFile.getAbsolutePath());
					// Log.error(new Exception());
					ObjectInputStream ois = new ObjectInputStream(new FileInputStream(cacheFile));
					cache.put(op, (List<CSG>) ois.readObject());
					ois.close();
				}
			} catch (Exception ex) {
				Log.error(ex);
			}
		}
		return cache.get(op);
	}

	private void memoryCheck() {

	}

	private void placeCSGsInCache(CaDoodleOperation op, List<CSG> cachedCopyIn) {
		memoryCheck();
		// Readers may still hold the previous snapshot; publish a replacement list;
		List<CSG> cachedCopy = new ArrayList<CSG>(cachedCopyIn);
		try {
			if (cachedCopy.size() > 0)
				getBounds(cachedCopy, workplane, boundsCache, null);
		} catch (BoundsComputFailure e) {
			Log.error(e);
		}
		cache.put(op, cachedCopy);

	}

	private void clearCache(CaDoodleOperation key) {
		int opIndex = opToIndex(key);
		// File cacheFile = new File(getObjectDir().getAbsolutePath() + delim() +
		// opIndex);
		// if (cacheFile.exists())
		// cacheFile.delete();

		for (int i = 0; i < getOperations().size(); i++) {
			if (getOperations().get(i) == key)
				frozenRobotSnapshots.remove(i + 1);
		}
		List<CSG> back = cache.remove(key);
		if (back != null)
			back.clear();
	}

	public CaDoodleFile clearListeners() {
		listeners.clear();
		return this;
	}

	public CaDoodleFile removeListener(ICaDoodleStateUpdate l) {
		listeners.remove(l);
		return this;
	}

	public CaDoodleFile addListener(ICaDoodleStateUpdate l) {
		listeners.addIfAbsent(l);
		return this;
	}

	public boolean isInitializing() {
		return initializing;
	}

	private void reportFailure(Throwable failure) {
		if (initializing)
			initializationFailure = Optional.of(failure);
		try {
			getSaveUpdate().onFailure(failure);
		} catch (Throwable callbackFailure) {
			Log.error(callbackFailure);
		}
		Log.error(failure);
	}

	public synchronized void initialize() {
		fireOperationStart(getCurrentOperation());
		initializing = true;
		initializationFailure = Optional.empty();
		try {
			initializeInternal();
		} catch (RuntimeException | Error failure) {
			reportFailure(failure);
			throw failure;
		} finally {
			initializing = false;
			fireInitializationDone();
			initializationFailure.ifPresent(this::reportFailure);
		}
	}

	private void initializeInternal() {
		// if (initializing)
		// throw new RuntimeException("Can not initialize while initializing.");
		fireInitializationStart();
		if (!isWorkplaneNotOrigin(workplane)) {
			workplane = new TransformNR();
		}
		RotationNR r = workplane.getRotation();
		r.normalize();
		BezierPath.setMaximumInterpolationStep(TextResolutionPoints);
		getImageEngine();
		if (timeCreated < 0)
			timeCreated = System.currentTimeMillis();
		if (self != null) {
			getImageCacheDir();
			getObjectDir();
			getCsgDBinstance();// initialize the instance on initialize
			// CSGDatabase.setInstance(getCsgDBinstance());

			getBom().clear();
			getBom().save();
		}
		int indexStarting = getCurrentIndex();
		if (indexStarting == 0) {
			indexStarting = opperations.size();
		}
		this.currentIndex = 0;
		setPercentInitialized(0);
		opperations = opperations.stream().filter(Objects::nonNull).collect(Collectors.toCollection(ArrayList::new));
		if (indexStarting > opperations.size())
			indexStarting = opperations.size();
		int starting = 0;
		frozenRobotSnapshots.clear();
		if (frozenIndex < 0)
			getFrozenSteps().clear();
		int size = getOperations().size();
		while (frozenIndex > 0 && getFrozenSteps().size() > 0) {
			if (getFrozenCache().isPresent()) {
				Log.debug("Loading Model from Cache at " + frozenIndex);

				CaDoodleOperation op = getOperations().get(frozenIndex - 1);
				op.setCaDoodleFile(this);
				setPercentInitialized(((double) frozenIndex) / (double) size);
				starting = frozenIndex;
				if (frozenIndex > 0)
					getFrozenSteps().add(frozenIndex);
				currentIndex = frozenIndex;
				break;
			} else {
				// clear teps with stale caches
				clearFrozenIndex(frozenIndex);
			}
		}
		for (int i = starting; i < size; i++) {
			CaDoodleOperation op = getOperations().get(i);
			if (op == null)
				continue;
			op.setCaDoodleFile(this);
			setPercentInitialized(((double) i) / (double) size);
			// if(!inCache(op))
			try {
				getSaveUpdate().renderSplashFrame((int) (getPercentInitialized() * 100.0), "Init " + i + " of " + size);
				process(op);
				setSaveImage(getCurrentState(), op);
			} catch (Throwable t) {
				reportFailure(t);
			}

		}

		setPercentInitialized(1);
		try {
			restoreReplayCursor(indexStarting);
			refreshCalibrationStandsAtCurrentPose();
			boundsCache.clear();
			fireOnUpdate(getCurrentOperation());
			loadImageFromFile();
			updateBoM();
		} catch (Throwable t) {
			reportFailure(t);
		}

	}

	private void restoreReplayCursor(int targetIndex) {
		// Replay fills every cache; undo future live effects before publishing the saved cursor
		while (getCurrentIndex() > targetIndex) {
			CaDoodleOperation op = getCurrentOperation();
			setCurrentIndex(getCurrentIndex() - 1);
			if (op instanceof ICadoodleOperationUndo)
				((ICadoodleOperationUndo) op).undo();
		}
		setCurrentIndex(targetIndex);
	}

	private void fireInitializationDone() {
		for (ICaDoodleStateUpdate l : listeners) {
			try {
				l.onInitializationDone();
			} catch (Throwable e) {
				reportFailure(e);
			}
		}
	}

	public void updateBoM() {
		if (bom == null)
			return;
		bom.clear();
		for (CSG c : getCurrentState()) {
			String type = null;
			String size = null;
			Set<String> parameters = c.getParameters(getCsgDBinstance());
			for (String param : parameters) {
				if (!param.contains(c.getName()))
					continue;
				if (param.contains("_CaDoodle_Vitamin_Type")) {
					Parameter p = getCsgDBinstance().get(param);
					type = p.getStrValue();
				}
				if (param.contains("_CaDoodle_Vitamin_Size")) {
					Parameter p = getCsgDBinstance().get(param);
					size = p.getStrValue();
				}
				if (type != null && size != null) {
					bom.addVitamin(new VitaminLocation(false, c.getName(), type, size, new TransformNR()), false);
					break;
				}
			}

		}
		RobotBillOfMaterials.collect(bom, getMobileBases());
		bom.save();
	}

	public static VitaminBomManager getBillOfMaterials(CaDoodleFile cf) {

		String strValue = cf.getSelf().getAbsolutePath();
		File file = new File(strValue).getParentFile();
		if (bomManagers.get(strValue) == null) {
			bomManagers.put(strValue, new VitaminBomManager(file));
		}
		return bomManagers.get(strValue);
	}

	// private static String getCadoodleFileLocation() {
	//
	// return get;
	// }
	public Thread regenerateAll() throws FailedToApplyOperation {
		if (opperations.size() > 0)
			return regenerateFrom(opperations.get(0));
		throw new FailedToApplyOperation("Failed to apply regenerate, no operations");
	}

	public synchronized Thread regenerateFrom(CaDoodleOperation source) throws FailedToApplyOperation {
		Objects.requireNonNull(source, "regeneration source");
		if (initializing)
			throw new FailedToApplyOperation("Failed to apply regenerate, it is initializing");
		while (isRegenerating() || isOperationRunning()) {
			try {
				wait();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				FailedToApplyOperation failure = new FailedToApplyOperation("Interrupted while waiting to regenerate");
				failure.initCause(e);
				throw failure;
			}
		}
		fireOperationStart(source);
		fireRegenerateStart(source);
		int endIndex = getCurrentIndex();
		double size = getOperations().size();
		if (endIndex != size) {
			// new Exception("Regenerationg from a position back in time " + endIndex + "
			// but have " + size)
			// .printStackTrace();
		}
		Thread t = null;
		CaDoodleFile cf = this;

		t = new Thread() {
			public void run() {
				this.setName("Regeneration Threads");

				try {
					try {
						timeOfLastUpdate = System.currentTimeMillis();
						setRegenerating(true);
						// com.neuronrobotics.sdk.common.Log.error("Regenerating Object from
						// "+source.getType());
						int opIndex = -1;
						for (int i = 0; i < size; i++) {
							CaDoodleOperation op = getOperations().get(i);
							if (source == op) {
								opIndex = i;
								break;
							}
						}
						setCurrentIndex(opIndex);
						boundsCache.clear();
						for (; getCurrentIndex() < size;) {
							int percent = (int) (((double) getCurrentIndex()) / ((double) getOperations().size())
									* 100.0);
							setCurrentIndex(getCurrentIndex() + 1);
							setPercentInitialized(((double) getCurrentIndex()) / size);
							// com.neuronrobotics.sdk.common.Log.error("Regenerating "+currentIndex);
							int currentIndex2 = getCurrentIndex() - 1;
							CaDoodleOperation op = getOperations().get(currentIndex2);
							List<CSG> previouState = getPreviouState();
							if (previouState == null) {
								reportFailure(new IllegalStateException(
										"Cannot regenerate operation " + currentIndex2 + " (" + op.getType()
												+ "): missing previous state at operation " + (currentIndex2 - 1)));
								break;
							}
							getSaveUpdate().renderSplashFrame(percent,
									"Regenerating " + op.getType() + " " + currentIndex2);
							getTimelineImageFile(op).delete();

							// clearCache(op);
							try {
								op.setCaDoodleFile(cf);

								List<CSG> process;
								try {
									process = executeOperation(op, previouState, currentIndex2);
								} catch (Throwable failure) {
									// Preserve the failed timeline step without retaining stale geometry;
									storeResultInCache(op, previouState, currentIndex2 + 1);
									fireOnUpdate(op);
									throw failure;
								}
								storeResultInCache(op, process, currentIndex2 + 1);
								fireOnUpdate(op);
								setSaveImage(getStateAtOperation(op), op);
							} catch (Throwable tr) {
								reportFailure(tr);
							}
						}
						if (getCurrentIndex() != endIndex) {
							restoreReplayCursor(endIndex);
							refreshCalibrationStandsAtCurrentPose();
							fireOnUpdate(getCurrentOperation());
						}
					} catch (Exception ex) {
						reportFailure(ex);
					}

					setRegenerating(false);
					setPercentInitialized(1);
					updateBoM();
					fireSaveSuggestion();
					fireRegenerateDone();
				} catch (Throwable th) {
					reportFailure(th);
					setRegenerating(false);
					fireSaveSuggestion();
					fireRegenerateDone();
				} finally {
					operationCompleted(this);
				}
			}

		};
		operationRunner.add(t);
		t.start();
		return t;
	}

	public Thread regenerateCurrent() throws FailedToApplyOperation {
		if (isOperationRunning()) {
			throw new FailedToApplyOperation("Regenerate failed because operation is running");
		}
		if (initializing) {
			throw new FailedToApplyOperation("Regenerate failed because operation is running");
		}
		CaDoodleOperation op = getCurrentOperation();

		return regenerateFrom(op);

	}

	private void process(CaDoodleOperation op) throws Exception {
		op.setCaDoodleFile(this);
		List<CSG> process = null;
		Exception ex = null;
		try {
			process = executeOperation(op, getCurrentState(), getCurrentIndex());
			if (MakeRobot.class.isInstance(op)) {
				MakeRobot mr = (MakeRobot) op;
				getRobots().put(mr.getName(), mr.getBuilder());
			}
		} catch (Exception ex1) {
			ex = ex1;
		}
		if (process == null) {
			process = getCurrentState();
		}
		if (process.size() == 0) {
			Log.error("Nothing returned in the process step?");
		}
		int currentIndex2 = getCurrentIndex();
		storeResultInCache(op, process, currentIndex2 + 1);
		setCurrentIndex(currentIndex2 + 1);
		fireOnUpdate(op);

		if (ex != null)
			throw ex;
	}

	public boolean isOperationRunning() {
		for (Thread t : operationRunner) {
			if (t.getState() == Thread.State.TERMINATED) {
				operationRunner.remove(t);
				continue;
			}
			if (Thread.currentThread() == t)
				return false;
			return true;
		}
		return false;
	}

	private synchronized void operationCompleted(Thread worker) {
		operationRunner.remove(worker);
		notifyAll();
	}

	public synchronized Thread addOperation(CaDoodleOperation o) throws CadoodleConcurrencyException {
		if (o == null)
			throw new NullPointerException();
		fireOperationStart(o);
		toProcess.add(o);
		if (isOperationRunning()) {
			com.neuronrobotics.sdk.common.Log.error(new Exception("Operation Running, bailing"));
			return operationRunner.get(0);
		}
		Thread t = null;
		t = new Thread() {
			public void run() {
				try {
					timeOfLastUpdate = System.currentTimeMillis();
					while (toProcess.size() > 0) {
						result = OperationResult.APPEND;
						this.setName("addOperation Thread " + toProcess.size());
						CaDoodleOperation op = toProcess.remove(0);
						com.neuronrobotics.sdk.common.Log.debug("Adding Operation " + op);
						if (getCurrentIndex() != getOperations().size()) {
							try {
								fireRegenerateStart(getCurrentOperation());
								setResult(getUserPruneAppendDecision(op));
							} catch (Exception e) {
								reportFailure(e);
								break;
							}
						}
						if (getResult() == OperationResult.APPEND || getResult() == OperationResult.PRUNE) {
							try {
								if (getResult() == OperationResult.PRUNE) {
									int index = getCurrentIndex() - 1;
									if (index >= 0) {
										CaDoodleOperation prev = getOperations().get(index);
										fireRegenerateStart(prev);
									}
								}
								getOperations().add(op);
								process(op);
								new Thread(thumbnailTask(op), "Timeline thumbnail").start();
							} catch (Exception ex) {
								reportFailure(ex);
							}
						}
						if (getResult() == OperationResult.INSERT) {
							getOperations().add(getCurrentIndex(), op);
							try {
								process(op);
								setSaveImage(getCurrentState(), op);
							} catch (Exception e) {
								// TODO Auto-generated catch block
								reportFailure(e);
							}
							try {
								Optional<CaDoodleOperation> nextOperation = getNextOperation();
								if (nextOperation.isPresent()) {
									CaDoodleOperation newOp = nextOperation.get();
									regenerateFrom(newOp).join();
								}
							} catch (InterruptedException e) {
								reportFailure(e);
							}
							fireOnUpdate(getCurrentOperation());
						}
						if (getResult() == OperationResult.ABORT) {
							fireOnUpdate(getCurrentOperation());
						}
					}
					updateBoM();
					fireSaveSuggestion();
					fireRegenerateDone();
				} catch (Throwable t) {
					reportFailure(t);
				} finally {
					operationCompleted(this);
				}

			}
		};
		operationRunner.add(t);
		t.start();
		return t;
	}

	public synchronized Thread deleteOperation(CaDoodleOperation op) throws FailedToApplyOperation {
		if (op == null)
			throw new NullPointerException();
		if (isOperationRunning()) {
			throw new FailedToApplyOperation("Delete failed because operation is running");
		}
		fireOperationStart(op);
		Thread t = null;
		t = new Thread() {
			public void run() {
				try {
					timeOfLastUpdate = System.currentTimeMillis();
					this.setName("deleteOperation Thread " + toProcess.size());
					int index = 0;
					for (int i = 0; i < getOperations().size(); i++)
						if (getOperations().get(i) == op)
							index = i;
					getOperations().remove(op);
					op.pruneCleanup();
					// if (index == getOperations().size())
					// index -= 1;
					if (index < 1)
						index = 1;
					CaDoodleOperation newTar = getOperations().get(index - 1);
					setCurrentIndex(index);
					try {
						regenerateFrom(newTar).join();
					} catch (InterruptedException e) {
						reportFailure(e);
					}
					fireOnUpdate(getCurrentOperation());
					updateBoM();
					fireSaveSuggestion();
				} catch (Throwable t) {
					reportFailure(t);
				} finally {
					operationCompleted(this);
				}
			}
		};
		operationRunner.add(t);
		t.start();
		return t;
	}

	public static CSG getByName(List<CSG> back, String name) throws NameMissingException {
		for (CSG c : back) {
			if (c.getName().contentEquals(name))
				return c;
		}
		throw new NameMissingException("Fail! there was no object named " + name);
	}

	public static int applyToAllConstituantElements(boolean addRet, List<String> targetNames, ArrayList<CSG> back,
			ICadoodleRecursiveEvent p, int depth) {
		HashSet<String> appliedMemory = new HashSet<String>();
		return applyToAllConstituantElements(addRet, targetNames, back, p, depth, appliedMemory);
	}

	public static int applyToAllConstituantElements(boolean addRet, List<String> targetNames, ArrayList<CSG> back,
			ICadoodleRecursiveEvent p, int depth, HashSet<String> appliedMemory) {

		// for (CSG c : back) {
		// c.getStorage().delete("applyToAllConstituantElements");
		// }
		for (int i = 0; i < targetNames.size(); i++) {
			String s = targetNames.get(i);
			try {
				CSG c = getByName(back, s);
				// if (c.isInGroup())
				// continue;
			} catch (NameMissingException e) {
				continue;
			}

			applyToAllConstituantElementsInternal(addRet, s, back, p, depth, appliedMemory);
		}
		// for (CSG c : back) {
		// c.getStorage().delete("applyToAllConstituantElements");
		// }
		return back.size();
	}

	public static int applyToAllConstituantElements(boolean addRet, String targetName, ArrayList<CSG> back,
			ICadoodleRecursiveEvent p, int depth, HashSet<String> appliedMemory) {
		List<String> targetNames = Arrays.asList(targetName);
		return applyToAllConstituantElements(addRet, targetNames, back, p, depth, appliedMemory);
	}

	private static int applyToAllConstituantElementsInternal(boolean addRet, String targetName, ArrayList<CSG> back,
			ICadoodleRecursiveEvent p, int depth, HashSet<String> appliedMemory) {
		if (appliedMemory.contains(targetName))
			return back.size();
		appliedMemory.add(targetName);
		ArrayList<CSG> immutable = new ArrayList<>();
		immutable.addAll(back);
		for (int i = 0; i < immutable.size(); i++) {
			CSG csg = immutable.get(i);

			if (csg == null || csg.isLock())
				continue;
			// if (csg.getStorage().getValue("applyToAllConstituantElements").isPresent()) {
			// Log.error(new Exception("Can not apply op to leaf node twice!"));
			// continue;
			// }
			// boolean inGroup = csg.isInGroup();
			boolean thisCSGIsInGroupNamedAfterTarget = csg.checkGroupMembership(targetName);
			String thisCSGName = csg.getName();
			boolean thisCSGIsTheTarget = thisCSGName.contentEquals(targetName);
			boolean groupResult = csg.isGroupResult();

			if (thisCSGIsTheTarget) {
				// move it
				ArrayList<CSG> tmpToAdd = p.process(csg, depth);
				// csg.getStorage().set("applyToAllConstituantElements", true);
				if (addRet) {
					back.addAll(tmpToAdd);
				} else {
					for (int j = 0; j < back.size(); j++) {
						if (back.get(j).getName().contentEquals(csg.getName())) {
							back.remove(j);
							break;
						}
					}
					back.addAll(tmpToAdd);
				}
				continue;
			}
			if (thisCSGIsInGroupNamedAfterTarget) {
				// composite group
				applyToAllConstituantElements(addRet, thisCSGName, back, p, depth + 1, appliedMemory);
			}
		}
		back.removeAll(Collections.singleton(null));
		return back.size();
	}

	public File getTimelineImageFile(CaDoodleOperation test) {
		for (int i = 0; i < getOperations().size(); i++) {
			CaDoodleOperation key = getOperations().get(i);
			if (key == test) {
				File file = getTimelineImageFile(i - 1);
				return file;
			}
		}
		throw new RuntimeException("File not found!");
	}

	private File getTimelineImageFile(int i) {
		File file = new File(getImageCacheDir(), TIMELINE_IMAGE_VERSION + (i + 1) + ".png");
		return file;
	}

	private OperationResult getUserPruneAppendDecision(CaDoodleOperation op) throws Exception {
		if (op == null)
			throw new NullPointerException();
		OperationResult res = OperationResult.INSERT;
		if (getAccept() != null) {
			res = getAccept().accept();
			if (res == OperationResult.ABORT) {
				return res;
			}
		}
		if (getCurrentIndex() > 0)
			for (int i = getCurrentIndex() - 1; i < getOperations().size(); i++) {
				CaDoodleOperation key = getOperations().get(i);
				if (i >= getCurrentIndex()) {
					clearCache(key);
				}
				File imageCache = getTimelineImageFile(i);
				// System.err.println("Deleting " + imageCache.getAbsolutePath());
				imageCache.delete();
			}
		if (res == OperationResult.PRUNE) {
			List<CaDoodleOperation> subList = (List<CaDoodleOperation>) getOperations().subList(0, getCurrentIndex());
			for (int i = getCurrentIndex(); i < getOperations().size(); i++) {
				getOperations().get(i).pruneCleanup();
			}
			ArrayList<CaDoodleOperation> newList = new ArrayList<CaDoodleOperation>();
			newList.addAll(subList);
			setOperations(newList);
			com.neuronrobotics.sdk.common.Log.error("Pruning forward here!");
			fireSaveSuggestion();
		}
		return res;
	}

	private void storeResultInCache(CaDoodleOperation op, List<CSG> process) {
		storeResultInCache(op, process, opToIndex(op) + 1);
	}

	private void storeResultInCache(CaDoodleOperation op, List<CSG> process, int boundary) {
		storeGeometryInCache(op, process);
		frozenRobotSnapshots.put(boundary, FrozenRobotSnapshot.Capture.at(this, cache.get(op), boundary));
	}

	private void storeGeometryInCache(CaDoodleOperation op, List<CSG> process) {
		ArrayList<CSG> cachedCopy = new ArrayList<CSG>();
		HashSet<String> names = new HashSet<>();
		for (CSG c : process) {
			if (names.contains(c.getName()))
				continue;
			try {
				if (c.getVertCount() == 0)
					continue;
				CSG cachedVer = cloneCSG(c).setStorage(new PropertyStorage()).syncProperties(getCsgDBinstance(), c)
						.setName(c.getName()).setRegenerate(c.getRegenerate()).setID(c);
				if (c.hasManufacturing())
					cachedVer.setManufacturing(c.getManufacturing());
				if (cachedVer.isHole() != c.isHole() || cachedVer.isHide() != c.isHide()) {
					throw new RuntimeException("Lost properties");
				}
				names.add(c.getName());
				cachedCopy.add(cachedVer);
			} catch (Throwable t) {
				Log.error(t);
			}
			// cachedCopy.add(c);
		}
		placeCSGsInCache(op, cachedCopy);

	}

	public static double getFreeMemory() {
		Runtime runtime = Runtime.getRuntime();
		long maxMemory = runtime.maxMemory(); // Maximum memory the JVM will attempt to use
		long totalMemory = runtime.totalMemory(); // Total memory currently allocated to the JVM
		long freeMemory = runtime.freeMemory(); // Free memory within the allocated memory
		long usedMemory = totalMemory - freeMemory; // Actually used memory

		// Calculate the percentage of maximum memory that's currently being used
		return (usedMemory * 100.0) / maxMemory;
	}

	private CSG cloneCSG(CSG dyingCSG) {
		CSG csg = dyingCSG.clone();

		Set<String> params = dyingCSG.getParameters(getCsgDBinstance());
		for (String param : params) {
			boolean existing = false;
			for (String s : csg.getParameters(getCsgDBinstance())) {
				if (s.contentEquals(param))
					existing = true;
			}
			if (!existing) {
				Parameter vals = getCsgDBinstance().get(param);
				if (vals != null)
					csg.setParameter(getCsgDBinstance(), vals,
							getCsgDBinstance().getMapOfparametrics(dyingCSG).get(param));
			}
		}
		if (csg.getName().length() == 0)
			csg.setName(dyingCSG.getName());
		csg.setColor(dyingCSG.getColor());
		return csg;
	}

	public synchronized void back() {
		if (!isBackAvailable())
			return;
		requireHistoryIdle();
		CaDoodleOperation op = getCurrentOperation();
		fireOperationStart(op);
		setCurrentIndex(getCurrentIndex() - 1);
		Log.debug("Back to index " + getCurrentIndex() + " undoing " + op);
		if (ICadoodleOperationUndo.class.isInstance(op)) {
			ICadoodleOperationUndo un = (ICadoodleOperationUndo) op;
			un.undo();
		}
		refreshCalibrationStandsAfter(Collections.singletonList(op));
		boundsCache.clear();
		fireOnUpdate(getCurrentOperation());
		fireSaveSuggestion();
	}

	public synchronized void forward() {
		if (!isForwardAvailable())
			return;
		requireHistoryIdle();
		fireOperationStart(getNextOperation().orElse(getCurrentOperation()));
		setCurrentIndex(getCurrentIndex() + 1);
		Log.debug("Forward to index " + getCurrentIndex() + " redoing " + getCurrentOperation());
		CaDoodleOperation op = getCurrentOperation();
		if (ICadoodleOperationUndo.class.isInstance(op)) {
			ICadoodleOperationUndo un = (ICadoodleOperationUndo) op;
			un.redo();
		}
		refreshCalibrationStandsAfter(Collections.singletonList(op));
		boundsCache.clear();
		fireOnUpdate(getCurrentOperation());
		fireSaveSuggestion();
	}

	public synchronized void moveToOpIndex(int newIndex) {
		if (newIndex < 0 || newIndex >= getOperations().size() || newIndex + 1 == getCurrentIndex())
			return;
		requireHistoryIdle();
		fireOperationStart(getCurrentOperation());
		int ci = getCurrentIndex();
		int ni = newIndex + 1;
		List<CaDoodleOperation> crossed = new ArrayList<>();
		boolean forward = ci < ni;
		if (forward) {
			// redo exactly the ops being crossed: forward() enters
			// operations[newCursor-1], so the already-applied current op at
			// ci-1 must not be redone a second time. The cursor steps with
			// each redo: undo/redo handlers read it to decide applied vs
			// undone, exactly as forward() provides it
			for (int i = ci + 1; i <= ni; i++) {
				try {
					setCurrentIndex(i);
					CaDoodleOperation op = opperations.get(i - 1);
					crossed.add(op);
					if (ICadoodleOperationUndo.class.isInstance(op)) {
						ICadoodleOperationUndo un = (ICadoodleOperationUndo) op;
						un.redo();
					}
				} catch (Exception ex) {
					Log.error(ex);
				}
			}
		} else {
			// undo exactly the ops being crossed, newest first like back()
			// does, stepping the cursor down before each undo: undo handlers
			// read the cursor to decide applied vs undone, exactly as
			// back() provides it. The op inside the target cursor at ni-1
			// must stay applied
			for (int i = ci; i > ni; i--) {
				setCurrentIndex(i - 1);
				CaDoodleOperation op = opperations.get(i - 1);
				crossed.add(op);
				if (ICadoodleOperationUndo.class.isInstance(op)) {
					ICadoodleOperationUndo un = (ICadoodleOperationUndo) op;
					un.undo();
				}
			}
		}
		boundsCache.clear();
		setCurrentIndex(ni);
		refreshCalibrationStandsAfter(crossed);
		fireOnUpdate(getCurrentOperation());
		fireSaveSuggestion();
	}

	private void requireHistoryIdle() {
		if (initializing || isRegenerating() || isOperationRunning())
			throw new IllegalStateException("Cannot navigate history while a modeling operation is running");
	}

	private void refreshCalibrationStandsAfter(List<CaDoodleOperation> crossed) {
		List<CSG> current = getCurrentState();
		cacheRefreshedGeometry(current, CalibrationStandRefresh.afterHistoryChange(this, crossed, current));
	}

	private void refreshCalibrationStandsAtCurrentPose() {
		List<CSG> current = getCurrentState();
		cacheRefreshedGeometry(current, CalibrationStandRefresh.atCurrentPose(this, current));
	}

	private void cacheRefreshedGeometry(List<CSG> previous, List<CSG> refreshed) {
		if (refreshed != previous) {
			storeGeometryInCache(getCurrentOperation(), refreshed);
			FrozenRobotSnapshot.Capture captured = frozenRobotSnapshots.get(getCurrentIndex());
			if (captured != null)
				frozenRobotSnapshots.put(getCurrentIndex(),
						captured.forObjects(cache.get(getCurrentOperation()), getCsgDBinstance()));
			boundsCache.clear();
		}
	}

	public boolean isBackAvailable() {
		return getCurrentIndex() > 1;
	}

	// private void fireCurrentStateOnUpdate() {
	// CaDoodleOperation key = getCurrentOperation();
	// if (key == null)
	// return;
	// com.neuronrobotics.sdk.common.Log.debug("Current operation results: " +
	// key.getType());
	// fireOnUpdate(key, getStateAtOperation(key));
	// }

	public CaDoodleOperation getCurrentOperation() {
		if (getCurrentIndex() == 0)
			return null;
		return getOperations().get(getCurrentIndex() - 1);
	}

	public Optional<CaDoodleOperation> getNextOperation() {
		if (getCurrentIndex() == 0 || getCurrentIndex() == getOperations().size())
			return Optional.empty();
		return Optional.ofNullable(getOperations().get(getCurrentIndex()));
	}

	public boolean isForwardAvailable() {
		return getCurrentIndex() < getOperations().size();
	}

	public File getSelf() {
		if (self == null) {
			try {
				self = File.createTempFile(DownloadManager.sanitizeString(getMyProjectName()), ".doodle");
			} catch (IOException e) {
				// Auto-generated catch block
				com.neuronrobotics.sdk.common.Log.error(e);
			}
		}
		return self;
	}

	public CaDoodleFile setSelf(File self) {
		this.self = self.getAbsoluteFile();
		return this;
	}

	public List<CSG> getCurrentState() {
		return getStateAtOperation(getCurrentOperation());
	}

	public List<CSG> getStateAtOperation(CaDoodleOperation op) {
		if (getCurrentIndex() == 0)
			return new ArrayList<CSG>();
		List<CSG> list = getCachedCSGs(op);
		if (list == null) {
			list = new ArrayList<CSG>();
		}
		return list;
	}

	public List<CSG> getSelect(List<String> selectedSnapshot) {
		List<CSG> cur = getCurrentState();
		ArrayList<CSG> back = new ArrayList<CSG>();
		if (cur != null)
			for (CSG c : cur) {
				for (String s : selectedSnapshot) {
					if (c.getName().contentEquals(s)) {
						back.add(c);
					}
				}
			}
		return back;
	}

	public List<CSG> getPreviouState() {
		if (getCurrentIndex() < 2)
			return new ArrayList<CSG>();
		CaDoodleOperation key = getOperations().get(getCurrentIndex() - 2);

		return getCachedCSGs(key);
	}

	private void fireOnUpdate(CaDoodleOperation op) {
		ArrayList<CSG> toClear = new ArrayList<CSG>();
		for (CSG c : getCurrentState()) {
			for (String s : op.getNamesAddedInThisOperation()) {
				if (c.getName().contentEquals(s))
					toClear.add(c);
			}

		}
		List<CSG> currentState = getStateAtOperation(op);
		if (currentState.size() > 0)
			try {
				getBounds(currentState, workplane, boundsCache, toClear);
			} catch (BoundsComputFailure e) {
				reportFailure(e);
			}
		for (ICaDoodleStateUpdate l : listeners) {
			try {
				l.onUpdate(currentState, op, this);
			} catch (Throwable e) {
				reportFailure(e);
			}
		}
	}

	private void fireOperationStart(CaDoodleOperation source) {
		for (ICaDoodleStateUpdate listener : new ArrayList<>(listeners))
			listener.onOperationStart(source);
		for (MobileBase base : getMobileBases())
			base.stopDrive();
	}

	private void fireSaveSuggestion() {

		for (ICaDoodleStateUpdate l : listeners) {
			try {
				l.onSaveSuggestion();
			} catch (Throwable e) {
				reportFailure(e);
			}
		}
	}

	private void fireInitializationStart() {

		for (ICaDoodleStateUpdate l : listeners) {
			try {
				l.onInitializationStart();
			} catch (Throwable e) {
				reportFailure(e);
			}
		}
	}

	private void fireRegenerateDone() {

		for (ICaDoodleStateUpdate l : listeners) {
			try {
				TickToc.tic("Fire " + l.getClass());
				l.onRegenerateDone();
			} catch (Throwable e) {
				reportFailure(e);
			}
		}
	}

	private void fireRegenerateStart(CaDoodleOperation source) {

		for (ICaDoodleStateUpdate l : listeners) {
			try {
				l.onRegenerateStart(source);
			} catch (Throwable e) {
				reportFailure(e);
			}
		}
	}

	private void fireWorkplaneChange() {

		for (ICaDoodleStateUpdate l : listeners) {
			try {
				l.onWorkplaneChange(workplane);
			} catch (Throwable e) {
				reportFailure(e);
			}
		}
	}

	public String getMyProjectName() {
		return projectName;
	}

	public CaDoodleFile setProjectName(String projectName) {
		this.projectName = projectName;
		return this;
	}

	public String toJson() {
		String ret = null;
		synchronized (this) {
			ret = gson.toJson(this);
		}
		return ret;
	}

	public File save() throws IOException, SaveOverwriteException {
		return save(false);
	}

	/** Waits for the save slot; call from a background thread. */
	public File saveWhenReady() throws IOException, SaveOverwriteException, InterruptedException {
		saveLock.lockInterruptibly();
		try {
			return save();
		} finally {
			saveLock.unlock();
		}
	}

	public File save(boolean ignoreUninitialized) throws IOException, SaveOverwriteException {
		if (!saveLock.tryLock())
			throw new SaveOverwriteException("Saving right now");
		try {
			return saveLocked(ignoreUninitialized);
		} finally {
			saveLock.unlock();
		}
	}

	private File saveLocked(boolean ignoreUninitialized) throws IOException, SaveOverwriteException {
		if (!isInitialized() && !ignoreUninitialized)
			throw new SaveOverwriteException("Uninitialized");
		if (initializing && !ignoreUninitialized)
			throw new SaveOverwriteException("Still initializing");
		if (isSaveing())
			throw new SaveOverwriteException("Saving right now");
		setSaveing(true);
		try {
			if (timeCreated < 0)
				timeCreated = System.currentTimeMillis();
			String contents = toJson();
			FileUtils.write(getSelf(), contents, StandardCharsets.UTF_8, false);
			try {
				if (getCsgDBinstance().getDatabase().size() > 0)
					getCsgDBinstance().saveDatabase();
			} catch (Exception e) {
				Log.error(e);
			}
			if (getBom() != null)
				getBom().save();
			List<CSG> currentState = getCurrentState();

			String string = get3mfThumbnailLocation();

			CSG.toThreeMF(currentState, false, Paths.get(string));
			// }
			int num = 0;
			for (int i = 0; i < opperations.size(); i++) {
				num = ensureImageFileExista(num, i);
			}

			// if (isTimelineOpen())
			// getSaveUpdate().renderSplashFrame(100, "Doodle save Done ");

		} catch (Throwable t) {
			Log.error(t);
			throw new SaveOverwriteException(t);
		} finally {
			setSaveing(false);
		}
		return getSelf();
	}

	public void ensureImageFileExists(int i) {
		ensureImageFileExista(0, i);
	}

	private int ensureImageFileExista(int num, int i) {
		File f = getTimelineImageFile(i);
		CaDoodleOperation op = opperations.get(i);
		if (!f.exists() && cache.get(op) != null)
			try {
				int percent = (int) (((double) i) / ((double) opperations.size()) * 100.0);
				List<CSG> process = getCachedCSGs(op);
				num++;
				// if (isTimelineOpen())
				// getSaveUpdate().renderSplashFrame(percent, "Save Timeline Image " + i +
				// ".png");
				// else
				Log.debug(percent + " Save Timeline Image " + i + ".png");
				setSaveImage(process, op);

			} catch (IOException e) {
				// Auto-generated catch block
				com.neuronrobotics.sdk.common.Log.error(e);
			}
		return num;
	}

	public File getBomFile() {
		return getBom().getBomFile();
	}

	public File getBomCsv() {
		return getBom().getBomCsv();
	}

	public File get3mfThumbnailFile() {
		File back = new File(get3mfThumbnailLocation());
		return back;
	}

	public String get3mfThumbnailLocation() {
		File folder = getSelf().getAbsoluteFile().getParentFile();
		if (!folder.exists())
			folder.mkdirs();
		String string = folder.getAbsolutePath() + delim() + "thumbnail.3mf";
		return string;
	}

	Runnable thumbnailTask(CaDoodleOperation operation) {
		List<CSG> snapshot = getStateAtOperation(operation);
		int index = opperations.indexOf(operation);
		return () -> {
			try {
				setSaveImage(snapshot, operation, index);
			} catch (IOException failure) {
				reportFailure(failure);
			}
		};
	}

	private boolean isThumbnailCurrent(int index, CaDoodleOperation operation, List<CSG> snapshot) {
		return index >= 0 && index < opperations.size() && opperations.get(index) == operation
				&& cache.get(operation) == snapshot;
	}

	private void setSaveImage(List<CSG> currentState, CaDoodleOperation op) throws IOException {
		setSaveImage(currentState, op, opperations.indexOf(op));
	}

	private void setSaveImage(List<CSG> currentState, CaDoodleOperation op, int currentIndex2) throws IOException {
		if (getSelf() == null)
			return;
		if (!isThumbnailCurrent(currentIndex2, op, currentState))
			return;
		File parent = getSelf().getAbsoluteFile().getParentFile();

		File imageCache = getTimelineImageFile(op);
		File image = new File(parent.getAbsolutePath() + delim() + "snapshot.png");

		if (imageCache.exists())
			return;
		try {
			WritableImage image2 = loadingImageFromUIThread(currentState, imageCache);
			if (image2 != null && isThumbnailCurrent(currentIndex2, op, currentState)) {
				BufferedImage bufferedImage = SwingFXUtils.fromFXImage(image2, null);
				try {
					ImageIO.write(bufferedImage, "png", imageCache);
				} catch (IOException e) {
					// com.neuronrobotics.sdk.common.Log.error("Error saving image: " +
					// e.getMessage());
					reportFailure(e);
					return;
				}
				do {
					try {
						Thread.sleep(10);
					} catch (InterruptedException e) {
						reportFailure(e);
						return;
					}
				} while (!imageCache.exists());
				if (getOperations().get(getOperations().size() - 1) == op) {
					Files.copy(imageCache.toPath(), image.toPath(), StandardCopyOption.REPLACE_EXISTING);
				}
				Log.debug("Thumbnail saved successfully to " + imageCache.getAbsolutePath());
				fireTimelineUpdateListeners(currentIndex2, image2, op);
			}
		} catch (Throwable t) {
			reportFailure(t);
		}
	}

	private void fireTimelineUpdateListeners(int number, WritableImage image, CaDoodleOperation operation) {
		for (ICaDoodleStateUpdate s : listeners) {
			s.onTimelineUpdate(number, image, operation, this);
		}
	}

	public WritableImage loadImageFromFile() {
		try {
			File parent = getSelf().getAbsoluteFile().getParentFile();
			File image = new File(parent.getAbsolutePath() + delim() + "snapshot.png");

			if (image.exists()) {
				BufferedImage bufferedImage = ImageIO.read(image);
				if (bufferedImage != null) {
					img = SwingFXUtils.toFXImage(bufferedImage, null);
				}
			}

		} catch (Exception e) {
			com.neuronrobotics.sdk.common.Log.error("Error loading image: " + e.getMessage());
			// com.neuronrobotics.sdk.common.Log.error(e);
		}
		if (img == null) {
			img = new WritableImage(10, 10);
			Log.error("Cadoodle File Image failed to read");
		}
		return img;
	}

	public Bounds getBounds(List<CSG> incoming) throws BoundsComputFailure {
		return getBounds(incoming, getWorkplane(), getBoundsCache(), null);
	}

	static Bounds getBounds(List<CSG> incoming, TransformNR frame, HashMap<String, Bounds> cache, List<CSG> toClear)
			throws BoundsComputFailure {
		if (cache == null)
			throw new BoundsComputFailure("Cache is null");
		Vector3d min = null;
		Vector3d max = null;
		// TickToc.tic("getSellectedBounds "+incoming.size());

		for (CSG csg : incoming) {
			// if (csg.isHide() || csg.isInGroup()) {
			// // Log.debug("Skipping bounds for " + csg.getName() + " hide:" + csg.isHide()
			// +
			// // " in group:"
			// // + csg.isInGroup());
			// continue;
			// }
			boolean forceClear = false;
			if (toClear != null)
				for (CSG tc : toClear)
					if (tc.getName().contentEquals(csg.getName()))
						forceClear = true;
			if (cache.get(csg.getName()) == null || forceClear || cache.size() == 0) {
				if (Platform.isFxApplicationThread())
					Log.error(new RuntimeException("Computed bounds in UI thread!"));
				// else
				// Log.debug("Computing bounds for " + csg.getName());
				// Log.error(new RuntimeException("Computing bounds for " + csg.getName()));
				Transform inverse = TransformFactory.nrToCSG(frame).inverse();

				if (csg.hasManipulator()) {
					Affine af;
					try {
						af = csg.getManipulator();
						TransformNR afNR = TransformFactory.affineToNr(af);
						inverse = TransformFactory.nrToCSG(afNR.inverse().times(frame)).inverse();
					} catch (MissingManipulatorException e) {
						// TODO Auto-generated catch block
						e.printStackTrace();
					}
				}
				cache.put(csg.getName(), csg.transformed(inverse).getBounds());
			}
			Bounds b = cache.get(csg.getName());
			if (b == null)
				throw new BoundsComputFailure("Failed to find bounds in cache!!");
			Vector3d min2 = b.getMin().clone();
			Vector3d max2 = b.getMax().clone();
			if (min == null && min2 != null)
				min = min2.clone();
			if (max == null && max2 != null)
				max = max2.clone();
			if (min2.x < min.x)
				min.x = min2.x;
			if (min2.y < min.y)
				min.y = min2.y;
			if (min2.z < min.z)
				min.z = min2.z;
			if (max.x < max2.x)
				max.x = max2.x;
			if (max.y < max2.y)
				max.y = max2.y;
			if (max.z < max2.z)
				max.z = max2.z;
			// TickToc.tic("Bounds for "+c.getName());
			if (min == null || max == null) {
				Log.error("Failed to find bounds!");
				throw new BoundsComputFailure("Failed to find bounds!!");
			}
		}
		if (min == null || max == null)
			throw new BoundsComputFailure("Failed to get bounds for objects: " + incoming);
		return new Bounds(min, max);
	}

	private javafx.scene.image.WritableImage loadingImageFromUIThread(List<CSG> currentState, File destination) {

		if (currentState == null || imageEngine == null)
			throw new RuntimeException("Can not be null");
		ArrayList<javafx.scene.image.WritableImage> holder = new ArrayList<WritableImage>();

		try {
			holder.add(imageEngine.get(getCsgDBinstance(), currentState, destination));
		} catch (Exception ex) {
			Log.error(ex);
			holder.add(new WritableImage(100, 100));
		}
		return holder.get(0);
	}

	public static CaDoodleFile fromJsonString(String content) throws Exception {
		return fromJsonString(content, null, null, true);
	}

	public static CaDoodleFile fromJsonString(String content, ICaDoodleStateUpdate listener, File self,
			boolean initialize) throws Exception {
		CaDoodleFile file = gson.fromJson(content, TT_CaDoodleFile);
		if (file == null) {
			file = new CaDoodleFile();
			file.setProjectName(RandomStringFactory.getNextRandomName());
			file.getTimeCreated();
		}
		if (listener != null) {
			file.addListener(listener);
		}
		if (self != null) {
			file.setSelf(self);
		}
		if (initialize) {
			file.initialize();
		}
		return file;
	}

	public static CaDoodleFile fromFile(File f) throws Exception {
		return fromFile(f, null, true);
	}

	public static String getProjectName(File f) throws Exception {
		com.neuronrobotics.sdk.common.Log.debug("CaDoodle file reading from " + f.getAbsolutePath());
		String content = FileUtils.readFileToString(f, StandardCharsets.UTF_8);
		CaDoodleFile file = fromJsonString(content, null, f, false);
		return file.getMyProjectName();
	}

	public static CaDoodleFile fromFile(File f, ICaDoodleStateUpdate listener, boolean initialize) throws Exception {
		com.neuronrobotics.sdk.common.Log.debug("CaDoodle file loading from " + f.getAbsolutePath());
		String content = FileUtils.readFileToString(f, StandardCharsets.UTF_8);
		CaDoodleFile file = fromJsonString(content, listener, f, initialize);
		return file;
	}

	public ArrayList<CaDoodleOperation> getOperations() {
		return opperations;
	}

	public void setOperations(ArrayList<CaDoodleOperation> operations) {
		this.opperations = operations;
		currentIndex = operations.size();
	}

	public TransformNR getWorkplane() {
		if (workplane == null)
			workplane = new TransformNR();
		return workplane;
	}

	public static boolean isWorkplaneNotOrigin(TransformNR w) {
		try {
			double epsilon = 0.1;
			RotationNR r = w.getRotation();
			if ((Math.abs(w.getZ()) > epsilon))
				return true;

			double abs2 = Math.abs(r.getRotationElevationDegrees());
			double abs3 = Math.abs(r.getRotationTiltDegrees());

			boolean b = (abs2 > epsilon) || (abs3 > epsilon);
			if (b)
				return true;
		} catch (Exception ex) {
			Log.error(ex);
		}
		return false;
	}

	public void setWorkplane(TransformNR workplane) {
		if (!isWorkplaneNotOrigin(workplane)) {
			workplane = new TransformNR();
		}
		this.workplane = workplane;
		try {
			// clear all bounds and recompute with the workplane
			if (!getCurrentState().isEmpty())
				getBounds(getCurrentState(), workplane, boundsCache, getCurrentState());
		} catch (BoundsComputFailure e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}
		fireWorkplaneChange();
		fireSaveSuggestion();
	}

	public int getCurrentIndex() {
		return currentIndex;
	}

	public void setCurrentIndex(int currentIndex) {
		// if(currentIndex==0)
		// new Exception("Current Index set to " + currentIndex).printStackTrace();
		if ((currentIndex - 1) >= getOperations().size())
			throw new RuntimeException("Fail! Can not set an index greater than the available operations");
		this.currentIndex = currentIndex;
	}

	public javafx.scene.image.WritableImage getImage() {
		return img;
	}

	public javafx.scene.image.WritableImage setImage(javafx.scene.image.WritableImage img) {
		this.img = img;
		return img;
	}

	public boolean isInitialized() {
		return !(percentInitialized < 1) && !initializing;
	}

	/**
	 * A value from 0 to 1 representing how complete the initialization is
	 *
	 * @return
	 */
	public double getPercentInitialized() {
		return percentInitialized;
	}

	private void setPercentInitialized(double percentInitialized) {
		if (percentInitialized > 1 || percentInitialized < 0)
			throw new NumberFormatException("Number must be between 0 and 1");
		this.percentInitialized = percentInitialized;
	}

	/** Epoch milliseconds of the latest ActiveProject open; -1 for projects never recorded. */
	public long getTimeLastOpened() {
		return timeLastOpened;
	}

	/** Records the opening in memory; normal project saves persist the timestamp. */
	public void recordOpened(long timestamp) {
		timeLastOpened = timestamp;
	}

	public long getTimeCreated() {
		if (timeCreated < 0) {
			timeCreated = System.currentTimeMillis();
		}
		return timeCreated;
	}

	public boolean isRegenerating() {
		return regenerating;
	}

	private void setRegenerating(boolean regenerating) {
		this.regenerating = regenerating;
	}

	public TransformNR getRulerLocation() {
		return rulerLocation;
	}

	public void setRulerLocation(TransformNR rulerLocation) {
		rulerLocation.setRotation(new RotationNR());
		this.rulerLocation = rulerLocation;
		com.neuronrobotics.sdk.common.Log.debug("Setting Ruler Location " + rulerLocation);
		// com.neuronrobotics.sdk.common.Log.error(new Exception());
		fireWorkplaneChange();
		fireSaveSuggestion();
	}

	public IAcceptPruneForward getAccept() {
		return accept;
	}

	public void setAccept(IAcceptPruneForward accept) {
		this.accept = accept;
	}

	public long timeSinceLastUpdate() {
		return System.currentTimeMillis() - timeOfLastUpdate;
	}

	public OperationResult getResult() {
		return result;
	}

	public void setResult(OperationResult result) {
		this.result = result;
	}

	public ICadoodleSaveStatusUpdate getSaveUpdate() {
		if (saveUpdate == null)
			return defaultSaver;
		return saveUpdate;
	}

	public void setSaveUpdate(ICadoodleSaveStatusUpdate saveUpdate) {
		this.saveUpdate = saveUpdate;
	}

	public void setTimelineVisible(boolean timelineOpen) {
		Log.debug("Setting timeline state " + timelineOpen);
		this.timelineOpen = timelineOpen;
	}

	public boolean isTimelineOpen() {
		return timelineOpen;
	}

	public void setTimeCreated(long timeCreated) {
		this.timeCreated = timeCreated;
	}

	/**
	 * @return the robots
	 */
	public HashMap<String, MobileBaseBuilder> getRobots() {
		return robots;
	}

	/**
	 * @param robots the robots to set
	 */
	public void setRobots(HashMap<String, MobileBaseBuilder> robots) {
		this.robots = robots;
	}

	public CSGDatabaseInstance getCsgDBinstance() {
		if (csgDBinstance == null) {
			if (self == null) {
				try {
					self = Files.createTempFile("temp", ".doodle").toFile();
					Log.error("Failed to have a file! " + self.getAbsolutePath());
				} catch (IOException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
			}
			File parent = self.getAbsoluteFile().getParentFile();
			if (!parent.exists()) {
				parent.mkdirs();
			}
			File db = new File(parent.getAbsolutePath() + delim() + "CSGdatabase.json");
			if (!db.exists())
				try {
					db.createNewFile();
				} catch (IOException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
			this.csgDBinstance = (new CSGDatabaseInstance(db));
		}
		return csgDBinstance;
	}

	// private void setCsgDBinstance(CSGDatabaseInstance csgDBinstance) {
	// this.csgDBinstance = csgDBinstance;
	// }

	public File getObjectDir() {
		if (objectDir == null) {
			File parent = getSelf().getAbsoluteFile().getParentFile();
			objectDir = new File(parent.getAbsolutePath());
		}
		return objectDir;
	}

	public File getImageCacheDir() {
		if (imageCacheDir == null) {
			File parent = getSelf().getAbsoluteFile().getParentFile();
			imageCacheDir = (new File(parent.getAbsolutePath() + delim() + "timeline"));
			if (!imageCacheDir.exists())
				imageCacheDir.mkdir();
		}
		return imageCacheDir;
	}

	public VitaminBomManager getBom() {
		if (bom == null) {
			bom = CaDoodleFile.getBillOfMaterials(this);
		}
		updateBoM();
		return bom;
	}

	public File getIgnoreFile() {
		return new File(getSelf().getParent() + delim() + "ignoreMeInProjectManager");
	}

	public boolean isIgnore() {
		return getIgnoreFile().exists();
	}

	public void setIgnore() {
		File f = getIgnoreFile();
		if (!f.exists())
			try {
				f.createNewFile();
			} catch (IOException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}
	}

	public void clearIgnore() {
		File f = getIgnoreFile();
		if (f.exists())
			try {
				f.delete();
			} catch (Exception e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}
	}

	public static ImagePorviderInterface getImageEngine() {
		if (imageEngine == null)
			setImageEngine(new ThumbnailImage());
		return imageEngine;
	}

	public static void setImageEngine(ImagePorviderInterface ie) {
		imageEngine = ie;
	}

	public CaDoodleParameters getParameters() {
		if (parameters == null)
			parameters = new CaDoodleParameters();
		parameters.setDb(csgDBinstance);
		return parameters;
	}

	public HashMap<String, Bounds> getBoundsCache() {
		return boundsCache;
	}

	public double getTextResolutionPoints() {
		return TextResolutionPoints;
	}

	public void setTextResolutionPoints(double textResolutionPoints) {
		TextResolutionPoints = textResolutionPoints;
		BezierPath.setMaximumInterpolationStep((double) getTextResolutionPoints());
		Log.debug("Setting path resolution to " + TextResolutionPoints);
	}

	public boolean isSaveing() {
		return saveing;
	}

	public void setSaveing(boolean saveing) {
		this.saveing = saveing;
	}

	public HashSet<Integer> getFrozenSteps() {
		if (frozenSteps == null)
			frozenSteps = new HashSet<Integer>();
		return frozenSteps;
	}

}
