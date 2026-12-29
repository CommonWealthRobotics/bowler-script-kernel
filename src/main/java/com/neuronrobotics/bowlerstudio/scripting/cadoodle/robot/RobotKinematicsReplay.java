package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

/** Replays absolute limb edits and root redefinitions in their shared timeline order. */
public final class RobotKinematicsReplay {
	private RobotKinematicsReplay() {
	}

	/** Copies creation descriptors; never mutates ControllerOption's cached vitamin poses. */
	public static List<VitaminLocation> controllerVitamins(AddRobotController controller, String prefix,
			List<CaDoodleOperation> ordered) {
		TransformNR compensation = new TransformNR();
		boolean afterCreation = false;
		for (CaDoodleOperation operation : ordered) {
			if (operation == controller) {
				afterCreation = true;
				continue;
			}
			if (afterCreation && operation instanceof SetRobotFiducial) {
				SetRobotFiducial fiducial = (SetRobotFiducial) operation;
				if (!isCommitted(fiducial) || !fiducial.rootBeforeSnapshot().isPresent())
					continue;
				compensation = fiducial.getLocation().inverse().times(fiducial.rootBeforeSnapshot().get())
						.times(compensation);
			}
		}
		List<VitaminLocation> result = new ArrayList<>();
		for (VitaminLocation source : controller.getVitamins(prefix)) {
			VitaminLocation copy = new VitaminLocation(source.isScript(), source.getName(), source.getType(),
					source.getSize(), compensation.times(source.getLocation()));
			copy.setFrame(source.getFrame());
			result.add(copy);
		}
		return result;
	}

	private static boolean isCommitted(SetRobotFiducial operation) {
		int index = operation.getCaDoodleFile().opToIndex(operation);
		int cursor = operation.getCaDoodleFile().getCurrentIndex();
		return index < cursor || (index == cursor && !operation.isUndo());
	}

	public static boolean hasRootRedefinition(List<CaDoodleOperation> ordered) {
		for (CaDoodleOperation operation : ordered)
			if (operation instanceof SetRobotFiducial)
				return true;
		return false;
	}

	public static void replay(MobileBase base, List<CaDoodleOperation> ordered) {
		for (CaDoodleOperation operation : ordered) {
			if (operation instanceof SetRobotFiducial) {
				((SetRobotFiducial) operation).applySnapshot(base, true);
				break;
			}
		}
		Set<String> restored = new HashSet<>();
		for (CaDoodleOperation operation : ordered) {
			if (!(operation instanceof ModifyLimb) && !(operation instanceof SetRobotFiducial))
				continue;
			int index = operation.getCaDoodleFile().opToIndex(operation);
			int cursor = operation.getCaDoodleFile().getCurrentIndex();
			boolean undo = operation instanceof ModifyLimb
					? ((ModifyLimb) operation).isUndo()
					: ((SetRobotFiducial) operation).isUndo();
			boolean committed = index < cursor || (index == cursor && !undo);
			if (operation instanceof SetRobotFiducial) {
				if (!committed)
					break;
				((SetRobotFiducial) operation).applySnapshot(base, false);
				continue;
			}
			ModifyLimb modification = (ModifyLimb) operation;
			String name = modification.getLimbName();
			DHParameterKinematics limb = base.getLimbByName(name);
			if (limb == null || (!committed && !restored.add(name)))
				continue;
			modification.setLimb(limb);
			if (modification.getBase() != null)
				limb.setRobotToFiducialTransform(modification.getBase().copy());
			double[] joints = modification.getTip();
			if (joints != null) {
				try {
					limb.setDesiredJointSpaceVector(joints, limb.getBestTime(joints));
				} catch (Exception failure) {
					throw new IllegalStateException("Cannot replay limb " + name, failure);
				}
			}
		}
		RobotBodyTransforms.setRootFrame(base, base.getRobotToFiducialTransform());
	}
}
