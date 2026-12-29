package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

/** Changes root coordinates without changing world-space robot definitions. */
public final class RobotFiducialEdit {
	private RobotFiducialEdit() {
	}

	static void rebaseDefinitions(MakeRobot creator, TransformNR previous, TransformNR next) {
		TransformNR definitionRoot = previous;
		Set<CaDoodleOperation> visited = Collections.newSetFromMap(new IdentityHashMap<CaDoodleOperation, Boolean>());
		boolean afterCreator = false;
		for (CaDoodleOperation operation : creator.getCaDoodleFile().getOperations()) {
			if (operation == creator) {
				afterCreator = true;
				continue;
			}
			if (!afterCreator)
				continue;
			if (operation instanceof SetRobotFiducial) {
				SetRobotFiducial legacy = (SetRobotFiducial) operation;
				if (!creator.hasFiducialLocation() && creator.getName().equals(legacy.getRobotName())
						&& legacy.rootBeforeSnapshot().isPresent())
					definitionRoot = legacy.getLocation();
				continue;
			}
			if (!visited.add(operation))
				continue;
			TransformNR compensation = next.inverse().times(definitionRoot);
			if (operation instanceof AddRobotLimb) {
				AddRobotLimb limb = (AddRobotLimb) operation;
				if (creator.getName().equals(limb.getBuilderName()))
					limb.rebaseRootDefinition(compensation);
			} else if (operation instanceof ModifyLimb) {
				ModifyLimb limb = (ModifyLimb) operation;
				if (creator.getName().equals(limb.getBuilderName()))
					limb.rebaseRootDefinition(compensation);
			} else if (operation instanceof AddRobotController) {
				AddRobotController controller = (AddRobotController) operation;
				if (creator.getName().equals(controller.getBuilderName()))
					controller.rebaseRootDefinition(compensation);
			}
		}
	}

	public static boolean creatorIsAuthoritative(SetRobotFiducial legacy) {
		if (legacy.getCaDoodleFile() == null)
			return false;
		for (CaDoodleOperation operation : legacy.getCaDoodleFile().getOperations()) {
			if (operation instanceof MakeRobot && legacy.getRobotName().equals(((MakeRobot) operation).getName()))
				return ((MakeRobot) operation).hasFiducialLocation();
		}
		return false;
	}

	static void rebaseLive(MobileBaseBuilder builder, TransformNR desiredRoot) {
		MobileBase base = builder.getMobileBase();
		TransformNR compensation = desiredRoot.inverse().times(base.getRobotToFiducialTransform());
		for (DHParameterKinematics limb : base.getAllDHChains())
			limb.setRobotToFiducialTransform(compensation.times(limb.getRobotToFiducialTransform()));
		Set<VitaminLocation> vitamins = Collections.newSetFromMap(new IdentityHashMap<VitaminLocation, Boolean>());
		vitamins.addAll(base.getVitamins());
		for (VitaminLocation vitamin : vitamins)
			vitamin.setLocation(compensation.times(vitamin.getLocation()));
	}
}
