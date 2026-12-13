package com.neuronrobotics.bowlerstudio.creature;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotResourceUnavailible;

/** Build-scoped channel reservations; saved channels are reserved before new allocations. */
public final class ActuatorIndexAllocator {
	public enum Feature {
		servoChannels(f -> f.servoChannels, (f, n) -> f.servoChannels = n), vexV5Motors(f -> f.vexV5Motors, (f,
				n) -> f.vexV5Motors = n), hiwonderBus(f -> f.hiwonderBus, (f, n) -> f.hiwonderBus = n), dynamixelBus(
						f -> f.dynamixelBus, (f, n) -> f.dynamixelBus = n), steppers(f -> f.steppers,
								(f, n) -> f.steppers = n), motorChannels(f -> f.motorChannels,
										(f, n) -> f.motorChannels = n), analogSensorChannels(
												f -> f.analogSensorChannels,
												(f, n) -> f.analogSensorChannels = n), cameras(f -> f.cameras,
														(f, n) -> f.cameras = n), digitalSensorChannels(
																f -> f.digitalSensorChannels,
																(f, n) -> f.digitalSensorChannels = n), inertialSensors(
																		f -> f.inertialSensors,
																		(f, n) -> f.inertialSensors = n), distanceSensors(
																				f -> f.distanceSensors,
																				(f, n) -> f.distanceSensors = n), pointCloudSensors(
																						f -> f.pointCloudSensors,
																						(f, n) -> f.pointCloudSensors = n);

		private final ToIntFunction<ControllerFeatures> get;
		private final ObjIntConsumer<ControllerFeatures> set;

		Feature(ToIntFunction<ControllerFeatures> get, ObjIntConsumer<ControllerFeatures> set) {
			this.get = get;
			this.set = set;
		}
	}

	public static final class Assignment {
		@Expose
		private String deviceScriptingName;
		@Expose
		private Feature feature;

		private Assignment(String deviceScriptingName, Feature feature) {
			this.deviceScriptingName = deviceScriptingName;
			this.feature = feature;
		}

		public String getDeviceScriptingName() {
			return deviceScriptingName;
		}

		public Feature getFeature() {
			return feature;
		}
	}

	private static final class Controller {
		final AddRobotController operation;
		final EnumMap<Feature, BitSet> occupied = new EnumMap<>(Feature.class);

		Controller(AddRobotController operation) {
			this.operation = operation;
			for (Feature feature : Feature.values())
				occupied.put(feature, new BitSet());
		}

		boolean accepts(Feature feature, int index) {
			return index >= 0 && index < feature.get.applyAsInt(operation.getController().getProvides())
					&& !occupied.get(feature).get(index);
		}
	}

	private static final class Limb {
		final List<Controller> controllers;
		ControllerFeatures remaining;
		final ArrayList<Assignment> assignments = new ArrayList<>();

		Limb(List<Controller> controllers, AddRobotLimb operation) {
			this.controllers = new ArrayList<>(controllers);
			remaining = operation.getLimbOption().getConsumes().copy();
		}
	}

	private final Map<AddRobotLimb, Limb> limbs = new LinkedHashMap<>();

	public ActuatorIndexAllocator(List<CaDoodleOperation> ordered) throws RobotResourceUnavailible {
		List<Controller> controllers = new ArrayList<>();
		for (CaDoodleOperation operation : ordered) {
			if (operation instanceof AddRobotController) {
				AddRobotController add = (AddRobotController) operation;
				for (Controller controller : controllers)
					if (controller.operation.getName().equals(add.getName()))
						throw new RobotResourceUnavailible("Duplicate controller name: " + add.getName());
				controllers.add(new Controller(add));
			} else if (operation instanceof AddRobotLimb && !limbs.containsKey(operation)) {
				AddRobotLimb add = (AddRobotLimb) operation;
				limbs.put(add, new Limb(controllers, add));
			}
		}
		// Reserve explicit ownership before inferring legacy assignments
		for (AddRobotLimb operation : limbs.keySet())
			if (!operation.getActuatorAssignments().isEmpty())
				reserve(operation);
		for (AddRobotLimb operation : limbs.keySet())
			if (operation.getActuatorAssignments().isEmpty())
				reserve(operation);
	}

	private void reserve(AddRobotLimb operation) throws RobotResourceUnavailible {
		Limb limb = limbs.get(operation);
		List<Integer> indices = operation.getActuatorIndexOrder();
		List<Assignment> saved = operation.getActuatorAssignments();
		if (!saved.isEmpty() && saved.size() != indices.size())
			throw new RobotResourceUnavailible("Actuator assignments do not match indices for " + operation.getName());
		for (int i = 0; i < indices.size(); i++) {
			Integer index = indices.get(i);
			if (index == null || index < 0)
				throw new RobotResourceUnavailible("Invalid saved actuator index for " + operation.getName());
			Assignment assignment = saved.isEmpty() ? infer(limb, index) : saved.get(i);
			Controller controller = controller(limb, assignment);
			Feature feature = assignment.feature;
			if (feature != null && controller.occupied.get(feature).get(index))
				throw new RobotResourceUnavailible("Duplicate saved " + feature + " channel " + index
						+ " on controller " + assignment.deviceScriptingName + " for limb " + operation.getName());
			if (feature == null || feature.get.applyAsInt(limb.remaining) <= 0 || !controller.accepts(feature, index))
				throw new RobotResourceUnavailible("Saved actuator channel is unavailable for " + operation.getName());

			controller.occupied.get(feature).set(index);
			feature.set.accept(limb.remaining, feature.get.applyAsInt(limb.remaining) - 1);
			limb.assignments.add(new Assignment(assignment.deviceScriptingName, feature));
		}
	}

	private static Assignment infer(Limb limb, int index) throws RobotResourceUnavailible {
		for (Controller controller : limb.controllers)
			for (Feature feature : Feature.values())
				if (feature.get.applyAsInt(limb.remaining) > 0 && controller.accepts(feature, index))
					return new Assignment(controller.operation.getName(), feature);
		throw new RobotResourceUnavailible("Cannot assign saved actuator index " + index + " to a controller");
	}

	private static Controller controller(Limb limb, Assignment assignment) throws RobotResourceUnavailible {
		if (assignment != null)
			for (Controller controller : limb.controllers)
				if (controller.operation.getName().equals(assignment.deviceScriptingName))
					return controller;
		throw new RobotResourceUnavailible("Saved actuator controller is not available");
	}

	public void allocate(AddRobotLimb operation, int linkCount) throws RobotResourceUnavailible {
		Limb limb = limbs.get(operation);
		if (limb == null)
			throw new IllegalArgumentException("Limb is not in the build timeline");
		ArrayList<Integer> indices = new ArrayList<>(operation.getActuatorIndexOrder());
		if (indices.size() > linkCount)
			throw new RobotResourceUnavailible("More saved actuator indices than links for " + operation.getName());
		ArrayList<Assignment> assignments = new ArrayList<>(limb.assignments);
		ControllerFeatures remaining = limb.remaining.copy();
		int savedCount = indices.size();
		try {
			while (indices.size() < linkCount) {
				boolean allocated = false;
				for (Controller controller : limb.controllers) {
					ControllerFeatures available = new ControllerFeatures();
					for (Feature feature : Feature.values())
						feature.set.accept(available, controller.occupied.get(feature).nextClearBit(0));
					ControllerFeatures before = remaining.copy();
					int index;
					try {
						index = ControllerFeatures.getNextIndex(remaining, available,
								controller.operation.getController().getProvides());
					} catch (RobotResourceUnavailible exhausted) {
						continue;
					}
					for (Feature feature : Feature.values()) {
						if (feature.get.applyAsInt(before) != feature.get.applyAsInt(remaining)) {
							controller.occupied.get(feature).set(index);
							indices.add(index);
							assignments.add(new Assignment(controller.operation.getName(), feature));
							break;
						}
					}
					allocated = true;
					break;
				}
				if (!allocated)
					throw new RobotResourceUnavailible("Failed to find all links for " + operation.getName() + ": "
							+ indices.size() + " of " + linkCount);
			}
		} catch (RobotResourceUnavailible failure) {
			for (int i = savedCount; i < indices.size(); i++) {
				Assignment assignment = assignments.get(i);
				controller(limb, assignment).occupied.get(assignment.feature).clear(indices.get(i));
			}
			throw failure;
		}
		operation.setActuatorIndexOrder(indices);
		operation.setActuatorAssignments(assignments);
		limb.assignments.clear();
		limb.assignments.addAll(assignments);
		limb.remaining = remaining;
	}
}
