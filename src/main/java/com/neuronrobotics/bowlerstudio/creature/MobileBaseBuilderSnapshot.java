package com.neuronrobotics.bowlerstudio.creature;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.AbstractAddFrom;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleJsonOperationAdapterFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.ModifyLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.SetRobotFiducial;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

/** Deep, JSON-persistable builder state; restoration never edits the document timeline. */
public final class MobileBaseBuilderSnapshot {
	private static final Gson JSON = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
			.registerTypeAdapterFactory(new CaDoodleJsonOperationAdapterFactory()).create();

	private enum SourceKind {
		PROJECT_LOCAL, EXTERNAL
	}
	private enum ReferenceKind {
		TIMELINE, DETACHED
	}

	@Expose
	private int version;
	@Expose
	private int boundary;
	@Expose
	private String name;
	@Expose
	private String source;
	@Expose
	private SourceKind sourceKind;
	@Expose
	private String xmlName;
	@Expose
	private String sourceFile;
	@Expose
	private Map<String, Map<Integer, Boolean>> deviceChannelMap;
	@Expose
	private List<Entry> operations;

	private static final class Entry {
		@Expose
		private ReferenceKind kind;
		@Expose
		private List<Integer> timelineIndices;
		@Expose
		private JsonElement payload;
		@Expose
		private List<String> outputNames;
		@Expose
		private boolean forceLoad;
		@Expose
		private boolean undo;
		@Expose
		private ControllerFeatures unallocatedNeeds;
		@Expose
		private ControllerFeatures unallocatedProvides;
	}

	private MobileBaseBuilderSnapshot() {
	}

	public int getBoundary() {
		return boundary;
	}

	public static MobileBaseBuilderSnapshot capture(MobileBaseBuilder builder, CaDoodleFile file, int boundary) {
		Objects.requireNonNull(builder, "builder");
		Objects.requireNonNull(file, "file");
		require(boundary >= 0 && boundary <= file.getOperations().size(), "Invalid builder snapshot boundary");
		MobileBaseBuilderSnapshot snapshot = new MobileBaseBuilderSnapshot();
		snapshot.version = 1;
		snapshot.boundary = boundary;
		snapshot.name = text(builder.snapshotName(), "builder name");
		snapshot.source = builder.snapshotSource() == null || builder.snapshotSource().isEmpty()
				? projectDirectory(file).getAbsolutePath()
				: text(builder.snapshotSource(), "builder source");
		snapshot.xmlName = builder.snapshotXmlName();
		if (snapshot.xmlName != null)
			text(snapshot.xmlName, "builder XML name");
		String[] self = builder.getMobileBase().getGitSelfSource();
		snapshot.sourceFile = self != null && self.length > 1 && self[1] != null && !self[1].isEmpty()
				? self[1]
				: snapshot.xmlName != null ? snapshot.xmlName : builder.getMobileBase().getScriptingName();
		text(snapshot.sourceFile, "robot source file");
		snapshot.sourceKind = new File(snapshot.source).toPath().toAbsolutePath().normalize()
				.equals(projectDirectory(file).toPath().normalize()) ? SourceKind.PROJECT_LOCAL : SourceKind.EXTERNAL;
		snapshot.deviceChannelMap = copyChannels(builder.snapshotChannels());
		snapshot.operations = new ArrayList<>();
		for (CaDoodleOperation operation : builder.operations) {
			Entry entry = new Entry();
			entry.timelineIndices = new ArrayList<>();
			boolean inTimeline = false;
			for (int i = 0; i < file.getOperations().size(); i++) {
				if (file.getOperations().get(i) == operation) {
					inTimeline = true;
					if (i < boundary)
						entry.timelineIndices.add(i);
				}
			}
			if (inTimeline && entry.timelineIndices.isEmpty())
				continue;
			validateOperation(operation);
			entry.kind = inTimeline ? ReferenceKind.TIMELINE : ReferenceKind.DETACHED;
			entry.payload = JSON.toJsonTree(operation, CaDoodleOperation.class);
			entry.outputNames = new ArrayList<>(operation.getNamesAddedInThisOperation());
			if (operation instanceof AddRobotLimb) {
				AddRobotLimb limb = (AddRobotLimb) operation;
				entry.forceLoad = limb.forceLoad;
				entry.unallocatedNeeds = deepFeatures(limb.getUnallocatedNeeds());
				entry.unallocatedProvides = deepFeatures(limb.getUnallocatedProvides());
			} else if (operation instanceof AddRobotController) {
				AddRobotController controller = (AddRobotController) operation;
				entry.unallocatedNeeds = deepFeatures(controller.getUnallocatedNeeds());
				entry.unallocatedProvides = deepFeatures(controller.getUnallocatedProvides());
			} else if (operation instanceof ModifyLimb) {
				entry.undo = ((ModifyLimb) operation).isUndo();
			} else if (operation instanceof SetRobotFiducial) {
				entry.undo = ((SetRobotFiducial) operation).isUndo();
			}
			snapshot.operations.add(entry);
		}
		return snapshot;
	}

	public Restored restore(CaDoodleFile file, MobileBase parsedBase) {
		Objects.requireNonNull(file, "file");
		Objects.requireNonNull(parsedBase, "parsedBase");
		require(version == 1, "Unsupported builder snapshot version: " + version);
		require(boundary >= 0 && boundary <= file.getOperations().size(), "Invalid builder snapshot boundary");
		text(name, "builder name");
		text(source, "builder source");
		if (xmlName != null)
			text(xmlName, "builder XML name");
		require(sourceKind != null, "Missing builder source kind");
		require(operations != null, "Missing builder operations");
		Map<String, Map<Integer, Boolean>> channels = copyChannels(deviceChannelMap);
		List<CaDoodleOperation> restored = new ArrayList<>();
		Map<Integer, CaDoodleOperation> timeline = new LinkedHashMap<>();
		for (Entry entry : operations) {
			require(entry != null && entry.kind != null && entry.timelineIndices != null,
					"Invalid builder operation reference");
			require((entry.kind == ReferenceKind.DETACHED) == entry.timelineIndices.isEmpty(),
					"Builder operation reference kind does not match indices");
			require(entry.payload != null && entry.payload.isJsonObject(), "Missing builder operation payload");
			CaDoodleOperation operation;
			try {
				JsonElement data = entry.payload.getAsJsonObject().get("data");
				String type = entry.payload.getAsJsonObject().get("type").getAsString();
				String key = "SetRobotFiducial".equals(type) ? "robotName" : "name";
				require(data != null && data.isJsonObject() && data.getAsJsonObject().has(key),
						"Missing builder operation identity");
				text(data.getAsJsonObject().get(key).getAsString(), "operation identity");
				operation = JSON.fromJson(entry.payload, CaDoodleOperation.class);
			} catch (RuntimeException failure) {
				throw new IllegalArgumentException("Invalid builder operation payload", failure);
			}
			validateOperation(operation);
			operation.setCaDoodleFile(file);
			require(entry.outputNames != null, "Missing builder operation output names");
			if (operation instanceof AbstractAddFrom) {
				for (String outputName : entry.outputNames)
					((AbstractAddFrom) operation).addNameInThisOperation(text(outputName, "output name"));
			} else {
				require(entry.outputNames.isEmpty(), "Fiducial edits do not create output objects");
			}
			if (operation instanceof AddRobotLimb) {
				AddRobotLimb limb = (AddRobotLimb) operation;
				DHParameterKinematics kin = parsedBase.getLimbByName(limb.getName());
				require(kin != null, "Missing frozen limb: " + limb.getName());
				limb.setKinematics(kin);
				limb.forceLoad = entry.forceLoad;
				restoreFeatures(limb.getUnallocatedNeeds(), entry.unallocatedNeeds);
				restoreFeatures(limb.getUnallocatedProvides(), entry.unallocatedProvides);
			} else if (operation instanceof AddRobotController) {
				AddRobotController controller = (AddRobotController) operation;
				restoreFeatures(controller.getUnallocatedNeeds(), entry.unallocatedNeeds);
				restoreFeatures(controller.getUnallocatedProvides(), entry.unallocatedProvides);
			} else if (operation instanceof ModifyLimb) {
				((ModifyLimb) operation).setUndo(entry.undo);
			} else if (operation instanceof SetRobotFiducial) {
				((SetRobotFiducial) operation).restoreUndoState(entry.undo);
			}
			for (Integer index : entry.timelineIndices) {
				require(index != null && index >= 0 && index < boundary, "Builder operation index outside prefix");
				require(!timeline.containsKey(index), "Duplicate builder operation timeline index: " + index);
				CaDoodleOperation original = file.getOperations().get(index);
				require(original != null && original.getClass() == operation.getClass()
						&& Objects.equals(identity(original), identity(operation)),
						"Builder operation does not match timeline index: " + index);
				timeline.put(index, operation);
			}
			restored.add(operation);
		}
		String restoredSource = sourceKind == SourceKind.PROJECT_LOCAL
				? projectDirectory(file).getAbsolutePath()
				: source;
		MobileBaseBuilder builder = MobileBaseBuilder.restoreSnapshot(file, parsedBase, name, restoredSource, xmlName,
				channels, restored);
		String restoredFile = sourceFile != null
				? text(sourceFile, "robot source file")
				: xmlName != null ? xmlName : parsedBase.getScriptingName();
		parsedBase.setGitSelfSource(new String[]{restoredSource, restoredFile});
		return new Restored(builder, timeline);
	}

	private static void validateOperation(CaDoodleOperation operation) {
		require(operation != null, "Missing builder operation");
		Class<?> type = operation.getClass();
		require(type == AddRobotController.class || type == AddRobotLimb.class || type == ModifyLimb.class
				|| type == SetRobotFiducial.class, "Unsupported builder operation: " + type.getName());
		text(identity(operation), "operation identity");
		if (operation instanceof AddRobotController) {
			ControllerOption option = ((AddRobotController) operation).getController();
			require(option != null && option.getProvides() != null && option.getConsumes() != null,
					"Missing controller resource definition");
		} else if (operation instanceof AddRobotLimb) {
			AddRobotLimb limb = (AddRobotLimb) operation;
			LimbOption option = limb.getLimbOption();
			require(option != null && option.getType() != null && option.getProvides() != null
					&& option.getConsumes() != null, "Missing limb resource definition");
			require(limb.getActuatorAssignments() != null, "Missing limb actuator assignments");
			for (Integer index : limb.getActuatorIndexOrder())
				require(index != null && index >= 0, "Invalid limb actuator index");
			require(limb.getActuatorAssignments().isEmpty()
					|| limb.getActuatorAssignments().size() == limb.getActuatorIndexOrder().size(),
					"Limb actuator assignments do not match indices");
			for (ActuatorIndexAllocator.Assignment assignment : limb.getActuatorAssignments()) {
				require(assignment != null && assignment.getFeature() != null, "Invalid limb actuator assignment");
				text(assignment.getDeviceScriptingName(), "actuator device name");
			}
		}
	}

	private static String identity(CaDoodleOperation operation) {
		return operation instanceof SetRobotFiducial
				? ((SetRobotFiducial) operation).getRobotName()
				: ((AbstractAddFrom) operation).getName();
	}

	private static ControllerFeatures deepFeatures(ControllerFeatures features) {
		return JSON.fromJson(JSON.toJsonTree(features), ControllerFeatures.class);
	}

	private static void restoreFeatures(ControllerFeatures target, ControllerFeatures saved) {
		require(saved != null, "Missing allocation resource state");
		target.servoChannels = saved.servoChannels;
		target.vexV5Motors = saved.vexV5Motors;
		target.hiwonderBus = saved.hiwonderBus;
		target.dynamixelBus = saved.dynamixelBus;
		target.steppers = saved.steppers;
		target.motorChannels = saved.motorChannels;
		target.analogSensorChannels = saved.analogSensorChannels;
		target.cameras = saved.cameras;
		target.digitalSensorChannels = saved.digitalSensorChannels;
		target.inertialSensors = saved.inertialSensors;
		target.distanceSensors = saved.distanceSensors;
		target.pointCloudSensors = saved.pointCloudSensors;
		target.voltages = saved.voltages == null ? new ArrayList<Double>() : new ArrayList<>(saved.voltages);
		target.batteryWattHour = saved.batteryWattHour;
		target.batteryPeakWatt = saved.batteryPeakWatt;
	}

	private static Map<String, Map<Integer, Boolean>> copyChannels(Map<String, Map<Integer, Boolean>> source) {
		require(source != null, "Missing builder channel map");
		Map<String, Map<Integer, Boolean>> result = new LinkedHashMap<>();
		for (Map.Entry<String, Map<Integer, Boolean>> device : source.entrySet()) {
			text(device.getKey(), "channel device name");
			require(device.getValue() != null, "Missing device channel map");
			Map<Integer, Boolean> channels = new LinkedHashMap<>();
			for (Map.Entry<Integer, Boolean> channel : device.getValue().entrySet()) {
				require(channel.getKey() != null && channel.getKey() >= 0 && channel.getValue() != null,
						"Invalid device channel allocation");
				channels.put(channel.getKey(), channel.getValue());
			}
			result.put(device.getKey(), channels);
		}
		return result;
	}

	private static File projectDirectory(CaDoodleFile file) {
		require(file.getSelf() != null, "Builder snapshot requires a project file location");
		File directory = file.getSelf().getAbsoluteFile().getParentFile();
		require(directory != null, "Builder snapshot requires a project parent directory");
		return directory;
	}

	private static String text(String value, String description) {
		require(value != null && !value.trim().isEmpty(), "Missing " + description);
		return value;
	}

	private static void require(boolean condition, String message) {
		if (!condition)
			throw new IllegalArgumentException(message);
	}

	public static final class Restored {
		private final MobileBaseBuilder builder;
		private final Map<Integer, CaDoodleOperation> timelineOperations;

		private Restored(MobileBaseBuilder builder, Map<Integer, CaDoodleOperation> timelineOperations) {
			this.builder = builder;
			this.timelineOperations = Collections.unmodifiableMap(new LinkedHashMap<>(timelineOperations));
		}

		public MobileBaseBuilder getBuilder() {
			return builder;
		}

		public Map<Integer, CaDoodleOperation> getTimelineOperations() {
			return timelineOperations;
		}
	}
}
