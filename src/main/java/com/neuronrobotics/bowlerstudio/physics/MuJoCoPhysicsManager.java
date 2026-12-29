package com.neuronrobotics.bowlerstudio.physics;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import javax.xml.bind.JAXBException;

import org.mujoco.IMujocoController;
import org.mujoco.MuJoCoModelManager;
import org.mujoco.MuJoCoLib;
import org.mujoco.MuJoCoXML;
import org.mujoco.xml.Asset;
import org.mujoco.xml.Actuator;
import org.mujoco.xml.Body;
import org.mujoco.xml.Contact;
import org.mujoco.xml.Geom;
import org.mujoco.xml.Inertial;
import org.mujoco.xml.Joint;
import org.mujoco.xml.KwAngle;
import org.mujoco.xml.KwBool;
import org.mujoco.xml.KwBuiltin;
import org.mujoco.xml.KwEnable;
import org.mujoco.xml.KwFalseTrueAuto;
import org.mujoco.xml.KwGeomtype;
import org.mujoco.xml.KwIntegrator;
import org.mujoco.xml.KwJointtype;
import org.mujoco.xml.Mujoco;
import org.mujoco.xml.Worldbody;

import com.neuronrobotics.bowlerstudio.BowlerKernel;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.imu.IMUUpdate;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.addons.kinematics.time.ITimeProvider;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.MissingManipulatorException;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.scene.paint.Color;
import javafx.scene.transform.Affine;

@SuppressWarnings("restriction")
public class MuJoCoPhysicsManager implements IMujocoController, ITimeProvider {
	public static final int Density_OF_PLA = 1250;
	public static final double MAXIMUM_INTEGRATION_TIMESTEP_SECONDS = 0.0005;
	private Optional<PhysicsStepSchedule> builtStepSchedule = Optional.empty();
	private Optional<PhysicsStepSchedule> activeStepSchedule = Optional.empty();
	public Mujoco.Builder<Void> builder = null;
	public Worldbody.Builder<?> globalFrameBody;
	public Asset.Builder<?> asset;
	public List<MobileBase> bases;
	public List<CSG> freeObjects;
	public List<CSG> fixedObjects;
	public File workingDir;
	public int count = 0;
	public String name;
	public double timestep = 0.005;
	public int iterations = 100;
	public MuJoCoModelManager mRuntime;
	/*
	 * condim 1 Frictionless contact. 3 Regular frictional contact, opposing slip in
	 * the tangent plane. 4 Frictional contact, opposing slip in the tangent plane
	 * and rotation around the contact normal. This is useful for modeling soft
	 * contacts (independent of contact penetration). 6 Frictional contact, opposing
	 * slip in the tangent plane, rotation around the contact normal and rotation
	 * around the two axes of the tangent plane. The latter frictional effects are
	 * useful for preventing objects from indefinite rolling.
	 */
	public int condim = 6;
	public HashMap<String, ArrayList<CSG>> mapNameToCSG = new HashMap<>();
	public HashMap<Affine, String> affineNameMap = new HashMap<>();
	public HashMap<String, ArrayList<Geom.Builder<?>>> geomToCSGMap = new HashMap<>();
	public HashMap<Geom.Builder<?>, CSG> geomToSourceCSG = new HashMap<>();
	public HashMap<String, AbstractLink> mapNameToLink = new HashMap<>();
	public CSG floor = new Cube(4000, 4000, 1000).toCSG().toZMax().setName("floor").setColor(Color.PINK);
	public long timeSinceUIUpdate = 0;
	public Contact.Builder<?> contacts;
	public Actuator.Builder<?> actuators;
	// Split stepping needs implicit velocity feedback for low-inertia motor shafts.
	private KwIntegrator integratorType = KwIntegrator.IMPLICIT;
	public HashMap<AbstractLink, Double> gearRatios = new HashMap<>();
	private final Map<AbstractLink, VitaminMotorConfiguration> motorConfigurations = new HashMap<>();
	private CSGDatabaseInstance db;
	private final Map<Body.Builder<?>, MeshMassProperties> bodyMassProperties = new HashMap<>();
	private final Map<Body.Builder<?>, Inertial.Builder<?>> bodyInertials = new HashMap<>();
	private final Map<String, File> meshFiles = new HashMap<>();

	public long currentTimeMillis() {
		return (long) (getmRuntime().getCurrentSimulationTimeSeconds() * 1000.0);
	}

	public void sleep(long time) throws InterruptedException {
		sleep(time, 0);
	}

	public void sleep(long ms, int ns) throws InterruptedException {
		double seconds = (((double) ms) / 1000.0) + (((double) ns) / 10000000000.0);
		double now = getmRuntime().getCurrentSimulationTimeSeconds();
		double future = now + seconds;
		while (getmRuntime().getCurrentSimulationTimeSeconds() < future) {
			if (getmRuntime().getCurrentSimulationTimeSeconds() < now)
				throw new InterruptedException("Simulation reset!");
			Thread.sleep(getTimestepMilliSeconds());
		}
	}

	public MuJoCoPhysicsManager(CSGDatabaseInstance db, String name, List<MobileBase> bases, List<CSG> freeObjects,
			List<CSG> fixedObjects, File workingDir) throws IOException, JAXBException {
		this.db = db;
		this.name = name.trim();
		if (!(name.length() > 0))
			throw new RuntimeException("Name must be not empty");
		this.bases = bases;
		this.freeObjects = freeObjects;
		this.fixedObjects = fixedObjects;
		this.workingDir = workingDir;
		if (workingDir != null) {
			if (!workingDir.exists()) {
				workingDir.mkdirs();
			}
			if (!workingDir.isDirectory())
				throw new RuntimeException("Working Directory must be a directory, " + workingDir.getAbsolutePath());
		}
	}

	@Override
	public void controlStep(MuJoCoModelManager manager) {
		HashMap<String, Double> setEfforts = manager.getControlInstance();
		HashMap<String, Double> positions = manager.getAllJointPositions();
		// this is a simple P controller
		double kp = 0.3;
		for (Iterator<String> iterator = manager.getActuatorNames().iterator(); iterator.hasNext();) {
			String s = iterator.next();
			AbstractLink link = mapNameToLink.get(s);
			if (link == null)
				continue;
			if (link.getLinkConfiguration().isPassive())
				continue;
			double target = motorConfigurations.get(link)
					.controlTarget(Math.toRadians(link.getCurrentEngineeringUnits()), positions.get(s));
			// double error = target-positions.get(s);
			// double effort = error * kp;
			// com.neuronrobotics.sdk.common.Log.error("Actuator "+s+" position
			// "+positions.get(s)+" effort
			// "+effort);
			setEfforts.put(s, target);
		}
		manager.setActualtorCtrl(setEfforts);
		for (int i = 0; i < bases.size(); i++) {
			MobileBase b = bases.get(i);
			if (b == null)
				continue;
			String bodyName = getMujocoName(b);
			for (Iterator<String> iterator = manager.getBodyNames().iterator(); iterator.hasNext();) {
				String s = iterator.next();
				if (bodyName.contentEquals(s)) {
					TransformNR tf = mujocoToTransformNR(manager.getBodyPose(s));
					Double xAcceleration = Math.toDegrees(tf.getRotation().getRotationTiltRadians());
					Double yAcceleration = Math.toDegrees(tf.getRotation().getRotationAzimuthRadians());
					Double zAcceleration = Math.toDegrees(tf.getRotation().getRotationElevationRadians());

					Double rotxAcceleration = 0.0;
					Double rotyAcceleration = 0.0;
					Double rotzAcceleration = 0.0;
					try {
						b.getImu().setVirtualState(new IMUUpdate(xAcceleration, yAcceleration, zAcceleration,
								rotxAcceleration, rotyAcceleration, rotzAcceleration, currentTimeMillis()));
					} catch (NullPointerException e) {
						// startup sync problems, ignore
						com.neuronrobotics.sdk.common.Log.error(e.getMessage());
					}

				}
				// com.neuronrobotics.sdk.common.Log.error("Body "+s+" pose "+);
			}
		}
	}

	public void close() {
		if (bases != null) {
			for (MobileBase b : bases) {
				installTimeProvider(b, new ITimeProvider() {
				});
			}
			bases.clear();
		}
		if (freeObjects != null)
			freeObjects.clear();
		if (fixedObjects != null)
			fixedObjects.clear();
		builder = null;
		globalFrameBody = null;
		asset = null;
		if (mRuntime != null)
			mRuntime.close();
		mRuntime = null;
		builtStepSchedule = Optional.empty();
		activeStepSchedule = Optional.empty();
		mapNameToCSG.clear();
		gearRatios.clear();
		motorConfigurations.clear();
		geomToCSGMap.clear();
		geomToSourceCSG.clear();
		bodyMassProperties.clear();
		bodyInertials.clear();
		meshFiles.clear();
	}

	public int getLinkIndex(AbstractLink l, DHParameterKinematics k) {
		for (int i = 0; i < k.getNumberOfLinks(); i++) {
			if (k.getAbstractLink(i) == l)
				return i;
		}
		return -1;
	}

	public DHParameterKinematics getLimb(AbstractLink l, MobileBase m) {
		for (DHParameterKinematics k : m.getAllDHChains()) {
			if (getLinkIndex(l, k) >= 0)
				return k;
		}
		return null;
	}

	public ArrayList<CSG> getAllCSG() {
		ArrayList<CSG> parts = new ArrayList<>();
		for (String name : mapNameToCSG.keySet()) {
			parts.addAll(mapNameToCSG.get(name));
		}
		if (fixedObjects != null)
			parts.addAll(fixedObjects);
		return parts;
	}

	public void generateNewModel(CSGDatabaseInstance db) throws IOException, JAXBException {
		mapNameToCSG.clear();
		initializeModel(name);
		if (bases != null)
			if (bases.size() > 0) {
				actuators = builder.addActuator();
				for (MobileBase cat : bases) {
					loadBase(db, cat);
				}
			}
		if (freeObjects != null) {
			HashMap<String, ArrayList<CSG>> mapParts = new HashMap<>();
			int count = 0;
			for (CSG part : freeObjects) {
				count++;
				String name2 = part.getName();
				if (name2.length() == 0) {
					name2 = "" + count;
					part.setName(name2);
				}
				if (!mapParts.containsKey(name2)) {
					mapParts.put(name2, new ArrayList<CSG>());
				}
				mapParts.get(name2).add(part);
			}
			for (String key : mapParts.keySet()) {
				addFreePart(mapParts.get(key));
			}
		}
		if (fixedObjects != null)
			addPart(fixedObjects);

		File f = getXMLFile();
		if (mRuntime != null)
			mRuntime.close();
		setmRuntime(new MuJoCoModelManager(f));

		HashMap<String, Double> setPoitions = new HashMap<>();
		if (bases != null) {
			for (MobileBase b : bases) {
				installTimeProvider(b, this);
				for (AbstractLink link : mapNameToLink.values()) {
					String name = getName(link);
					double target = Math.toRadians(link.getCurrentEngineeringUnits());// *gearRatios.get(link);
					setPoitions.put(name, target);
				}

			}
			getmRuntime().setAllJointPositions(setPoitions);
		}
	}

	public String getName(AbstractLink l) {
		for (String s : mapNameToLink.keySet()) {
			if (mapNameToLink.get(s) == l)
				return s;
		}
		return null;
	}

	public double getCurrentSimulationTimeSeconds() {
		return getmRuntime().getCurrentSimulationTimeSeconds();
	}

	public long getTimestepMilliSeconds() {
		return getActiveStepSchedule().getFrameTimestepMilliSeconds();
	}

	private PhysicsStepSchedule getActiveStepSchedule() {
		getmRuntime();
		return activeStepSchedule.orElseThrow(() -> new IllegalStateException("No active physics step schedule"));
	}

	/** Native timestep of the installed runtime; public frames may contain multiple steps. */
	public double getIntegrationTimestepSeconds() {
		return getActiveStepSchedule().getIntegrationTimestepSeconds();
	}

	public long stepAndWait() {
		long start = System.currentTimeMillis();
		step();
		long time = System.currentTimeMillis() - start;
		long diff = getTimestepMilliSeconds() - time;
		if (diff > 0) {
			try {
				Thread.sleep(diff);
			} catch (InterruptedException e) {
				// Auto-generated catch block
				throw new RuntimeException(e);
			}
		} else if (diff == 0) {
			if (Thread.interrupted())
				throw new RuntimeException("Interrupted exception!");
		} else {
			// com.neuronrobotics.sdk.common.Log.error("MuJoCo Real time broken, expected
			// "+getTimestepMilliSeconds()+" took "+time);
		}
		if (Thread.interrupted())
			throw new RuntimeException("Interrupted exception!");
		return time;
	}

	public void step() {
		long start = System.currentTimeMillis();
		MuJoCoModelManager runtime = getmRuntime();
		PhysicsStepSchedule schedule = getActiveStepSchedule();
		for (int substep = 0; substep < schedule.getSubstepCount(); substep++) {
			runtime.step();
		}
		if (start - timeSinceUIUpdate > 16) {
			timeSinceUIUpdate = start;
			// mj_step2 integrates qpos; refresh its cached body poses before displaying
			// this tick.
			MuJoCoLib.mj_kinematics(getmRuntime().getModel(), getmRuntime().getData());
			HashMap<String, TransformNR> poss = new HashMap<>();
			for (Iterator<String> iterator = getmRuntime().getBodyNames().iterator(); iterator.hasNext();) {
				String bodyName = iterator.next();
				poss.put(bodyName, mujocoToTransformNR(getmRuntime().getBodyPose(bodyName)));
			}
			final MuJoCoModelManager frameRuntime = mRuntime;
			BowlerKernel.runLater(() -> {
				MuJoCoModelManager tmpRuntime = mRuntime;
				if (tmpRuntime != null && tmpRuntime == frameRuntime) {
					for (Iterator<String> iterator = poss.keySet().iterator(); iterator.hasNext();) {
						String name = iterator.next();
						TransformNR local = poss.get(name);
						animateBody(name, local);
					}
				}
				poss.clear();
			});
		}
	}

	protected void animateBody(String name, TransformNR pose) {
		for (CSG part : getMapNameToCSGParts(name)) {
			if (part.hasManipulator()) {
				try {
					TransformFactory.nrToAffine(pose, part.getManipulator());
				} catch (MissingManipulatorException e) {
					throw new IllegalStateException(e);
				}
			}
		}
	}

	protected void installTimeProvider(MobileBase base, ITimeProvider provider) {
		base.setTimeProvider(provider);
	}

	protected void registerAnimation(CSG source, String body, TransformNR offset) {
	}

	protected interface CadSource {
		ArrayList<CSG> getBaseCad();

		ArrayList<CSG> getLinkCad(LinkConfiguration configuration);

		boolean checkLinkPhysics(LinkConfiguration configuration);
	}

	protected CadSource loadCadSource(CSGDatabaseInstance database, MobileBase base) {
		MobileBaseCadManager manager = MobileBaseCadManager.get(database, base);
		loadCadForMobileBase(database, manager);
		return new CadSource() {
			@Override
			public ArrayList<CSG> getBaseCad() {
				return MuJoCoPhysicsManager.this.getBaseCad(manager, base);
			}

			@Override
			public ArrayList<CSG> getLinkCad(LinkConfiguration configuration) {
				return MuJoCoPhysicsManager.this.getLinkCad(manager, configuration);
			}

			@Override
			public boolean checkLinkPhysics(LinkConfiguration configuration) {
				return MuJoCoPhysicsManager.this.checkLinkPhysics(manager, configuration);
			}
		};
	}

	protected ArrayList<CSG> getBaseCad(MobileBaseCadManager manager, MobileBase base) {
		return manager.getAllCad();
	}

	protected ArrayList<CSG> getLinkCad(MobileBaseCadManager manager, LinkConfiguration configuration) {
		ArrayList<CSG> parts = manager.getLinktoCadMap().get(configuration);
		return parts == null ? new ArrayList<CSG>() : parts;
	}

	protected boolean includeChain(DHParameterKinematics chain) {
		return !chain.getScriptingName().contains("Dummy");
	}

	protected String getLinkName(MobileBase base, DHParameterKinematics chain, int index) {
		return chain.getAbstractLink(index).getLinkConfiguration().getName().trim() + "_"
				+ chain.getScriptingName().trim();
	}

	protected TransformNR getBasePose(MobileBase base, TransformNR offset, boolean root) {
		return offset.times(base.getRobotToFiducialTransform());
	}

	protected void addEmptyFrameInertia(Body.Builder<?> body, double mass) {
	}

	protected Inertial.Builder<?> inertiaFor(Body.Builder<?> body) {
		return bodyInertials.computeIfAbsent(body, key -> key.addInertial());
	}

	protected MeshMassProperties massProperties(CSG source, CSG bodyGeometry, TransformNR sourceToBody) {
		return MeshMassProperties.of(bodyGeometry, Density_OF_PLA);
	}

	private void registerMass(Body.Builder<?> body, Geom.Builder<?> geom, CSG source, CSG bodyGeometry,
			TransformNR sourceToBody) {
		// Collision hulls are not material; integrate the original body-local mesh
		MeshMassProperties part = massProperties(source, bodyGeometry, sourceToBody);
		geom.withMass(part.getMassKg());
		MeshMassProperties combined = bodyMassProperties.containsKey(body)
				? MeshMassProperties.combine(Arrays.asList(bodyMassProperties.get(body), part))
				: part;
		bodyMassProperties.put(body, combined);
		Vector3d center = combined.getCenterMillimeters();
		double[] inertia = combined.getInertiaKgMetersSquared();
		inertiaFor(body).withPos(center.x / 1000.0, center.y / 1000.0, center.z / 1000.0).withMass(combined.getMassKg())
				.withFullinertia(inertia[0], inertia[1], inertia[2], inertia[3], inertia[4], inertia[5]);
	}

	protected double getBaseHeight(MobileBase base, TransformNR pose) {
		return -computeLowestPoint(base) / 1000.0;
	}

	public String getXML() throws JAXBException {
		Mujoco m = builder.build();

		return MuJoCoXML.marshal(m);
	}

	public File getXMLFile() throws IOException, JAXBException {
		String xml = getXML();
		File tempFile;
		if (workingDir == null) {
			tempFile = File.createTempFile(name + "-", ".xml");
			tempFile.deleteOnExit();
		} else {
			tempFile = new File(workingDir.getAbsolutePath() + "/" + name + ".xml");
		}
		com.neuronrobotics.sdk.common.Log.error("Writing " + tempFile.getAbsolutePath());
		Files.write(Paths.get(tempFile.getAbsolutePath()), xml.getBytes());
		return tempFile;
	}

	public void initializeModel(String name) {
		PhysicsStepSchedule schedule = new PhysicsStepSchedule(getTimestep(), MAXIMUM_INTEGRATION_TIMESTEP_SECONDS);
		bodyMassProperties.clear();
		bodyInertials.clear();
		meshFiles.clear();
		builder = Mujoco.builder().withModel(name);
		builder.addCompiler().withAngle(KwAngle.RADIAN);

		builder.addOption().withTimestep(schedule.getIntegrationTimestepSeconds()).withIterations(getIterations())
				.withIntegrator(getIntegratorType()).withViscosity(0.00002).withDensity(1.204).addFlag()
				.withMulticcd(KwEnable.ENABLE);
		builder.addSize().withMemory("300M");
		builder.addVisual().addMap().withForce(0.1f).withZfar(30f);
		builder.addStatistic().withCenter(0d, 0d, 0.7d);
		asset = builder.addAsset();
		asset.addTexture().withName("grid").withType("2d").withBuiltin(KwBuiltin.CHECKER).withRgb1(0.1, 0.2, 0.3)
				.withRgb2(0.2, 0.3, 0.4).withWidth(512).withHeight(512);
		asset.addMaterial().withName("grid").withTexture("grid").withTexrepeat(1f, 1f).withTexuniform(KwBool.TRUE)
				.withReflectance(0.2f);
		globalFrameBody = builder.addWorldbody();
		contacts = builder.addContact();
		if (fixedObjects == null) {
			fixedObjects = new ArrayList<>();
		}
		boolean hasFloor = false;
		for (CSG item : fixedObjects) {
			if (item.getMaxZ() > 0)
				continue;
			hasFloor = true;
		}
		if (!hasFloor)
			fixedObjects.add(floor);
		builtStepSchedule = Optional.of(schedule);

	}

	public int getIterations() {

		return iterations;
	}

	public boolean checkForPhysics(CSG c) {
		return !c.getStorage().getValue("no-physics").isPresent();
	}

	public boolean checkLinkPhysics(MobileBaseCadManager cadMan, LinkConfiguration conf) {
		ArrayList<CSG> parts = getLinkCad(cadMan, conf);
		for (CSG c : parts) {
			if (checkForPhysics(c))
				return true;
		}
		return false;
	}

	public double computeLowestPoint(MobileBase cat) {
		MobileBaseCadManager cadMan = MobileBaseCadManager.get(db, cat);

		return cadMan.computeLowestPoint().z;
	}

	public void loadBase(CSGDatabaseInstance db, MobileBase cat) throws IOException {
		loadBase(db, cat, null, new TransformNR());
	}

	public void loadBase(CSGDatabaseInstance db, MobileBase cat, Body.Builder<?> linkBody2, TransformNR offsetGlobal)
			throws IOException {
		if (contacts == null)
			contacts = builder.addContact();
		boolean freeBase = cat.getSteerable().size() > 0 || cat.getDrivable().size() > 0 || cat.getLegs().size() > 0;

		// println "\n\nLowest point "+lowestPoint+" \n\n";
		String bodyName = getMujocoName(cat);
		CadSource cad = loadCadSource(db, cat);
		double lowestPoint;

		int bodyParts = 0;

		Body.Builder<?> addBody;
		offsetGlobal = getBasePose(cat, offsetGlobal, linkBody2 == null);
		lowestPoint = getBaseHeight(cat, offsetGlobal);
		if (linkBody2 == null) {
			addBody = globalFrameBody.addBody();
			String centerString = offsetGlobal.getX() / 1000.0 + " " + offsetGlobal.getY() / 1000.0 + " " + lowestPoint;
			String quat = offsetGlobal.getRotation().getRotationMatrix2QuaturnionW() + " "
					+ offsetGlobal.getRotation().getRotationMatrix2QuaturnionX() + " "
					+ offsetGlobal.getRotation().getRotationMatrix2QuaturnionY() + " "
					+ offsetGlobal.getRotation().getRotationMatrix2QuaturnionZ();
			addBody.withPos(offsetGlobal.getX() / 1000.0, offsetGlobal.getY() / 1000.0, lowestPoint).withQuat(
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionW(),
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionX(),
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionY(),
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionZ());
			if (freeBase) {
				addBody.addFreejoint();
			}
		} else {
			String centerString = offsetGlobal.getX() / 1000.0 + " " + offsetGlobal.getY() / 1000.0 + " "
					+ offsetGlobal.getZ() / 1000.0 + " ";
			String quat = offsetGlobal.getRotation().getRotationMatrix2QuaturnionW() + " "
					+ offsetGlobal.getRotation().getRotationMatrix2QuaturnionX() + " "
					+ offsetGlobal.getRotation().getRotationMatrix2QuaturnionY() + " "
					+ offsetGlobal.getRotation().getRotationMatrix2QuaturnionZ();
			addBody = linkBody2.addBody();
			addBody.withPos(offsetGlobal.getX() / 1000.0, offsetGlobal.getY() / 1000.0, lowestPoint).withQuat(
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionW(),
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionX(),
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionY(),
					offsetGlobal.getRotation().getRotationMatrix2QuaturnionZ());

		}
		addBody.withName(bodyName);

		ArrayList<CSG> arrayList = cad.getBaseCad();
		HashMap<CSG, TransformNR> baseParts = new HashMap<>();
		HashMap<CSG, TransformNR> limbBase = new HashMap<>();

		for (int i = 0; i < arrayList.size(); i++) {
			CSG part = arrayList.get(i);
			if (!checkForPhysics(part))
				continue;
			TransformNR center = cat.getCenterOfMassFromCentroid();
			boolean foundPart = false;
			for (DHParameterKinematics k : cat.getAllDHChains()) {
				try {
					if (k.getRootListener() == part.getManipulator()) {
						TransformNR fiducial = k.getRobotToFiducialTransform();
						TransformNR kfed = fiducial;
						// center=kfed.times(center);
						// center=kfed.times(center.inverse());
						center = new TransformNR();
						limbBase.put(part, kfed);
						foundPart = true;
						break;
					}
				} catch (MissingManipulatorException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
			}
			if (!foundPart) {
				try {
					if (part.getManipulator() != cat.getRootListener())
						continue;
				} catch (MissingManipulatorException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
				limbBase.put(part, new TransformNR());
			}
			baseParts.put(part, center.copy());

		}
		// if (baseParts.size() == 0) {
		// CSG CoM = new Sphere(2).toCSG();
		// baseParts.put(CoM, cat.getCenterOfMassFromCentroid().copy());
		// limbBase.put(CoM, new TransformNR());
		// }
		for (CSG part : baseParts.keySet()) {
			TransformNR center = baseParts.get(part);
			TransformNR offset = limbBase.get(part);
			bodyParts++;
			String nameOfCSG = bodyName + "_CSG_" + bodyParts + "_" + part.getName();

			CSG transformed = part.transformed(TransformFactory.nrToCSG(center.inverse().times(offset)));
			CSG hull;
			try {
				hull = transformed.hull();
			} catch (Exception ex) {
				hull = transformed;
			}
			transformed = part.transformed(TransformFactory.nrToCSG(offset));
			transformed.setManipulator(new Affine());
			putCSGInAssets(nameOfCSG, hull, true);
			Geom.Builder<?> geom = addBody.addGeom();
			ArrayList<CSG> parts = getMapNameToCSGParts(bodyName);
			parts.add(transformed);
			registerAnimation(part, bodyName, offset);
			setCSGMeshToGeom(nameOfCSG, geom);
			String centerString = center.getX() / 1000.0 + " " + center.getY() / 1000.0 + " " + center.getZ() / 1000.0
					+ " ";
			String quat = center.getRotation().getRotationMatrix2QuaturnionW() + " "
					+ center.getRotation().getRotationMatrix2QuaturnionX() + " "
					+ center.getRotation().getRotationMatrix2QuaturnionY() + " "
					+ center.getRotation().getRotationMatrix2QuaturnionZ();
			geomToSourceCSG.put(geom, part);
			geom.withPos(center.getX() / 1000.0, center.getY() / 1000.0, center.getZ() / 1000.0).withQuat(
					center.getRotation().getRotationMatrix2QuaturnionW(),
					center.getRotation().getRotationMatrix2QuaturnionX(),
					center.getRotation().getRotationMatrix2QuaturnionY(),
					center.getRotation().getRotationMatrix2QuaturnionZ());
			registerMass(addBody, geom, part, transformed, offset);
		}

		if (baseParts.isEmpty())
			addEmptyFrameInertia(addBody, cat.getMassKg());
		for (DHParameterKinematics l : cat.getAllDHChains()) {
			if (!includeChain(l))
				continue;
			String lastName = bodyName;
			for (int i = 0; i < l.getNumberOfLinks(); i++) {

				AbstractLink link = l.getAbstractLink(i);
				LinkConfiguration conf = link.getLinkConfiguration();
				if (!cad.checkLinkPhysics(conf))
					continue;
				String name = getLinkName(cat, l, i);
				if (!(name.length() > 0)) {
					name = "" + conf.getXml().hashCode();
				}
				// println "Loading link "+name
				mapNameToLink.put(name, link);
				Affine a = (Affine) link.getGlobalPositionListener();
				// println "Link listener "+s+" is "+a
				affineNameMap.put(a, name);
				contacts.addExclude().withBody1(bodyName).withBody2(name);
				contacts.addExclude().withBody1(lastName).withBody2(name);
				lastName = name;
			}
		}
		for (DHParameterKinematics k : cat.getAllDHChains()) {
			if (!includeChain(k))
				continue;
			Body.Builder<?> linkBody = addBody;
			HashMap<AbstractLink, Body.Builder<?>> linkToBulder = new HashMap<>();

			for (int i = 0; i < k.getNumberOfLinks(); i++) {
				AbstractLink link = k.getAbstractLink(i);

				LinkConfiguration conf = link.getLinkConfiguration();
				ArrayList<CSG> parts = cad.getLinkCad(conf);
				if (cad.checkLinkPhysics(conf))
					linkBody = loadLink(cat, k, i, parts, linkBody, linkToBulder);
				MobileBase follower = k.getFollowerMobileBase(link);
				if (follower != null) {
					loadBase(db, follower, linkBody, k.getDHStep(i));
				}
			}
		}
	}

	public Body.Builder<?> loadLink(MobileBase cat, DHParameterKinematics l, int index, ArrayList<CSG> cad,
			Body.Builder<?> addBody, HashMap<AbstractLink, Body.Builder<?>> linkToBulderMap) {
		AbstractLink link = l.getAbstractLink(index);
		LinkConfiguration conf = link.getLinkConfiguration();

		String name = null;
		for (String s : mapNameToLink.keySet()) {
			if (mapNameToLink.get(s) == link) {
				name = s;
				break;
			}
		}
		if (name == null)
			throw new RuntimeException("Link name missing from the map!");

		TransformNR location;
		if (index == 0) {
			location = l.getRobotToFiducialTransform().copy();
		} else {
			location = new TransformNR(l.getDhLink(index - 1).DhStep(0));
		}
		TransformNR local = new TransformNR(l.getDhLink(index).DhStep(0));
		Transform step = TransformFactory.nrToCSG(local);
		double x = location.getX() / 1000.0;

		double y = location.getY() / 1000.0;

		double z = location.getZ() / 1000.0;
		String quat = location.getRotation().getRotationMatrix2QuaturnionW() + " "
				+ location.getRotation().getRotationMatrix2QuaturnionX() + " "
				+ location.getRotation().getRotationMatrix2QuaturnionY() + " "
				+ location.getRotation().getRotationMatrix2QuaturnionZ();
		TransformNR center = conf.getCenterOfMassFromCentroid();
		String centerString = center.getX() / 1000.0 + " " + center.getY() / 1000.0 + " " + center.getZ() / 1000.0
				+ " ";
		Body.Builder<?> linkBody = addBody.addBody().withName(name).withPos(x, y, z).withQuat(
				location.getRotation().getRotationMatrix2QuaturnionW(),
				location.getRotation().getRotationMatrix2QuaturnionX(),
				location.getRotation().getRotationMatrix2QuaturnionY(),
				location.getRotation().getRotationMatrix2QuaturnionZ());
		linkToBulderMap.put(link, linkBody);

		VitaminMotorConfiguration motor = new VitaminMotorConfiguration(
				Vitamins.getConfiguration(conf.getElectroMechanicalType(), conf.getElectroMechanicalSize()));
		motorConfigurations.put(link, motor);
		double gear = motor.gearRatio();
		gearRatios.put(link, 1.0d * gear);
		double upper = Math.toRadians(link.getMaxEngineeringUnits());
		double lower = Math.toRadians(link.getMinEngineeringUnits());
		String range = lower + " " + upper;
		String ctrlRange = (lower * gear) + " " + (upper * gear);
		double rangeVal = upper - lower;
		Joint.Builder<?> jointBuilder = linkBody.addJoint();
		String axisJoint = "0 0 1";
		/// position=0;
		jointBuilder.withPos(0d, 0d, 0d)// the kinematic center
				.withAxis(0d, 0d, 1d) // rotate about the z axis per dh convention
				.withRange(lower, upper) // joint coordinates are output-shaft radians
				.withRef(0d) // set the reference position on loading as the links 0 degrees value
				.withType(KwJointtype.HINGE) // hinge type
				.withLimited(KwFalseTrueAuto.TRUE).withFrictionloss(conf.isPassive() ? 0.0001 : 0.01)// experementally
				// determined

				// .withDamping(BigDecimal.valueOf(0.000001))
				// .withStiffness(BigDecimal.valueOf(1))
				.withSolreflimit(4e-3, 1d).withSolimplimit(0.95, 0.99, 1e-3).withName(name);
		double newtonMeterLimit = motor.actuatorForceLimit();
		if (!conf.isPassive()) {

			actuators.addPosition()// A position controller to model a servo
					.withKp(motor.positionGain()).withForcelimited(KwFalseTrueAuto.TRUE)
					// .withForcerange(range)
					.withCtrlrange(lower * gear, upper * gear).withForcerange(-newtonMeterLimit, newtonMeterLimit)
					.withName(name)// name the motor
					.withJoint(name)// which joint this motor powers
					.withGear(gear) // gear ratio between virtual motor and output
					.withKv(motor.damping());
			// .withInheritrange(BigDecimal.valueOf(rangeVal));// sets the range of the
			// control signal to match the limits
		}

		//

		for (int i = 0; i < cad.size(); i++) {
			CSG part = cad.get(i);
			if (!checkForPhysics(part))
				continue;
			Affine cGetManipulator;
			if (part.hasManipulator())
				try {
					cGetManipulator = part.getManipulator();
					if (cGetManipulator != null) {
						String affineNameMapGet = affineNameMap.get(cGetManipulator);
						if (affineNameMapGet != null) {
							DHParameterKinematics k = l;

							AbstractLink myLink = mapNameToLink.get(affineNameMapGet);

							double myposition = link.getCurrentEngineeringUnits();
							TransformNR myStep = new TransformNR(k.getDhLink(myLink).DhStep(0));
							CSG transformed = part.transformed(TransformFactory.nrToCSG(myStep));
							CSG hull;
							// if(cat.isWheel(myLink)) {
							// double height = part.getTotalZ();
							// double radius =( part.getTotalY()+part.getTotalX())/4.0;
							// double contact =5;
							// if(contact>height)
							// contact=contact/2;
							// CSG cone = Parabola.cone(radius, height/2-contact/2).movez(contact/2);
							// cone=cone.union(cone.rotx(180)).hull();
							// hull = cone
							// .toZMin()
							// .movez(transformed.getMinZ())
							// ;
							// }else
							try {
								hull = transformed.hull();
							} catch (Exception ex) {
								hull = transformed;
							}
							// if(myLink!=link)
							// hull = part.hull();
							transformed.setManipulator(new Affine());
							String geomname = name + "_" + i + "_" + part.getName();

							try {
								putCSGInAssets(geomname, hull, true);
								Geom.Builder<?> geom = linkToBulderMap.get(myLink).addGeom();
								geomToSourceCSG.put(geom, part);

								ArrayList<CSG> parts = getMapNameToCSGParts(affineNameMapGet);
								if (geomToCSGMap.get(affineNameMapGet) == null) {
									geomToCSGMap.put(affineNameMapGet, new ArrayList<Geom.Builder<?>>());
								}
								geomToCSGMap.get(affineNameMapGet).add(geom);
								parts.add(transformed);
								registerMass(linkToBulderMap.get(myLink), geom, part, transformed, myStep);
								registerAnimation(part, affineNameMapGet, myStep);
								if (cat.isWheel(myLink)) {
									setWheelMeshToGeom(geomname, geom, part);
									// default is 1 0.005 0.0001
									// println "Setting Wheel Friction for "+part.getName()

									geom.withFriction(2d, 0.001d, 0.00005d);

								} else {
									setCSGMeshToGeom(geomname, geom);

									if (cat.isFoot(myLink)) {
										// default is 1 0.005 0.0001
										// println "Setting Foot Friction for "+part.getName()
										geom.withFriction(1.2d, 0.001d, 0.00005d);
									}
								}
							} catch (IOException e) {
								// Auto-generated catch block
								e.printStackTrace();
							}
						} else {
							// println "ERROR! "+name+" for part "+part.getName()+" produced no matching
							// affine"
						}
					}
				} catch (MissingManipulatorException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
		}
		if (cad.isEmpty())
			addEmptyFrameInertia(linkBody, conf.getMassKg());
		return linkBody;
	}

	public double sig(double x) {
		if (x > 0.999)
			return 1;
		if (x < -0.999)
			return -1;
		if (x < 0.001 && x > -0.001)
			return 0;
		return x;
	}

	public void addFreePart(List<CSG> partsIn) throws IOException {

		Body.Builder<?> addBody = globalFrameBody.addBody();
		String nameOfCSG = null;
		String nameOfBODY = null;
		Vector3d centerGroup = null;
		for (CSG part : partsIn) {
			if (!checkForPhysics(part))
				continue;;
			// try {
			CSG hull = part.moveToCenter();

			Vector3d center = part.getCenter();

			nameOfCSG = part.getName();
			if (nameOfCSG.length() == 0) {
				nameOfCSG = "Part-" + (count);
			}
			nameOfCSG += "-" + count + "-" + "free";

			if (nameOfBODY == null) {
				nameOfBODY = nameOfCSG;
				addBody.addFreejoint();
				setStartLocation(center, addBody);
				centerGroup = center;
				addBody.withName(nameOfBODY);
			}

			hull = hull.move(center.minus(centerGroup));
			hull.setManipulator(new Affine());
			ArrayList<CSG> parts = getMapNameToCSGParts(nameOfBODY);
			putCSGInAssets(nameOfCSG, hull, true);
			Geom.Builder<?> geom;
			geom = addBody.addGeom();
			registerMass(addBody, geom, part, hull, new TransformNR(-centerGroup.x, -centerGroup.y, -centerGroup.z));
			parts.add(hull);
			registerAnimation(part, nameOfBODY, new TransformNR(-centerGroup.x, -centerGroup.y, -centerGroup.z));
			setCSGMeshToGeom(nameOfCSG, geom);
			// }catch(Throwable t) {
			// t.printStackTrace(System.out);
			// }
		}
	}

	public void addPart(List<CSG> partsIn) throws IOException {

		String nameOfCSG = null;
		for (CSG part : partsIn) {
			if (!checkForPhysics(part))
				continue;;
			CSG hull = part.moveToCenter();

			Vector3d center = part.getCenter();
			nameOfCSG = part.getName();
			if (nameOfCSG.length() == 0) {
				nameOfCSG = "Part-";
			}
			nameOfCSG += "-" + (count) + "-" + "fixed";

			hull.setManipulator(new Affine());
			ArrayList<CSG> parts = getMapNameToCSGParts(nameOfCSG);
			putCSGInAssets(nameOfCSG, hull, false);
			Geom.Builder<?> geom;

			geom = globalFrameBody.addGeom();
			geom.withPos(center.x / 1000.0, center.y / 1000.0, center.z / 1000.0);
			geom.withMass(massProperties(part, part, new TransformNR()).getMassKg());

			setCSGMeshToGeom(nameOfCSG, geom);

		}
	}

	public ArrayList<CSG> getMapNameToCSGParts(String nameOfCSG) {
		mapNameToCSG.putIfAbsent(nameOfCSG, new ArrayList<CSG>());
		return mapNameToCSG.get(nameOfCSG);
	}

	public void setCSGMeshToGeom(String nameOfCSG, Geom.Builder<?> geom) {
		geom.withName(nameOfCSG).withType(KwGeomtype.MESH).withMesh(nameOfCSG).withCondim(getCondim())
				.withDensity((double) Density_OF_PLA).withMaterial(nameOfCSG);
	}

	public void setWheelMeshToGeom(String nameOfCSG, Geom.Builder<?> geom, CSG part) {
		String fromto = "0 0 " + part.getMinZ() / 1000.0 + " 0 0 " + part.getMaxZ() / 1000.0;
		geom.withName(nameOfCSG).withType(KwGeomtype.MESH).withMesh(nameOfCSG).withCondim(getCondim())
				.withDensity((double) Density_OF_PLA).withMaterial(nameOfCSG)
		// .withType(KwGeomtype.CYLINDER).withSize(part.getTotalX() / 2000.0)
		// .withFromto(fromto)
		// .withCondim(getCondim())
		// .withDensity(BigDecimal.valueOf(Density_OF_PLA/2.0))
		// .withMaterial(nameOfCSG)

		;
	}

	public void setStartLocation(Vector3d center, Body.Builder<?> addBody) {
		addBody.withPos(center.x / 1000.0, center.y / 1000.0, center.z / 1000.0);
	}

	public void setStartLocation(TransformNR center, Body.Builder<?> addBody) {
		addBody.withPos(center.getX() / 1000.0, center.getY() / 1000.0, center.getZ() / 1000.0);
	}

	public String toColorString(Color c) {

		return c.getRed() + " " + c.getGreen() + " " + c.getBlue();
	}

	public void putCSGInAssets(String nameOfCSG, CSG hull, boolean isFree) throws IOException {
		if (hull.getNumberOfTriangles() < 4)
			throw new IOException("No Triangles!");
		count++;

		File tempFile = meshFile(nameOfCSG);
		long start = System.currentTimeMillis();
		System.out.print("\nWriting " + tempFile.getName());
		Files.write(tempFile.toPath(), hull.toObjString().getBytes(StandardCharsets.UTF_8));
		System.out.print(" " + (System.currentTimeMillis() - start + "\n"));

		if (isFree) {
			asset.addTexture()
					.withRgb1((double) hull.getColor().getRed(), (double) hull.getColor().getGreen(),
							(double) hull.getColor().getBlue())
					.withRgb2((double) hull.getColor().getRed(), (double) hull.getColor().getGreen(),
							(double) hull.getColor().getBlue())
					.withName(nameOfCSG).withType("2d").withBuiltin(KwBuiltin.FLAT).withWidth(100).withHeight(100);
		} else {
			asset.addTexture()
					.withRgb1((double) floor.getColor().getRed(), (double) floor.getColor().getGreen(),
							(double) floor.getColor().getBlue())
					.withRgb2((double) hull.getColor().getRed(), (double) hull.getColor().getGreen(),
							(double) hull.getColor().getBlue())
					.withName(nameOfCSG).withType("2d").withBuiltin(KwBuiltin.GRADIENT).withWidth(100).withHeight(100);
		}
		asset.addMaterial().withName(nameOfCSG).withTexture(nameOfCSG);
		// Mesh coordinates are millimeters; MuJoCo uses meters.
		asset.addMesh().withFile(workingDir == null ? tempFile.getAbsolutePath() : tempFile.getName())
				.withName(nameOfCSG).withScale(0.001, 0.001, 0.001);
	}

	private File meshFile(String assetName) throws IOException {
		File file = meshFiles.get(assetName);
		if (file == null) {
			// Logical names may contain paths; only generated identifiers become filenames.
			if (workingDir == null) {
				file = File.createTempFile("cadoodle-mesh-", ".obj");
				file.deleteOnExit();
			} else {
				file = new File(workingDir, "mesh-" + meshFiles.size() + ".obj");
			}
			meshFiles.put(assetName, file);
		}
		return file;
	}

	public String getMujocoName(MobileBase cat) {
		return cat.getScriptingName().trim() + "_base";
	}

	public void loadCadForMobileBase(CSGDatabaseInstance db, MobileBaseCadManager cadMan) {
		cadMan.run();
		if (!cadMan.isCADstarted() && cadMan.getProcesIndictor().get() < 0.1) {
			cadMan.generateCad(db);
		}
		long start = System.currentTimeMillis();
		waitForCad(cadMan, start);
	}

	public void waitForCad(MobileBaseCadManager cadMan, long start) {
		double percent;

		while ((percent = cadMan.getProcesIndictor().get()) < 0.999) {

			try {
				Thread.sleep(1000);
			} catch (InterruptedException e) {
				// Auto-generated catch block
				e.printStackTrace();
				throw new RuntimeException(e);
			}
			com.neuronrobotics.sdk.common.Log.error("Waiting for cad to process " + percent);
		}
	}

	/**
	 * @return the timestep
	 */
	public double getTimestep() {
		return timestep;
	}

	/**
	 * @param timestep the timestep to set
	 */
	public void setTimestep(double timestep) {
		new PhysicsStepSchedule(timestep, MAXIMUM_INTEGRATION_TIMESTEP_SECONDS);
		this.timestep = timestep;
	}

	/**
	 * @param iterations the iterations to set
	 */
	public void setIterations(int iterations) {
		this.iterations = iterations;
	}

	/**
	 * @return the condim
	 */
	public int getCondim() {
		return condim;
	}

	/*
	 * condim 1 Frictionless contact. 3 Regular frictional contact, opposing slip in
	 * the tangent plane. 4 Frictional contact, opposing slip in the tangent plane
	 * and rotation around the contact normal. This is useful for modeling soft
	 * contacts (independent of contact penetration). 6 Frictional contact, opposing
	 * slip in the tangent plane, rotation around the contact normal and rotation
	 * around the two axes of the tangent plane. The latter frictional effects are
	 * useful for preventing objects from indefinite rolling.
	 */
	public void setCondim(int condim) {
		switch (condim) {
			case 1 :
			case 3 :
			case 4 :
			case 6 :
				this.condim = condim;
				return;
			default :
				throw new RuntimeException("	 * condim\n" + "		1 Frictionless contact.\n"
						+ "		3 Regular frictional contact, opposing slip in the tangent plane.\n"
						+ "		4 Frictional contact, opposing slip in the tangent plane and rotation around the contact normal. This is useful for modeling soft contacts (independent of contact penetration).\n"
						+ "		6 Frictional contact, opposing slip in the tangent plane, rotation around the contact normal and rotation around the two axes of the tangent plane. The latter frictional effects are useful for preventing objects from indefinite rolling.\n"
						+ "");
		}
	}

	/**
	 * @return the mRuntime
	 */
	public MuJoCoModelManager getmRuntime() {
		if (mRuntime == null)
			try {
				new RuntimeException("ERROR loading runtime before it was generated").printStackTrace();
				generateNewModel(db);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		return mRuntime;
	}

	/**
	 * @param mRuntime the mRuntime to set
	 */
	public void setmRuntime(MuJoCoModelManager mRuntime) {
		Objects.requireNonNull(mRuntime, "Runtime");
		PhysicsStepSchedule schedule = builtStepSchedule
				.orElseThrow(() -> new IllegalStateException("Initialize a model before installing its runtime"));
		if (Double.compare(mRuntime.getTimestepSeconds(), schedule.getIntegrationTimestepSeconds()) != 0) {
			throw new IllegalArgumentException("Runtime native timestep does not match the built physics schedule");
		}
		mRuntime.setController(this);
		this.mRuntime = mRuntime;
		activeStepSchedule = Optional.of(schedule);
	}

	public TransformNR mujocoToTransformNR(double[] bodyPose) {
		// cartesian pose, Xm, Ym, Zm, QuatW, QuatX, QuatY, QuatZ
		double x = bodyPose[0] * 1000.0;
		double y = bodyPose[1] * 1000.0;
		double z = bodyPose[2] * 1000.0;

		// if(print)
		// println "coords "+[x,y,z]+" "+[qw, qx, qy, qz]

		RotationNR local = new RotationNR(bodyPose[3], bodyPose[4], bodyPose[5], bodyPose[6]);

		return new TransformNR(x, y, z, local);
	}

	/**
	 * @return the integratorType
	 */
	public KwIntegrator getIntegratorType() {
		return integratorType;
	}

	/**
	 * @param integratorType the integratorType to set
	 */
	public void setIntegratorType(KwIntegrator integratorType) {
		this.integratorType = integratorType;
	}
}
