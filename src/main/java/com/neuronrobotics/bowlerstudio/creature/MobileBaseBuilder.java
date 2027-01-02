package com.neuronrobotics.bowlerstudio.creature;

import com.neuronrobotics.bowlerstudio.scripting.RobotHelper;
import com.neuronrobotics.bowlerstudio.scripting.ScriptingEngine;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.ModifyLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.SetRobotFiducial;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotKinematicsReplay;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotResourceUnavailible;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.addons.kinematics.parallel.ParallelGroup;
import com.neuronrobotics.sdk.common.Log;

import eu.mihosoft.vrl.v3d.parametrics.CSGDatabase;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

import org.apache.commons.io.IOUtils;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

public class MobileBaseBuilder {
	private static final com.neuronrobotics.bowlerstudio.creature.firmware.FirmwareExporter FIRMWARE_EXPORTER = new com.neuronrobotics.bowlerstudio.creature.firmware.FirmwareExporter();
	/** Collects firmware templates and regenerates project-local robot configuration. */
	public File getFirmware(CaDoodleFile project) throws Exception {
		return FIRMWARE_EXPORTER.export(project, this);
	}

	private static final Object CONTROLLER_SCRIPT_LOCK = new Object();

	/** Returns the project-local controller; copies missing mapping defaults. */
	public File getControllerScript(CaDoodleFile project) throws Exception {
		if (project == null) {
			throw new IllegalArgumentException("A project is required for the controller script");
		}
		List<String> registeredNames = new ArrayList<>();
		for (Map.Entry<String, MobileBaseBuilder> entry : project.getRobots().entrySet()) {
			if (entry.getValue() == this) {
				registeredNames.add(entry.getKey());
			}
		}
		if (registeredNames.size() != 1) {
			throw new IllegalStateException("Controller builder must be registered exactly once in the project");
		}
		String builderName = registeredNames.get(0);
		if (builderName == null || builderName.trim().isEmpty() || builderName.equals(".") || builderName.equals("..")
				|| builderName.indexOf('/') >= 0 || builderName.indexOf('\\') >= 0 || builderName.indexOf(':') >= 0
				|| builderName.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("Controller builder name must be a single filename component");
		}
		File self = project.getSelf();
		if (self == null) {
			throw new IllegalStateException("The project must have a file location for its controller script");
		}
		Path directory = self.toPath().toAbsolutePath().getParent();
		if (directory == null || !Files.isDirectory(directory) || self.isDirectory()) {
			throw new IOException("The project must have an existing parent directory: " + self);
		}
		Path destination = directory.resolve(builderName + "-mappingControl.groovy");
		// Serialize publication across builder instances; readers must not see an unfinished copy.
		synchronized (CONTROLLER_SCRIPT_LOCK) {
			if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
				File source = controllerScriptSource();
				if (source == null || !source.isFile()) {
					throw new IOException("The default controller script is not a file: " + source);
				}
				try {
					Files.copy(source.toPath(), destination);
				} catch (FileAlreadyExistsException alreadyCreated) {
					// Another writer owns this file; never replace it.
				}
			}
			if (!Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("The project controller script is not a regular file: " + destination);
			}
			return destination.toFile();
		}
	}

	protected File controllerScriptSource() throws Exception {
		return ScriptingEngine.fileFromGit("https://github.com/OperationSmallKat/Katapult.git",
				"mappingControl.groovy");
	}

	// ArrayList<AddRobotController> controllers = new
	// ArrayList<AddRobotController>();
	// ArrayList<AddRobotLimb> limbs = new ArrayList<AddRobotLimb>();
	// ArrayList<ModifyLimb> mods = new ArrayList<ModifyLimb>();
	ArrayList<CaDoodleOperation> operations = new ArrayList<CaDoodleOperation>();
	private MobileBase mobileBase;
	private String gitURL;
	private String xmlName = null;

	// Channel management
	private Map<String, Map<Integer, Boolean>> deviceChannelMap = new HashMap<>();
	private CSGDatabaseInstance db;
	private String name;

	private MobileBaseBuilder() {
	}

	static MobileBaseBuilder restoreSnapshot(CaDoodleFile file, MobileBase base, String name, String source,
			String xmlName, Map<String, Map<Integer, Boolean>> channels, List<CaDoodleOperation> operations) {
		MobileBaseBuilder builder = new MobileBaseBuilder();
		builder.db = file.getCsgDBinstance();
		builder.mobileBase = base;
		builder.name = name;
		builder.gitURL = source;
		builder.xmlName = xmlName;
		builder.deviceChannelMap = channels;
		builder.operations.addAll(operations);
		base.setGitSelfSource(new String[]{source, xmlName != null ? xmlName : name});
		return builder;
	}

	String snapshotName() {
		return name != null ? name : mobileBase.getScriptingName();
	}

	String snapshotSource() {
		return gitURL;
	}

	String snapshotXmlName() {
		return xmlName;
	}

	Map<String, Map<Integer, Boolean>> snapshotChannels() {
		return deviceChannelMap;
	}

	// Constructor for creating a new MobileBase
	public MobileBaseBuilder(CSGDatabaseInstance db, String gitURL, String name) {
		this.db = db;
		this.gitURL = gitURL;
		this.name = name;
		clear(null);
	}

	// Constructor for extending an existing MobileBase
	public MobileBaseBuilder(CSGDatabaseInstance db, MobileBase existingBase) {
		this.db = db;
		this.gitURL = existingBase.getGitSelfSource()[0];
		this.mobileBase = existingBase;
		initializeChannelMap();
		scanExistingChannels();
	}

	// Copy functionality from the menu factory
	public MobileBaseBuilder copyFrom(MobileBase source, String newName) {
		try {
			mobileBase.setScriptingName(newName);
			// Copy engines
			if (source.getGitCadEngine() != null) {
				mobileBase.setGitCadEngine(copyGitFile(source.getGitCadEngine(), gitURL));
			}
			if (source.getGitWalkingEngine() != null) {
				mobileBase.setGitWalkingEngine(copyGitFile(source.getGitWalkingEngine(), gitURL));
			}

			// Copy appendages
			for (DHParameterKinematics leg : source.getLegs()) {
				DHParameterKinematics copiedLeg = copyDHParameterKinematics(leg);
				mobileBase.getLegs().add(copiedLeg);
			}

			for (DHParameterKinematics arm : source.getAppendages()) {
				DHParameterKinematics copiedArm = copyDHParameterKinematics(arm);
				mobileBase.getAppendages().add(copiedArm);
			}

			for (DHParameterKinematics wheel : source.getSteerable()) {
				DHParameterKinematics copiedWheel = copyDHParameterKinematics(wheel);
				mobileBase.getSteerable().add(copiedWheel);
			}

			for (DHParameterKinematics wheel : source.getDrivable()) {
				DHParameterKinematics copiedWheel = copyDHParameterKinematics(wheel);
				mobileBase.getDrivable().add(copiedWheel);
			}

			// Copy transforms
			mobileBase.setFiducialToGlobalTransform(source.getRobotToFiducialTransform());
			mobileBase.setIMUFromCentroid(source.getIMUFromCentroid());
		} catch (Exception e) {
			Log.error("Failed to copy from source MobileBase:");
			Log.error(e);
		}
		return this;
	}

	// // Constructor for extending an existing MobileBase with new name
	// public MobileBaseBuilder(String gitURL, MobileBase existingBase, String
	// newName) {
	// this.gitURL = gitURL;
	// this.mobileBase = existingBase;
	// this.mobileBase.setScriptingName(newName);
	// initializeChannelMap();
	// scanExistingChannels();
	// }

	public MobileBase cloneMobileBase(MobileBase source) {
		try {
			MobileBase clone = new MobileBase();
			clone.setScriptingName(source.getScriptingName());

			// Copy all appendages
			for (DHParameterKinematics leg : source.getLegs()) {
				clone.getLegs().add(copyDHParameterKinematics(leg));
			}
			for (DHParameterKinematics arm : source.getAppendages()) {
				clone.getAppendages().add(copyDHParameterKinematics(arm));
			}
			for (DHParameterKinematics wheel : source.getSteerable()) {
				clone.getSteerable().add(copyDHParameterKinematics(wheel));
			}
			for (DHParameterKinematics wheel : source.getDrivable()) {
				clone.getDrivable().add(copyDHParameterKinematics(wheel));
			}

			// Copy transforms
			if (source.getRobotToFiducialTransform() != null) {
				clone.setRobotToFiducialTransform(source.getRobotToFiducialTransform());
			}
			if (source.getIMUFromCentroid() != null) {
				clone.setIMUFromCentroid(source.getIMUFromCentroid());
			}

			// Copy engines
			if (source.getGitCadEngine() != null) {
				clone.setGitCadEngine(source.getGitCadEngine());
			}
			if (source.getGitWalkingEngine() != null) {
				clone.setGitWalkingEngine(source.getGitWalkingEngine());
			}

			return clone;
		} catch (Exception e) {
			Log.error("Failed to clone MobileBase: " + e.getMessage());
			return new MobileBase();
		}
	}

	private void initializeChannelMap() {
		// Initialize with empty channel maps - will be populated as needed
	}

	private void scanExistingChannels() {
		// Scan all existing appendages to build current channel usage map
		scanAppendageChannels(mobileBase.getLegs());
		scanAppendageChannels(mobileBase.getAppendages());
		scanAppendageChannels(mobileBase.getSteerable());
		scanAppendageChannels(mobileBase.getDrivable());
	}

	private void scanAppendageChannels(List<DHParameterKinematics> appendages) {
		for (DHParameterKinematics appendage : appendages) {
			for (LinkConfiguration conf : appendage.getLinkConfigurations()) {
				String deviceName = conf.getDeviceScriptingName();
				int channel = conf.getHardwareIndex();
				if (deviceName != null) {
					reserveDeviceChannel(deviceName, channel);
				}
			}
		}
	}

	// Getter for the current MobileBase instance
	public MobileBase getMobileBase() {
		return mobileBase;
	}

	public MobileBaseBuilder setXmlName(String xmlName) {
		this.xmlName = xmlName;
		return this;
	}

	public MobileBaseBuilder setGitCadEngine(String gitURL, String filename) {
		mobileBase.setGitCadEngine(new String[]{gitURL, filename});
		return this;
	}

	public MobileBaseBuilder setGitWalkingEngine(String gitURL, String filename) {
		mobileBase.setGitWalkingEngine(new String[]{gitURL, filename});
		return this;
	}

	public MobileBaseBuilder setRobotToFiducialTransform(TransformNR transform) {
		mobileBase.setRobotToFiducialTransform(transform);
		return this;
	}

	public MobileBaseBuilder setIMUFromCentroid(TransformNR transform) {
		mobileBase.setIMUFromCentroid(transform);
		return this;
	}

	public MobileBaseBuilder setBodyMass(double mass) {
		// Note: MobileBase doesn't seem to have a setBodyMass method
		// You may need to add this functionality to MobileBase or handle it differently
		return this;
	}

	// Leg management
	public MobileBaseBuilder addLeg(DHParameterKinematics leg) {
		if (leg != null) {
			configureAppendage(leg);
			mobileBase.getLegs().add(leg);
		}
		return this;
	}

	public MobileBaseBuilder addDefaultLeg(String legName) {
		try {
			String xmlContent = ScriptingEngine.codeFromGit(
					"https://github.com/CommonWealthRobotics/BowlerStudioExampleRobots.git", "defaultleg.xml")[0];
			DHParameterKinematics newLeg = new DHParameterKinematics(null, IOUtils.toInputStream(xmlContent, "UTF-8"));
			newLeg.setScriptingName(legName);
			MobileBaseLoader.setDefaultDhParameterKinematics(db, newLeg);

			return addLeg(newLeg);
		} catch (Exception e) {
			Log.error("Failed to add default leg: " + e.getMessage());
			return this;
		}
	}

	// Arm management
	public MobileBaseBuilder addArm(DHParameterKinematics arm) {
		if (arm != null) {
			configureAppendage(arm);
			mobileBase.getAppendages().add(arm);
		}
		return this;
	}

	public MobileBaseBuilder addDefaultArm(String armName) {
		try {
			String xmlContent = ScriptingEngine.codeFromGit(
					"https://github.com/CommonWealthRobotics/BowlerStudioExampleRobots.git", "defaultarm.xml")[0];
			DHParameterKinematics newArm = new DHParameterKinematics(null, IOUtils.toInputStream(xmlContent, "UTF-8"));
			newArm.setScriptingName(armName);
			MobileBaseLoader.setDefaultDhParameterKinematics(db, newArm);

			return addArm(newArm);
		} catch (Exception e) {
			Log.error("Failed to add default arm: " + e.getMessage());
			return this;
		}
	}

	// Wheel management
	public MobileBaseBuilder addSteerableWheel(DHParameterKinematics wheel) {
		if (wheel != null) {
			configureAppendage(wheel);
			mobileBase.getSteerable().add(wheel);
		}
		return this;
	}

	public MobileBaseBuilder addDefaultSteerableWheel(String wheelName) {
		try {
			String xmlContent = ScriptingEngine.codeFromGit(
					"https://github.com/CommonWealthRobotics/BowlerStudioExampleRobots.git", "defaultSteerable.xml")[0];
			DHParameterKinematics newWheel = new DHParameterKinematics(null,
					IOUtils.toInputStream(xmlContent, "UTF-8"));
			newWheel.setScriptingName(wheelName);
			MobileBaseLoader.setDefaultDhParameterKinematics(db, newWheel);

			return addSteerableWheel(newWheel);
		} catch (Exception e) {
			Log.error("Failed to add default steerable wheel: " + e.getMessage());
			return this;
		}
	}

	public MobileBaseBuilder addFixedWheel(DHParameterKinematics wheel) {
		if (wheel != null) {
			configureAppendage(wheel);
			mobileBase.getDrivable().add(wheel);
		}
		return this;
	}

	public MobileBaseBuilder addFixedWheelFromOptions(CSGDatabaseInstance db, String wheelType) {
		try {
			@SuppressWarnings("unchecked")
			HashMap<String, HashMap<String, Object>> options = (HashMap<String, HashMap<String, Object>>) ScriptingEngine
					.gitScriptRun(CSGDatabase.getInstance(),
							"https://github.com/CommonWealthRobotics/BowlerStudioExampleRobots.git",
							"wheelOptions.json");

			if (options.containsKey(wheelType)) {
				HashMap<String, Object> values = options.get(wheelType);

				if (wheelType.toLowerCase().contains("fixed")) {
					String xmlContent = ScriptingEngine.codeFromGit(values.get("scriptGit").toString(),
							values.get("scriptFile").toString())[0];
					DHParameterKinematics newWheel = new DHParameterKinematics(null,
							IOUtils.toInputStream(xmlContent, "UTF-8"));
					MobileBaseLoader.setDefaultDhParameterKinematics(db, newWheel);

					return addFixedWheel(newWheel);
				} else {
					MobileBase base = RobotHelper.fileToRobot(db, values.get("scriptGit").toString(),
							values.get("scriptFile").toString());
					DHParameterKinematics newWheel = base.getDrivable().get(0);
					return addFixedWheel(newWheel);
				}
			}
		} catch (Exception e) {
			Log.error("Failed to add wheel from options: " + e.getMessage());
		}
		return this;
	}

	// Parallel group management
	public MobileBaseBuilder addParallelGroup(ParallelGroup group) {
		if (group != null) {
			// Note: Need to add parallel group support to MobileBase if not already present
			// mobileBase.getParallelGroups().add(group);
		}
		return this;
	}

	// Channel management methods
	public MobileBaseBuilder reserveDeviceChannel(String deviceName, int channel) {
		deviceChannelMap.computeIfAbsent(deviceName, k -> new HashMap<>()).put(channel, true);
		return this;
	}

	private void configureAppendage(DHParameterKinematics appendage) {
		// Set CAD engine if available
		String[] cadEngine = mobileBase.getGitCadEngine();
		if (cadEngine != null) {
			appendage.setGitCadEngine(cadEngine);
		}

		// Configure channels for all links
		for (LinkConfiguration conf : appendage.getLinkConfigurations()) {
			assignNextAvailableChannel(conf);
		}
	}

	private void assignNextAvailableChannel(LinkConfiguration conf) {
		// Try to find an available channel
		for (Map.Entry<String, Map<Integer, Boolean>> deviceEntry : deviceChannelMap.entrySet()) {
			String deviceName = deviceEntry.getKey();
			Map<Integer, Boolean> channels = deviceEntry.getValue();

			for (int i = 0; i < 48; i++) {
				if (!channels.containsKey(i)) {
					conf.setDeviceScriptingName(deviceName);
					conf.setHardwareIndex(i);
					channels.put(i, true);
					return;
				}
			}
		}

		// If no channels available, create a new device
		String newDeviceName = conf.getDeviceScriptingName() + "_new";
		conf.setDeviceScriptingName(newDeviceName);
		conf.setHardwareIndex(0);
		reserveDeviceChannel(newDeviceName, 0);
	}

	private DHParameterKinematics copyDHParameterKinematics(DHParameterKinematics source) throws Exception {
		// Create a copy by serializing and deserializing XML
		String xml = source.getAppendageXml();
		DHParameterKinematics copy = new DHParameterKinematics(null, IOUtils.toInputStream(xml, "UTF-8"));

		// Copy git engines
		if (source.getGitCadEngine() != null) {
			copy.setGitCadEngine(copyGitFile(source.getGitCadEngine(), gitURL));
		}
		if (source.getGitDhEngine() != null) {
			copy.setGitDhEngine(copyGitFile(source.getGitDhEngine(), gitURL));
		}
		MobileBaseLoader.setDefaultDhParameterKinematics(db, copy);

		return copy;
	}

	private String[] copyGitFile(String[] sourceGit, String targetGit) {
		return ScriptingEngine.copyGitFile(sourceGit[0], targetGit, sourceGit[1]);
	}

	public File getFile() throws Exception {
		return ScriptingEngine.fileFromGit(gitURL, mobileBase.getScriptingName() + ".xml");
	}

	protected boolean requiresActuatorAllocation() {
		return true;
	}

	public MobileBase build(CSGDatabaseInstance db) throws Exception {
		if (!mobileBase.isAvailable())
			mobileBase.connect();
		this.db = db;
		String filename = (xmlName != null) ? xmlName : mobileBase.getScriptingName();
		mobileBase.setGitSelfSource(new String[]{gitURL, filename});
		ArrayList<ModifyLimb> toRemove = new ArrayList<ModifyLimb>();
		// undo/redo churn reorders the operations list, so apply them in
		// timeline order: the limb must exist before its modifications run
		ArrayList<CaDoodleOperation> ordered = new ArrayList<CaDoodleOperation>(operations);
		ordered.sort((a, b) -> Integer.compare(getOperationIndex(a), getOperationIndex(b)));
		Optional<ActuatorIndexAllocator> allocator = requiresActuatorAllocation()
				? Optional.of(new ActuatorIndexAllocator(ordered))
				: Optional.empty();

		for (int i = 0; i < ordered.size(); i++) {
			CaDoodleOperation op = ordered.get(i);
			if (AddRobotController.class.isInstance(op)) {
				AddRobotController con = (AddRobotController) op;
				for (VitaminLocation l : RobotKinematicsReplay.controllerVitamins(con, con.getName() + "_" + i,
						ordered)) {
					try {
						if (!mobileBase.hasVitamin(l))
							mobileBase.addVitamin(l);
						else
							for (VitaminLocation existing : mobileBase.getVitamins())
								if (existing.getName().equals(l.getName()))
									existing.setLocation(l.getLocation().copy());
					} catch (Exception ex) {
						com.neuronrobotics.sdk.common.Log.error(ex);

					}
				}
			}
			try {
				if (AddRobotLimb.class.isInstance(op)) {
					AddRobotLimb limbOperation = (AddRobotLimb) op;
					if (mobileBase.getLimbByName(limbOperation.getName()) == null) {
						TransformNR location = limbOperation.getLocation();
						LimbOption limbOption = limbOperation.getLimbOption();
						DHParameterKinematics kin = limbOption.getDefaultDHPKinematics(db, limbOperation.getName());
						if (allocator.isPresent()) {
							allocator.get().allocate(limbOperation, kin.getNumberOfLinks());
							applyActuatorAssignments(limbOperation, kin);
						}
						TransformNR existing = kin.getRobotToFiducialTransform();
						kin.setRobotToFiducialTransform(location.copy().times(existing));
						kin.setGlobalToFiducialTransform(mobileBase.forwardOffset(new TransformNR()));
						kin.connect();
						kin.zero();
						// a redo after an undo re-creates the limb object while
						// the timeline cache still welds its CAD to the destroyed
						// object's render Affines; hand the Affines over or every
						// later undo/redo moves a mesh nothing displays
						transferRenderAffines(limbOperation.getKinematics(), kin);
						limbOperation.setKinematics(kin);
						// Limbs added after base.connect() need their feedback routed to the renderer;
						kin.addJointSpaceListener(mobileBase);
						switch (limbOption.getType()) {
							case arm :
							case flap :
							case hand :
							case head :
								mobileBase.getAppendages().add(kin);
								break;
							case leg :
								mobileBase.getLegs().add(kin);
								break;
							case steerable :
								mobileBase.getSteerable().add(kin);
								break;
							case wheel :
								mobileBase.getFixed().add(kin);
								break;
							default :
								throw new RuntimeException("Unknown limb type in builder! " + limbOption.getType());
						}
					} else {
						DHParameterKinematics kin = mobileBase.getLimbByName(limbOperation.getName());
						if (allocator.isPresent()) {
							allocator.get().allocate(limbOperation, kin.getNumberOfLinks());
							applyActuatorAssignments(limbOperation, kin);
						}
					}
				}
			} catch (RobotResourceUnavailible ex) {
				Log.error(ex);
			}
			if (ModifyLimb.class.isInstance(op) && !RobotKinematicsReplay.hasRootRedefinition(ordered))
				applyModification((ModifyLimb) op, ordered);
		}
		if (RobotKinematicsReplay.hasRootRedefinition(ordered))
			RobotKinematicsReplay.replay(mobileBase, ordered);
		operations.removeAll(toRemove);
		getCadManager().render();

		// Push to git
		ScriptingEngine.pushCodeToGit(gitURL, null, filename, mobileBase.getXml(), "Builder Write XML", true);
		return mobileBase;
	}

	private void applyActuatorAssignments(AddRobotLimb operation, DHParameterKinematics kin) {
		for (int i = 0; i < kin.getNumberOfLinks(); i++) {
			LinkConfiguration configuration = kin.getLinkConfiguration(i);
			int index = operation.getActuatorIndexOrder().get(i);
			String deviceName = operation.getActuatorAssignments().get(i).getDeviceScriptingName();
			if (configuration.getHardwareIndex() != index
					|| !deviceName.equals(configuration.getDeviceScriptingName())) {
				configuration.setHardwareIndex(index);
				configuration.setDeviceScriptingName(deviceName);
				kin.getFactory().refreshHardwareLayer(configuration);
			}
		}
	}

	// Moves the render Affines of a destroyed limb onto its replacement so
	// cached CSGs welded to them keep tracking the live limb
	private void transferRenderAffines(DHParameterKinematics from, DHParameterKinematics to) {
		if (from == null || to == null)
			return;
		if (from.getRootListener() != null && to.getRootListener() == null)
			to.setRootListener(from.getRootListener());
		if (from.getNumberOfLinks() != to.getNumberOfLinks())
			return;
		for (int i = 0; i < to.getNumberOfLinks(); i++) {
			DHLink oldLink = from.getChain().getLinks().get(i);
			DHLink newLink = to.getChain().getLinks().get(i);
			if (oldLink.getListener() != null && newLink.getListener() == null)
				newLink.setListener(oldLink.getListener());
			AbstractLink oldAbstract = from.getAbstractLink(i);
			AbstractLink newAbstract = to.getAbstractLink(i);
			if (oldAbstract.getGlobalPositionListener() != null && newAbstract.getGlobalPositionListener() == null)
				newAbstract.setGlobalPositionListener(oldAbstract.getGlobalPositionListener());
		}
	}

	// Rebuilds the limb state from the modification timeline. The cursor
	// decides what each entry carries: entries inside it apply their
	// committed values, the first entry at or after it restores its stored
	// pre-commit snapshot, and later undone entries stay silent.
	// Position-based, because the limb-handle UI re-commits the same op
	// object and one object can sit at two timeline indices; the stored
	// snapshot carries the as-added state when nothing was committed before
	private void applyModification(ModifyLimb first, ArrayList<CaDoodleOperation> ordered) {
		String limbName = first.getLimbName();
		if (limbName == null)
			return;
		DHParameterKinematics kin = mobileBase.getLimbByName(limbName);
		if (kin == null)
			return;
		for (CaDoodleOperation operation : ordered) {
			if (operation instanceof ModifyLimb) {
				ModifyLimb modification = (ModifyLimb) operation;
				if (limbName.equals(modification.getLimbName()) && modification.restoreStartingGeometry(kin))
					break;
			}
		}
		boolean undoneRestored = false;
		int cursor = -1;
		if (first.getCaDoodleFile() != null)
			cursor = first.getCaDoodleFile().getCurrentIndex();
		for (int i = 0; i < ordered.size(); i++) {
			CaDoodleOperation op = ordered.get(i);
			if (!ModifyLimb.class.isInstance(op))
				continue;
			ModifyLimb mod = (ModifyLimb) op;
			if (!limbName.equals(mod.getLimbName()))
				continue;
			mod.setLimb(kin);
			int opIndex = getOperationIndex(op);
			// undone means past the cursor, or sitting exactly on it with the
			// undo flag raised (back() steps the cursor down before undo()
			// runs). An entry on the cursor with the flag clear is the op
			// being committed right now: process() applies it before the
			// cursor increments
			boolean committed = opIndex != Integer.MAX_VALUE
					&& (opIndex < cursor || (opIndex == cursor && !mod.isUndo()));
			if (committed) {
				applyValues(kin, mod, false);
				undoneRestored = false;
			} else if (!undoneRestored) {
				// first undone entry: hand the limb back to where the last
				// committed entry left it: the entry's stored snapshot was
				// captured at its commit and holds exactly that state, which
				// the committed values of earlier entries cannot reproduce
				// (an entry may move only the tip while its predecessors
				// moved only the base)
				applyValues(kin, mod, true);
				undoneRestored = true;
			}
		}
	}

	private void applyValues(DHParameterKinematics kin, ModifyLimb mod, boolean before) {
		TransformNR base = mod.getBaseForReplay(before);
		if (base != null)
			kin.setRobotToFiducialTransform(base.copy());
		try {
			double[] joints = mod.applyKinematics(before, kin.getCurrentJointSpaceTarget());
			if (joints != null)
				kin.setDesiredJointSpaceVector(joints, kin.getBestTime(joints));
		} catch (Exception failure) {
			throw new IllegalStateException("Cannot replay limb " + kin.getScriptingName(), failure);
		}
	}

	// timeline position of an operation, unknown operations sort last so limbs
	// are always created before any modification that references them
	private int getOperationIndex(CaDoodleOperation op) {
		try {
			return op.getCaDoodleFile().opToIndex(op);
		} catch (Exception e) {
			return Integer.MAX_VALUE;
		}
	}

	/** Includes controller vitamins whose CAD has not yet been built. */
	public List<VitaminLocation> getRootControllerVitamins() {
		ArrayList<CaDoodleOperation> ordered = new ArrayList<>(operations);
		ordered.sort((a, b) -> Integer.compare(getOperationIndex(a), getOperationIndex(b)));
		List<VitaminLocation> result = new ArrayList<>();
		for (int i = 0; i < ordered.size(); i++) {
			if (ordered.get(i) instanceof AddRobotController) {
				AddRobotController controller = (AddRobotController) ordered.get(i);
				result.addAll(
						RobotKinematicsReplay.controllerVitamins(controller, controller.getName() + "_" + i, ordered));
			}
		}
		return result;
	}

	public void addController(AddRobotController controller) {
		if (!operations.contains(controller))
			operations.add(controller);
	}

	public void removeController(AddRobotController controller) {
		if (operations.contains(controller)) {
			for (int i = 0; i < operations.size(); i++) {
				CaDoodleOperation op = operations.get(i);
				if (AddRobotController.class.isInstance(op)) {
					AddRobotController con = (AddRobotController) op;
					for (VitaminLocation l : con.getVitamins(con.getName() + "_" + i)) {
						try {
							mobileBase.removeVitamin(l);
						} catch (Exception ex) {
							com.neuronrobotics.sdk.common.Log.error(ex);;
						}
					}
				}
			}
			operations.remove(controller);
		}
	}

	public ArrayList<AddRobotController> getControllers() {
		ArrayList<AddRobotController> controllers = new ArrayList<AddRobotController>();
		for (int i = 0; i < operations.size(); i++) {
			CaDoodleOperation op = operations.get(i);
			if (AddRobotController.class.isInstance(op)) {
				AddRobotController c = (AddRobotController) op;
				controllers.add(c);
			}
		}
		return controllers;
	}

	public ControllerFeatures getCapibilities() {
		return capabilities(operation -> true);
	}

	private ControllerFeatures capabilities(Predicate<CaDoodleOperation> include) {
		ControllerFeatures test = new ControllerFeatures();
		for (int i = 0; i < operations.size(); i++) {
			CaDoodleOperation op = operations.get(i);
			if (!include.test(op))
				continue;
			if (AddRobotController.class.isInstance(op)) {
				AddRobotController c = (AddRobotController) op;

				test.add(c.getController().getProvides());
				test.subtract(c.getController().getConsumes());
			}
			if (AddRobotLimb.class.isInstance(op)) {
				AddRobotLimb c = (AddRobotLimb) op;

				test.add(c.getLimbOption().getProvides());
				test.subtract(c.getLimbOption().getConsumes());
			}
		}
		return test;
	}

	public void addLimb(AddRobotLimb controller) {
		addLimb(controller, false);
	}

	public void addLimb(AddRobotLimb controller, boolean forceLoad) {
		LimbOption consumes = controller.getLimbOption();
		boolean registered = operations.contains(controller);
		ControllerFeatures available = capabilities(operation -> operation != controller);
		ControllerFeatures required = consumes.getConsumes();
		if (!available.checkHardware(required) && !forceLoad) {
			throw new RuntimeException("Robot doesnt have enough resources to support " + controller.getLimbOption());
		}
		if (required != null && !available.checkPower(required)) {
			Log.warning(String.format(
					"Adding limb %s despite insufficient declared power: peak demand %.2f W, remaining %.2f W; "
							+ "energy demand %.2f Wh, remaining %.2f Wh",
					controller.getName(), required.getBatteryPeakWatts(), available.getBatteryPeakWatts(),
					required.getBatteryWattHours(), available.getBatteryWattHours()));
		}
		if (registered) {
			DHParameterKinematics kin = mobileBase.getLimbByName(controller.getName());
			if (kin != null)
				kin.removeJointSpaceUpdateListener(mobileBase);
			switch (controller.getLimbOption().getType()) {
				case arm :
				case flap :
				case hand :
				case head :
					mobileBase.getAppendages().remove(kin);
					break;
				case leg :
					mobileBase.getLegs().remove(kin);
					break;
				case steerable :
					mobileBase.getSteerable().remove(kin);
					break;
				case wheel :
					mobileBase.getFixed().remove(kin);
					break;
				default :
					throw new RuntimeException("Unknown limb type in builder! " + controller.getLimbOption().getType());
			}
		}
		if (!registered)
			operations.add(controller);
	}

	public boolean checkOptionSupported(LimbOption consumes) {
		return getCapibilities().checkHardware(consumes.getConsumes());
	}

	public void addFiducial(SetRobotFiducial operation) {
		if (!operations.contains(operation))
			operations.add(operation);
	}

	public void removeFiducial(SetRobotFiducial operation) {
		operations.remove(operation);
	}

	public void addModification(ModifyLimb modifyLimb) {
		if (!operations.contains(modifyLimb))
			operations.add(modifyLimb);
	}

	public void removeModification(ModifyLimb modifyLimb) {
		if (operations.contains(modifyLimb))
			operations.remove(modifyLimb);
	}

	public void removeLimb(AddRobotLimb controller) {
		if (operations.contains(controller))
			operations.remove(controller);
		DHParameterKinematics limb = mobileBase.getLimbByName(controller.getName());
		if (limb != null)
			limb.removeJointSpaceUpdateListener(mobileBase);
		mobileBase.deleteLimbByName(controller.getName());
	}

	public ArrayList<AddRobotLimb> getLimbs() {
		ArrayList<AddRobotLimb> limbs = new ArrayList<AddRobotLimb>();
		for (int i = 0; i < operations.size(); i++) {
			CaDoodleOperation op = operations.get(i);
			if (AddRobotLimb.class.isInstance(op)) {
				AddRobotLimb c = (AddRobotLimb) op;
				limbs.add(c);
			}
		}
		return limbs;

	}

	public MobileBaseCadManager getCadManager() {
		MobileBaseCadManager mobileBaseCadManager = loadCadManager(db, mobileBase);
		mobileBaseCadManager.setAutoRegen(false);
		mobileBaseCadManager.setConfigurationViewerMode(false);
		return mobileBaseCadManager;
	}

	protected MobileBaseCadManager loadCadManager(CSGDatabaseInstance db, MobileBase base) {
		return MobileBaseCadManager.get(db, base);
	}

	public void clear(CaDoodleOperation from) {
		if (from == null) {
			if (mobileBase != null) {
				mobileBase.disconnect();
				try {
					MobileBaseCadManager cm = MobileBaseCadManager.get(db, mobileBase);
					cm.clear();
				} catch (Exception ex) {
					Log.error(ex);
				}
			}
			this.mobileBase = new MobileBase();
			operations.clear();
		} else {
			while (operations.size() > 0) {

				CaDoodleOperation op = operations.remove(operations.size() - 1);
				if (AddRobotLimb.class.isInstance(op)) {
					AddRobotLimb c = (AddRobotLimb) op;
					DHParameterKinematics kin = c.getKinematics();
					if (kin != null)
						kin.removeJointSpaceUpdateListener(mobileBase);
					switch (c.getLimbOption().getType()) {
						case arm :
						case flap :
						case hand :
						case head :
							mobileBase.getAppendages().remove(kin);
							break;
						case leg :
							mobileBase.getLegs().remove(kin);
							break;
						case steerable :
							mobileBase.getSteerable().remove(kin);
							break;
						case wheel :
							mobileBase.getFixed().remove(kin);
							break;
						default :
							throw new RuntimeException("Unknown limb type in builder! " + c.getLimbOption().getType());
					}
				}
				if (from == op) {
					break;
				}
			}
		}
		this.mobileBase.setScriptingName(name);
		initializeChannelMap();
		if (MobileBaseCadManager.exists(mobileBase)) {
			MobileBaseCadManager.get(db, mobileBase).clear();
		}
	}

}
