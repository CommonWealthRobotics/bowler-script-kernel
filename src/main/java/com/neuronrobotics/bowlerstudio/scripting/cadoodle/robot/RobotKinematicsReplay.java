package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

	/** Copies creation descriptors into the effective root frame. */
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
				if (RobotFiducialEdit.creatorIsAuthoritative(fiducial) || !isCommitted(fiducial)
						|| !fiducial.rootBeforeSnapshot().isPresent())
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
			if (operation instanceof SetRobotFiducial
					&& !RobotFiducialEdit.creatorIsAuthoritative((SetRobotFiducial) operation))
				return true;
		return false;
	}

	public static void replay(MobileBase base, List<CaDoodleOperation> ordered) {
		for (CaDoodleOperation operation : ordered) {
			if (operation instanceof SetRobotFiducial
					&& !RobotFiducialEdit.creatorIsAuthoritative((SetRobotFiducial) operation)) {
				((SetRobotFiducial) operation).applySnapshot(base, true);
				break;
			}
		}
		Set<String> baselineRestored = new HashSet<>();
		for (CaDoodleOperation operation : ordered) {
			if (operation instanceof ModifyLimb) {
				ModifyLimb modification = (ModifyLimb) operation;
				String name = modification.getLimbName();
				DHParameterKinematics limb = base.getLimbByName(name);
				if (limb != null && !baselineRestored.contains(name) && modification.restoreStartingGeometry(limb))
					baselineRestored.add(name);
			}
		}
		Set<String> restored = new HashSet<>();
		Map<DHParameterKinematics, double[]> effectiveJoints = new LinkedHashMap<>();
		for (CaDoodleOperation operation : ordered) {
			if (!(operation instanceof ModifyLimb) && !(operation instanceof SetRobotFiducial))
				continue;
			if (operation instanceof SetRobotFiducial
					&& RobotFiducialEdit.creatorIsAuthoritative((SetRobotFiducial) operation))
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
			double[] previousJoints = effectiveJoints.containsKey(limb)
					? effectiveJoints.get(limb)
					: limb.getCurrentJointSpaceTarget();
			modification.setLimb(limb, previousJoints);
			if (modification.getBaseForReplay(!committed) != null)
				limb.setRobotToFiducialTransform(modification.getBaseForReplay(!committed).copy());
			// Convert legacy task-space tips in their timeline frame; defer physical joint commands.
			double[] joints;
			try {
				joints = modification.applyKinematics(!committed, previousJoints);
			} catch (Exception failure) {
				throw new IllegalStateException("Cannot resolve replay target for limb " + name, failure);
			}
			if (joints != null)
				effectiveJoints.put(limb, joints);
		}
		for (Map.Entry<DHParameterKinematics, double[]> entry : effectiveJoints.entrySet()) {
			DHParameterKinematics limb = entry.getKey();
			double[] joints = entry.getValue();
			try {
				limb.setDesiredJointSpaceVector(joints, limb.getBestTime(joints));
			} catch (Exception failure) {
				throw new IllegalStateException("Cannot replay limb " + limb.getScriptingName(), failure);
			}
		}
		RobotBodyTransforms.setRootFrame(base, base.getRobotToFiducialTransform());
	}
}
