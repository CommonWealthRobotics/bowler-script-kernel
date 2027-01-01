package com.neuronrobotics.bowlerstudio.physics;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import javax.xml.bind.JAXBException;

import com.neuronrobotics.bowlerstudio.BowlerKernel;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.creature.IRenderSynchronizationEvent;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MaterialMassCalculator;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.ICaDoodleStateUpdate;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import eu.mihosoft.vrl.v3d.CSG;
import com.neuronrobotics.sdk.addons.kinematics.VitaminFrame;
import eu.mihosoft.vrl.v3d.MissingManipulatorException;
import javafx.application.Platform;
import javafx.scene.image.WritableImage;
import javafx.scene.transform.Affine;

/** Simulates a snapshot of the visible timeline state without replacing its CAD. */
public class CaDoodlePhysicsManager implements AutoCloseable {
	public enum State {
		STOPPED, STARTING, RUNNING, PAUSED, ERROR
	}
	public interface Listener {
		void onStateChanged(State state);

		void onError(Throwable error);
	}

	/** Engine boundary keeps lifecycle testable without loading native MuJoCo. */
	protected interface Engine {
		void initialize() throws Exception;

		void activate();

		void deactivate();

		void step(boolean forceDisplay);

		long timestepMillis();

		void close();

		void restore();
	}

	private static final class Session {
		final Engine engine;
		final java.util.concurrent.CompletableFuture<Void> cleanup = new java.util.concurrent.CompletableFuture<>();
		boolean ready;
		boolean closed;
		boolean restored;
		Session(Engine engine) {
			this.engine = engine;
		}

		synchronized void closeReady() {
			if (ready && !closed) {
				closed = true;
				try {
					engine.close();
				} finally {
					completeCleanup();
				}
			}
		}

		synchronized void restored() {
			restored = true;
			completeCleanup();
		}

		private void completeCleanup() {
			if (closed && restored)
				cleanup.complete(null);
		}
	}

	private final CaDoodleFile file;
	private final File workingDirectory;
	private final CaDoodlePhysicsDisplay display;
	private final Object lock = new Object();
	private final List<Listener> listeners = new CopyOnWriteArrayList<Listener>();
	private final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors
			.newSingleThreadExecutor(runnable -> {
				Thread thread = new Thread(runnable, "cadoodle-physics");
				thread.setDaemon(true);
				return thread;
			});
	private volatile State state = State.STOPPED;
	private volatile java.util.concurrent.CompletableFuture<Void> cleanup = java.util.concurrent.CompletableFuture
			.completedFuture(null);
	private Session simulation;
	private Session restoring;
	private boolean disposed;
	private int pendingSteps;
	private final ICaDoodleStateUpdate fileListener = new ICaDoodleStateUpdate() {
		public void onOperationStart(CaDoodleOperation source) {
			stop();
		}

		public void onInitializationStart() {
			stop();
		}

		public void onRegenerateStart(CaDoodleOperation source) {
			stop();
		}

		public void onUpdate(List<CSG> parts, CaDoodleOperation source, CaDoodleFile updated) {
		}

		public void onSaveSuggestion() {
		}

		public void onInitializationDone() {
		}

		public void onRegenerateDone() {
		}

		public void onWorkplaneChange(TransformNR workplane) {
		}

		public void onTimelineUpdate(int count, WritableImage image) {
		}
	};

	public CaDoodlePhysicsManager(CaDoodleFile file, File workingDirectory) {
		this(file, workingDirectory, CaDoodlePhysicsDisplay.cachedMeshes());
	}

	public CaDoodlePhysicsManager(CaDoodleFile file, File workingDirectory, CaDoodlePhysicsDisplay display) {
		if (file == null)
			throw new IllegalArgumentException("A project is required");
		this.file = file;
		this.workingDirectory = workingDirectory;
		this.display = Objects.requireNonNull(display, "display");
		file.addListener(fileListener);
	}

	public State getState() {
		return state;
	}

	public void addListener(Listener listener) {
		listeners.add(listener);
	}

	public void removeListener(Listener listener) {
		listeners.remove(listener);
	}

	/** Notifications may arrive on the caller or simulation thread; dispatch UI work. */
	private void changeState(State next) {
		state = next;
		for (Listener listener : listeners) {
			try {
				listener.onStateChanged(next);
			} catch (RuntimeException error) {
				error.printStackTrace();
			}
		}
	}

	protected Engine createEngine() throws Exception {
		return new Scene(file, workingDirectory, display);
	}

	/** Completes only after native cleanup and display restoration, including canceled startup. */
	public java.util.concurrent.CompletableFuture<Void> getCleanupCompletion() {
		return cleanup;
	}

	public void start() {
		synchronized (lock) {
			if (disposed || restoring != null || (state != State.STOPPED && state != State.ERROR))
				return;
			try {
				if (file.isOperationRunning() || file.isRegenerating() || file.isInitializing()) {
					throw new IllegalStateException("Wait for the project operation to finish before starting physics");
				}
				final Session session = new Session(createEngine());
				cleanup = session.cleanup;
				simulation = session;
				pendingSteps = 0;
				changeState(State.STARTING);
				worker.execute(() -> run(session));
			} catch (Throwable error) {
				changeState(State.ERROR);
				reportError(error);
			}
		}
	}

	private void run(Session session) {
		try {
			try {
				session.engine.initialize();
			} finally {
				synchronized (session) {
					session.ready = true;
				}
			}
			boolean canceled;
			synchronized (lock) {
				canceled = session != simulation;
				if (!canceled) {
					session.engine.activate();
					changeState(State.RUNNING);
				}
			}
			if (canceled) {
				session.closeReady();
				return;
			}
			while (true) {
				long start = System.nanoTime();
				boolean singleStep;
				synchronized (lock) {
					if (session != simulation)
						return;
					singleStep = state == State.PAUSED;
					if (state == State.PAUSED) {
						if (pendingSteps == 0) {
							lock.wait();
							continue;
						}
						pendingSteps--;
					} else if (state != State.RUNNING)
						return;
				}
				synchronized (session) {
					if (!session.closed)
						session.engine.step(singleStep);
				}
				long remaining = session.engine.timestepMillis() - (System.nanoTime() - start) / 1000000;
				if (remaining > 0)
					Thread.sleep(remaining);
			}
		} catch (Throwable error) {
			boolean canceled;
			synchronized (lock) {
				canceled = session != simulation;
			}
			if (canceled) {
				session.closeReady();
				return;
			}
			terminate(session, State.ERROR, error);
		}
	}

	public void pause() {
		synchronized (lock) {
			if (restoring == null && state == State.RUNNING)
				changeState(State.PAUSED);
		}
	}

	public void resume() {
		synchronized (lock) {
			if (restoring == null && state == State.PAUSED) {
				changeState(State.RUNNING);
				lock.notifyAll();
			}
		}
	}

	public void step() {
		synchronized (lock) {
			if (restoring != null || state != State.PAUSED)
				return;
			pendingSteps++;
			lock.notifyAll();
		}
	}

	/** Invalidates startup immediately; waits only for an in-flight tick and display restoration. */
	public void stop() {
		Session previous;
		synchronized (lock) {
			previous = restoring != null ? restoring : simulation;
			if (previous == null) {
				if (!disposed)
					changeState(State.STOPPED);
				return;
			}
		}
		terminate(previous, State.STOPPED, null);
	}

	private void terminate(Session previous, State next, Throwable error) {
		synchronized (lock) {
			if (previous != simulation && previous != restoring)
				return;
			if (previous == simulation) {
				simulation = null;
				restoring = previous;
				previous.engine.deactivate();
				lock.notifyAll();
			}
		}
		try {
			previous.closeReady();
		} catch (RuntimeException failure) {
			reportError(failure);
		}
		runOnDisplayAndWait(() -> {
			synchronized (lock) {
				if (restoring != previous)
					return;
				try {
					previous.engine.restore();
				} finally {
					restoring = null;
					changeState(next);
					previous.restored();
				}
				if (error != null)
					reportError(error);
			}
		});
	}

	private void reportError(Throwable error) {
		for (Listener listener : listeners) {
			try {
				listener.onError(error);
			} catch (RuntimeException failure) {
				failure.printStackTrace();
			}
		}
	}

	public void close() {
		synchronized (lock) {
			disposed = true;
		}
		stop();
		file.removeListener(fileListener);
		worker.shutdown();
		listeners.clear();
	}

	protected void runOnDisplayAndWait(Runnable action) {
		if (Platform.isFxApplicationThread()) {
			action.run();
			return;
		}
		CountDownLatch done = new CountDownLatch(1);
		BowlerKernel.runLater(() -> {
			try {
				action.run();
			} finally {
				done.countDown();
			}
		});
		boolean interrupted = false;
		for (;;) {
			try {
				done.await();
				break;
			} catch (InterruptedException error) {
				interrupted = true;
			}
		}
		if (interrupted)
			Thread.currentThread().interrupt();
	}

	public static boolean isFixed(CSG part) {
		return !part.hasManipulator() && part.getMinZ() < 0.001;
	}

	private static Affine manipulator(CSG part) {
		try {
			return part.getManipulator();
		} catch (MissingManipulatorException error) {
			throw new IllegalStateException(error);
		}
	}

	private static final class Binding {
		final CSG part;
		final Affine affine;
		final TransformNR offset;
		final boolean temporary;
		Binding(CSG part, Affine affine, TransformNR offset, boolean temporary) {
			this.part = part;
			this.affine = affine;
			this.offset = offset;
			this.temporary = temporary;
		}
	}

	static final class Scene extends MuJoCoPhysicsManager implements Engine {
		private final CaDoodleFile project;
		private Optional<MaterialMassCalculator> materials = Optional.empty();
		private final KinematicVitaminPlacement vitamins;
		private final List<MobileBase> projectBases;
		private boolean vitaminsPrepared;
		private final CaDoodlePhysicsDisplay display;
		private final List<CSG> visible = new ArrayList<CSG>();
		private final Map<LinkConfiguration, ArrayList<CSG>> linkParts = new IdentityHashMap<LinkConfiguration, ArrayList<CSG>>();
		private final Map<MobileBase, Boolean> visibleBases = new IdentityHashMap<MobileBase, Boolean>();
		private final Map<MobileBase, String> baseNames = new IdentityHashMap<MobileBase, String>();
		private final Map<String, MobileBase> animatedBases = new LinkedHashMap<String, MobileBase>();
		private final Set<MobileBase> followers = Collections.newSetFromMap(new IdentityHashMap<MobileBase, Boolean>());
		private final Set<LinkConfiguration> requiredLinks = Collections
				.newSetFromMap(new IdentityHashMap<LinkConfiguration, Boolean>());
		private final Set<Affine> robotFrames = Collections.newSetFromMap(new IdentityHashMap<Affine, Boolean>());
		private final Map<Affine, Affine> original = new IdentityHashMap<Affine, Affine>();
		private final Map<String, List<Binding>> bindings = new LinkedHashMap<String, List<Binding>>();
		private final Map<CSG, CSG> sourceParts = new IdentityHashMap<CSG, CSG>();
		private final Set<CSG> mapped = Collections.newSetFromMap(new IdentityHashMap<CSG, Boolean>());
		private volatile boolean active;
		private boolean timeProvidersActive;
		private final Set<MobileBaseCadManager> renderManagers = Collections
				.newSetFromMap(new IdentityHashMap<MobileBaseCadManager, Boolean>());
		private final Map<String, TransformNR> displayedPoses = new LinkedHashMap<String, TransformNR>();
		private boolean renderSyncRegistered;
		private final IRenderSynchronizationEvent renderSync = manager -> {
			if (!active)
				return;
			for (Map.Entry<String, TransformNR> entry : displayedPoses.entrySet())
				applyPose(entry.getKey(), entry.getValue());
		};

		Scene(CaDoodleFile file, File directory) throws IOException, JAXBException {
			this(file, directory, CaDoodlePhysicsDisplay.cachedMeshes());
		}

		Scene(CaDoodleFile file, File directory, CaDoodlePhysicsDisplay display) throws IOException, JAXBException {
			this(file, directory, display, KinematicVitaminPlacement.usingDatabase(file.getCsgDBinstance()));
		}

		Scene(CaDoodleFile file, File directory, CaDoodlePhysicsDisplay display, KinematicVitaminPlacement vitamins)
				throws IOException, JAXBException {
			super(file.getCsgDBinstance(), "cadoodle-physics", new ArrayList<MobileBase>(file.getMobileBases()),
					new ArrayList<CSG>(), new ArrayList<CSG>(), directory);
			project = file;
			this.vitamins = vitamins;
			projectBases = new ArrayList<MobileBase>(file.getMobileBases());
			this.display = Objects.requireNonNull(display, "display");
			for (CSG part : file.getCurrentState()) {
				if (part.isHide() || part.isInGroup() || part.isHole()
						|| part.getStorage().getValue("no-physics").isPresent())
					continue;
				visible.add(part);
				if (part.hasManipulator()) {
					Affine affine = manipulator(part);
					original.put(affine, new Affine(affine));
				}
			}
			Set<MobileBase> visited = Collections.newSetFromMap(new IdentityHashMap<MobileBase, Boolean>());
			for (MobileBase base : bases)
				index(base, visited);
			bases.removeIf(base -> !Boolean.TRUE.equals(visibleBases.get(base)) || followers.contains(base));
			int index = 0;
			for (CSG part : visible) {
				if (part.hasManipulator()) {
					if (!robotFrames.contains(manipulator(part))) {
						throw new IllegalArgumentException("Visible part '" + part.getName()
								+ "' has a manipulator that does not belong to a project mobile-base frame");
					}
					continue;
				}
				if (isFixed(part)) {
					fixedObjects.add(part);
					continue;
				}
				CSG geometry = part.transformed(TransformFactory.nrToCSG(new TransformNR()));
				geometry.setName("part-" + index++);
				sourceParts.put(geometry, part);
				freeObjects.add(geometry);
			}
		}

		private boolean hasVisibleFrame(Affine frame) {
			for (CSG part : visible)
				if (part.hasManipulator() && manipulator(part) == frame)
					return true;
			return false;
		}

		private void addVitamins(List<CSG> parts, Affine frame) {
			if (!parts.isEmpty())
				original.putIfAbsent(frame, new Affine(frame));
			for (CSG part : parts) {
				part.setManipulator(frame);
				visible.add(part);
			}
		}

		void prepareVitamins() {
			if (vitaminsPrepared)
				return;
			Set<MobileBase> visited = Collections.newSetFromMap(new IdentityHashMap<MobileBase, Boolean>());
			for (MobileBase base : projectBases)
				loadVitamins(base, visited);
			bases.clear();
			bases.addAll(projectBases);
			baseNames.clear();
			animatedBases.clear();
			visibleBases.clear();
			linkParts.clear();
			requiredLinks.clear();
			followers.clear();
			visited.clear();
			for (MobileBase base : projectBases)
				index(base, visited);
			bases.removeIf(base -> !Boolean.TRUE.equals(visibleBases.get(base)) || followers.contains(base));
			vitaminsPrepared = true;
		}

		private void loadVitamins(MobileBase base, Set<MobileBase> visited) {
			if (!visited.add(base))
				return;
			addVitamins(vitamins.placeBase(base), (Affine) base.getRootListener());
			for (DHParameterKinematics chain : base.getAllDHChains()) {
				for (int i = 0; i < chain.getNumberOfLinks(); i++) {
					LinkConfiguration configuration = chain.getAbstractLink(i).getLinkConfiguration();
					if (configuration.getVitamins().isEmpty())
						continue;
					Map<VitaminFrame, List<CSG>> placed = vitamins.placeLink(configuration,
							chain.getDHStep(i).inverse());
					Affine tip = (Affine) chain.getAbstractLink(i).getGlobalPositionListener();
					Affine previous = (Affine) (i == 0
							? chain.getRootListener()
							: chain.getAbstractLink(i - 1).getGlobalPositionListener());
					addVitamins(placed.get(VitaminFrame.DefaultFrame), tip);
					addVitamins(placed.get(VitaminFrame.LinkOrigin), tip);
					addVitamins(placed.get(VitaminFrame.previousLinkTip), previous);
				}
			}
			for (DHParameterKinematics chain : base.getAllDHChains()) {
				for (int i = 0; i < chain.getNumberOfLinks(); i++) {
					MobileBase follower = chain.getFollowerMobileBase(chain.getAbstractLink(i));
					if (follower != null)
						loadVitamins(follower, visited);
				}
			}
		}

		private boolean index(MobileBase base, Set<MobileBase> visited) {
			if (!visited.add(base))
				return Boolean.TRUE.equals(visibleBases.get(base));
			baseNames.put(base, "robot-" + baseNames.size());
			animatedBases.put(baseNames.get(base), base);

			robotFrames.add((Affine) base.getRootListener());
			boolean present = hasVisibleFrame((Affine) base.getRootListener());
			for (DHParameterKinematics chain : base.getAllDHChains()) {
				robotFrames.add((Affine) chain.getRootListener());
				present |= hasVisibleFrame((Affine) chain.getRootListener());
				int lastVisible = -1;
				for (int i = 0; i < chain.getNumberOfLinks(); i++) {
					Affine frame = (Affine) chain.getAbstractLink(i).getGlobalPositionListener();
					robotFrames.add(frame);
					ArrayList<CSG> parts = new ArrayList<CSG>();
					for (CSG part : visible) {
						if (part.hasManipulator() && manipulator(part) == frame)
							parts.add(part);
					}
					linkParts.put(chain.getAbstractLink(i).getLinkConfiguration(), parts);
					boolean linkVisible = !parts.isEmpty();
					MobileBase follower = chain.getFollowerMobileBase(chain.getAbstractLink(i));
					if (follower != null) {
						followers.add(follower);
						linkVisible |= index(follower, visited);
					}
					if (linkVisible) {
						lastVisible = i;
						present = true;
					}
				}
				for (int i = 0; i <= lastVisible; i++)
					requiredLinks.add(chain.getAbstractLink(i).getLinkConfiguration());
			}
			visibleBases.put(base, present);
			return present;
		}

		void useMaterials(MaterialMassCalculator calculator) {
			materials = Optional.of(calculator);
		}

		@Override
		protected MeshMassProperties massProperties(CSG source, CSG bodyGeometry, TransformNR sourceToBody) {
			if (!materials.isPresent()) {
				try {
					materials = Optional.of(MaterialMassCalculator.load());
				} catch (Exception failure) {
					throw new IllegalStateException("Cannot load material densities for physics", failure);
				}
			}
			source = sourceParts.getOrDefault(source, source);
			return KinematicVitaminPlacement.massProperties(source, bodyGeometry, sourceToBody,
					materials.get().densityKgPerCubicMeter(source));
		}

		@Override
		public String getMujocoName(MobileBase base) {
			return baseNames.get(base);
		}

		@Override
		protected String getLinkName(MobileBase base, DHParameterKinematics chain, int index) {
			return baseNames.get(base) + "-chain-" + base.getAllDHChains().indexOf(chain) + "-link-" + index;
		}

		@Override
		public void loadBase(eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance db, MobileBase base,
				org.mujoco.xml.Body.Builder<?> parent, TransformNR offset) throws IOException {
			if (Boolean.TRUE.equals(visibleBases.get(base)))
				super.loadBase(db, base, parent, offset);
		}

		@Override
		protected TransformNR getBasePose(MobileBase base, TransformNR offset, boolean root) {
			return root
					? TransformFactory.affineToNr((Affine) base.getRootListener())
					: super.getBasePose(base, offset, false);
		}

		@Override
		protected void addEmptyFrameInertia(org.mujoco.xml.Body.Builder<?> body, double mass) {
			// Hidden CAD cannot supply inertia; retain configured mass as a 1 mm cube without collision geometry.
			// MuJoCo requires positive inertia on moving frames, including invisible ancestors of visible links.
			if (!(mass > 0) || Double.isInfinite(mass))
				throw new IllegalArgumentException("An empty kinematic frame requires finite positive mass");
			double inertia = mass * 0.001 * 0.001 / 6;
			if (!(inertia > 0))
				throw new IllegalArgumentException("Empty-frame mass is too small to represent its inertia");
			inertiaFor(body).withPos(0d, 0d, 0d).withMass(mass).withFullinertia(inertia, inertia, inertia, 0d, 0d, 0d);
		}

		@Override
		public void initialize() throws Exception {
			prepareVitamins();
			generateNewModel(project.getCsgDBinstance());
			verifyBindings();
		}

		@Override
		public void step(boolean forceDisplay) {
			if (forceDisplay)
				timeSinceUIUpdate = 0;
			super.step();
		}

		@Override
		public void activate() {
			for (MobileBase base : bases)
				base.setTimeProvider(this);
			timeProvidersActive = true;
			active = true;
		}

		@Override
		public void deactivate() {
			active = false;
		}

		@Override
		public long timestepMillis() {
			return getTimestepMilliSeconds();
		}

		@Override
		protected void installTimeProvider(MobileBase base,
				com.neuronrobotics.sdk.addons.kinematics.time.ITimeProvider provider) {
			if (timeProvidersActive)
				base.setTimeProvider(provider);
		}

		@Override
		protected CadSource loadCadSource(eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance database,
				MobileBase base) {
			MobileBaseCadManager.getExisting(base).ifPresent(renderManagers::add);
			return new CadSource() {
				@Override
				public ArrayList<CSG> getBaseCad() {
					return documentBaseCad(base);
				}

				@Override
				public ArrayList<CSG> getLinkCad(LinkConfiguration configuration) {
					return documentLinkCad(configuration);
				}

				@Override
				public boolean checkLinkPhysics(LinkConfiguration configuration) {
					return requiredLinks.contains(configuration);
				}
			};
		}

		@Override
		public void loadCadForMobileBase(eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance db,
				MobileBaseCadManager manager) {
			renderManagers.add(manager);
		}

		@Override
		protected ArrayList<CSG> getBaseCad(MobileBaseCadManager manager, MobileBase base) {
			return documentBaseCad(base);
		}

		private ArrayList<CSG> documentBaseCad(MobileBase base) {
			ArrayList<CSG> parts = new ArrayList<CSG>();
			for (CSG part : visible) {
				if (!part.hasManipulator())
					continue;
				Affine frame = manipulator(part);
				boolean belongs = frame == base.getRootListener();
				for (DHParameterKinematics chain : base.getAllDHChains())
					belongs |= frame == chain.getRootListener();
				if (belongs)
					parts.add(part);
			}
			return parts;
		}

		@Override
		protected ArrayList<CSG> getLinkCad(MobileBaseCadManager manager, LinkConfiguration configuration) {
			return documentLinkCad(configuration);
		}

		private ArrayList<CSG> documentLinkCad(LinkConfiguration configuration) {
			ArrayList<CSG> parts = linkParts.get(configuration);
			return parts == null ? new ArrayList<CSG>() : parts;
		}

		@Override
		public boolean checkLinkPhysics(MobileBaseCadManager manager, LinkConfiguration configuration) {
			return requiredLinks.contains(configuration);
		}

		@Override
		public boolean checkForPhysics(CSG part) {
			return true;
		}

		@Override
		protected boolean includeChain(DHParameterKinematics chain) {
			return true;
		}

		@Override
		protected double getBaseHeight(MobileBase base, TransformNR pose) {
			return pose.getZ() / 1000.0;
		}

		@Override
		protected void registerAnimation(CSG geometry, String body, TransformNR offset) {
			CSG part = sourceParts.containsKey(geometry) ? sourceParts.get(geometry) : geometry;
			boolean temporary = !part.hasManipulator();
			Affine affine = temporary ? new Affine() : manipulator(part);
			List<Binding> list = bindings.get(body);
			if (list == null) {
				list = new ArrayList<Binding>();
				bindings.put(body, list);
			}
			list.add(new Binding(part, affine, offset, temporary));
			mapped.add(part);
		}

		void verifyBindings() {
			for (CSG part : visible) {
				if (!isFixed(part) && !mapped.contains(part)) {
					throw new IllegalStateException("No physics frame for visible part: " + part.getName());
				}
			}
		}

		@Override
		protected void animateBody(String name, TransformNR pose) {
			if (!active)
				return;
			if (!renderSyncRegistered) {
				for (MobileBaseCadManager manager : renderManagers)
					manager.addIRenderSynchronizationEvent(renderSync);
				renderSyncRegistered = true;
			}
			if (animatedBases.containsKey(name))
				display.updateBasePose(animatedBases.get(name), pose.copy());
			displayedPoses.put(name, pose);
			applyPose(name, pose);
		}

		private void applyPose(String name, TransformNR pose) {
			List<Binding> list = bindings.get(name);
			if (list == null)
				return;
			for (Binding binding : list) {
				if (binding.temporary)
					display.bind(binding.part, binding.affine);
				TransformFactory.nrToAffine(pose.times(binding.offset), binding.affine);
			}
		}

		@Override
		public void restore() {
			if (renderSyncRegistered) {
				for (MobileBaseCadManager manager : renderManagers)
					manager.removeIRenderSynchronizationEvent(renderSync);
				renderSyncRegistered = false;
			}
			displayedPoses.clear();
			if (!timeProvidersActive)
				return;
			for (Map.Entry<Affine, Affine> entry : original.entrySet())
				entry.getKey().setToTransform(entry.getValue());
			display.clear();
		}
	}
}
