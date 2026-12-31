package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.io.File;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.AbstractAddFrom;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.ICadoodleOperationUndo;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.common.Log;

import eu.mihosoft.vrl.v3d.CSG;

public class ModifyLimb extends AbstractAddFrom implements ICadoodleOperationUndo {
	@Expose(serialize = true, deserialize = true)
	String limbName;
	@Expose(serialize = true, deserialize = true)
	private TransformNR base = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR tip = null;
	@Expose(serialize = true, deserialize = true)
	@Deprecated
	private double[] jointHomeValues = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR elbow = null;

	boolean undo = false;

	@Expose(serialize = true, deserialize = true)
	private TransformNR basePrevious = null;

	@Expose(serialize = true, deserialize = true)
	@Deprecated
	private double[] jointHomeValuesPrevious = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR elbowPrevious = null;
	@Expose(serialize = true, deserialize = true)
	private List<String> names;

	@Expose(serialize = true, deserialize = true)
	private String builderName;
	private DHParameterKinematics newLimb;
	@Expose
	private LimbDhSnapshot dhBefore;
	@Expose
	private LimbDhSnapshot dhStartingGeometry;
	@Expose
	private LimbDhSnapshot dhAfter;
	@Expose
	private TransformNR tipPrevious;
	private transient double[] initialJoints;

	private boolean isLegacy() {
		return dhBefore == null && dhAfter == null
				&& (limbName != null || jointHomeValues != null || jointHomeValuesPrevious != null);
	}

	/** Bakes the live joint target once; subsequent calls do not accumulate offsets. */
	public ModifyLimb commitCurrentPose() {
		if (isLegacy() || dhAfter != null)
			return this;
		if (newLimb == null)
			throw new IllegalStateException("A limb must be assigned before committing its pose");
		dhAfter = LimbDhSnapshot.capture(newLimb, newLimb.getCurrentJointSpaceTarget());
		tip = null;
		commandJoints(dhAfter.apply(newLimb));
		return this;
	}

	private void commandJoints(double[] joints) {
		try {
			newLimb.setDesiredJointSpaceVector(joints, 0);
		} catch (Exception failure) {
			throw new IllegalStateException("Cannot set limb pose: " + limbName, failure);
		}
	}

	/** Applies absolute geometry and returns the joint target for ordered replay. */
	public double[] applyKinematics(boolean before, double[] previousJoints) throws Exception {
		if (isLegacy()) {
			if (before)
				return jointHomeValuesPrevious;
			if (tip != null && jointHomeValues == null) {
				jointHomeValues = newLimb.getDhChain().inverseKinematics(newLimb.inverseOffset(tip),
						previousJoints.clone());
				tip = null;
			}
			return jointHomeValues;
		}
		if (!before && dhAfter == null) {
			double[] target = tip == null
					? previousJoints
					: newLimb.getDhChain().inverseKinematics(newLimb.inverseOffset(tip), previousJoints.clone());
			dhAfter = LimbDhSnapshot.capture(newLimb, target);
			tip = null;
		}
		return (before ? dhBefore : dhAfter).apply(newLimb);
	}

	/** Restores the unbaked baseline before replaying preceding legacy joint-array edits. */
	public boolean restoreStartingGeometry(DHParameterKinematics limb) {
		if (dhStartingGeometry == null)
			return false;
		dhStartingGeometry.apply(limb);
		return true;
	}

	public TransformNR getBaseForReplay(boolean before) {
		return before ? basePrevious : base;
	}

	@Override
	public void pruneCleanup() {
		if (getBuilderName() != null) {
			MobileBaseBuilder builder = getRobots().get(getBuilderName());
			undo();
			builder.removeModification(this);
		}
	}

	public String getLimbName() {
		return limbName;
	}

	public String getBuilderName() {
		return builderName;
	}

	public void setBuilderName(String builderName) {
		this.builderName = builderName;
	}

	@Override
	public String getType() {
		return "ModifyLimb";
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		nameIndex = 0;
		boolean fresh = !isLegacy() && dhBefore == null;
		resolveTarget(incoming);

		ArrayList<CSG> back = new ArrayList<CSG>();
		back.addAll(incoming);
		if (getBuilderName() != null && limbName != null) {
			MobileBaseBuilder builder = getRobots().get(getBuilderName());
			if (builder == null)
				throw new IllegalStateException("Failed to find builder: " + builderName + " for limb: " + limbName);
			DHParameterKinematics current = builder.getMobileBase().getLimbByName(limbName);
			if (current == null)
				throw new IllegalStateException("Failed to find limb: " + limbName + " in builder: " + builderName);
			if (fresh)
				captureBefore(current, current.getCurrentJointSpaceTarget());
			if (getLimb() != current)
				setLimb(current);
			if (!isLegacy() && dhAfter == null) {
				if (base != null)
					current.setRobotToFiducialTransform(base.copy());
				try {
					commandJoints(applyKinematics(false, current.getCurrentJointSpaceTarget()));
				} catch (Exception failure) {
					throw new IllegalStateException("Cannot commit limb " + limbName, failure);
				}
			}
			builder.addModification(this);
			redo();
			MobileBaseCadManager manager = builder.getCadManager();
			if (elbow != null) {
				ArrayList<CSG> limbCad = manager.generateCad(getCaDoodleFile().getCsgDBinstance(), getLimb());
				for (CSG c : incoming) {
					if (c.getLimbName().filter(limbName::equals).isPresent()
							&& c.getMobileBaseName().filter(builderName::equals).isPresent())
						back.remove(c);
				}
				int outputIndex = 1;
				for (CSG c : limbCad) {
					c.setName(getOrderedName());
					c.setUserDefinedNameIfMissing("Limb part " + outputIndex++);
					c.setLimbName(limbName);
					c.setMobileBaseName(getBuilderName());
					c.setNoScale(true);
					c.setIsMotionLock(true);
					back.add(c);
				}
			}
			manager.render();
		} else {
			throw new RuntimeException("Failed to find limb: " + limbName + " or builder: " + builderName);
		}
		return CalibrationStandRefresh.afterModification(getCaDoodleFile(), this, back);
	}

	private void resolveTarget(List<CSG> incoming) {
		if (limbName == null)
			recoverTargetFromHistory();
		if (limbName == null)
			limbName = getLimbName(getNames(), incoming);
		if (builderName != null || limbName == null)
			return;

		// Legacy operations retain a limb ID even when their selected CAD outputs disappear
		List<String> owners = new ArrayList<>();
		for (Map.Entry<String, MobileBaseBuilder> entry : getRobots().entrySet())
			if (entry.getValue().getMobileBase().getLimbByName(limbName) != null)
				owners.add(entry.getKey());
		if (owners.size() == 1) {
			setBuilderName(owners.get(0));
		} else if (owners.size() > 1) {
			Set<String> selectedOwners = new LinkedHashSet<>();
			for (CSG part : incoming)
				if (names != null && names.contains(part.getName())
						&& part.getLimbName().filter(limbName::equals).isPresent())
					part.getMobileBaseName().filter(owners::contains).ifPresent(selectedOwners::add);
			if (selectedOwners.size() == 1)
				setBuilderName(selectedOwners.iterator().next());
			else
				throw new IllegalStateException("Ambiguous builder for limb: " + limbName + "; owners: " + owners);
		}
	}

	private void recoverTargetFromHistory() {
		if (names == null || names.isEmpty())
			return;
		List<CaDoodleOperation> history = getCaDoodleFile().getOperations();
		int currentIndex = history.indexOf(this);
		Map<String, String> targets = new LinkedHashMap<>();
		for (int i = 0; i < currentIndex; i++) {
			CaDoodleOperation operation = history.get(i);
			if (!(operation instanceof AddRobotLimb) && !(operation instanceof ModifyLimb))
				continue;
			AbstractAddFrom producer = (AbstractAddFrom) operation;
			if (names.stream().noneMatch(selected -> isOutputOf(producer.getName(), selected)))
				continue;
			String targetLimb = operation instanceof AddRobotLimb
					? producer.getName()
					: ((ModifyLimb) operation).limbName;
			String targetBuilder = operation instanceof AddRobotLimb
					? ((AddRobotLimb) operation).getBuilderName()
					: ((ModifyLimb) operation).getBuilderName();
			if (targetLimb == null || targetBuilder == null
					|| (builderName != null && !builderName.equals(targetBuilder)))
				continue;
			if (targets.containsKey(targetLimb) && !targets.get(targetLimb).equals(targetBuilder))
				throw new IllegalStateException(
						"Ambiguous limb target in operation history for selected parts: " + names);
			targets.put(targetLimb, targetBuilder);
		}
		if (targets.size() > 1)
			throw new IllegalStateException("Ambiguous limb target in operation history for selected parts: " + names);
		if (targets.size() == 1) {
			Map.Entry<String, String> target = targets.entrySet().iterator().next();
			limbName = target.getKey();
			setBuilderName(target.getValue());
		}
	}

	private static boolean isOutputOf(String operationName, String selected) {
		if (operationName.equals(selected))
			return true;
		String prefix = operationName + "_";
		if (selected == null || !selected.startsWith(prefix))
			return false;
		String suffix = selected.substring(prefix.length());
		try {
			// Exact AbstractAddFrom.getOrderedName format; historical outputs may no longer exist
			int index = Integer.parseInt(suffix);
			return index > 0 && Integer.toString(index).equals(suffix);
		} catch (NumberFormatException invalidSuffix) {
			return false;
		}
	}

	@Override
	public File getFile() throws NoSuchFileException {
		throw new NoSuchFileException("");
	}

	/**
	 * @return the base
	 */
	public TransformNR getBase() {
		return !isUndo() ? base : basePrevious;
	}

	/**
	 * @param base the base to set
	 */
	public ModifyLimb setBase(TransformNR base) {
		this.base = base;
		return this;
	}

	/**
	 * @return the tip
	 */
	public double[] getTip() {
		if (isUndo())
			return isLegacy()
					? jointHomeValuesPrevious
					: initialJoints == null ? new double[newLimb.getNumberOfLinks()] : initialJoints.clone();
		if (!isLegacy() && dhAfter != null)
			return new double[newLimb.getNumberOfLinks()];
		if (tip != null) {
			try {
				double[] target = newLimb.inverseKinematics(newLimb.inverseOffset(tip));
				if (isLegacy())
					jointHomeValues = target;
				return target;
			} catch (Exception failure) {
				throw new IllegalStateException("Cannot resolve tip for limb " + limbName, failure);
			}
		}
		return isLegacy() ? jointHomeValues : newLimb.getCurrentJointSpaceTarget().clone();
	}

	public TransformNR getTipTF() {
		if (isUndo() && tipPrevious != null)
			return tipPrevious.copy();
		if (!isUndo() && tip != null)
			return tip.copy();
		return newLimb.forwardOffset(newLimb.forwardKinematics(getTip()));
	}

	/** Stores a task-space target without changing DH geometry during a drag. */
	public ModifyLimb setTip(TransformNR tip) {
		this.tip = tip.copy();
		jointHomeValues = null;
		return this;
	}

	/**
	 * @return the elbow
	 */
	public TransformNR getElbow() {
		return !isUndo() ? elbow : elbowPrevious;
	}

	/**
	 * @param elbow the elbow to set
	 */
	public ModifyLimb setElbow(TransformNR elbow) {
		this.elbow = elbow;
		return this;
	}

	public ModifyLimb setNames(List<String> names) {
		this.names = names;
		return this;
	}

	/**
	 * @return the newLimb
	 */
	public DHParameterKinematics getLimb() {
		return newLimb;
	}

	/**
	 * @param newLimb the newLimb to set
	 */
	public ModifyLimb setLimb(DHParameterKinematics newLimb) {
		return setLimb(newLimb, newLimb.getCurrentJointSpaceTarget());
	}

	ModifyLimb setLimb(DHParameterKinematics newLimb, double[] previousJoints) {
		boolean legacy = isLegacy();
		this.newLimb = newLimb;
		if (limbName == null)
			limbName = newLimb.getScriptingName();
		if (basePrevious == null)
			basePrevious = newLimb.getRobotToFiducialTransform().copy();
		if (legacy) {
			if (jointHomeValuesPrevious == null)
				jointHomeValuesPrevious = previousJoints.clone();
		} else if (dhBefore == null) {
			captureBefore(newLimb, previousJoints);
		}
		return this;
	}

	private void captureBefore(DHParameterKinematics limb, double[] joints) {
		dhStartingGeometry = LimbDhSnapshot.capture(limb, new double[joints.length]);
		dhBefore = LimbDhSnapshot.capture(limb, joints);
		initialJoints = joints.clone();
		tipPrevious = limb.getCurrentTaskSpaceTransform().copy();
	}

	@Override
	public void undo() {
		Log.debug("Undo " + name);
		MobileBaseBuilder builder = getRobots().get(getBuilderName());
		checkLimb(builder);
		// roll the set point back to where it was before this modification,
		// then rebuild so the kinematics reflect the pre-modification state
		setUndo(true);
		// com.neuronrobotics.sdk.common.Log.debug("Undo ModifyLimb");
		try {
			builder.build(getDb());
		} catch (Exception e) {
			// TODO Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		}
	}

	@Override
	public void redo() {
		Log.debug("Redo " + name);
		MobileBaseBuilder builder = getRobots().get(getBuilderName());
		checkLimb(builder);
		// reapply the modification by rebuilding with the undo flag cleared
		setUndo(false);
		// com.neuronrobotics.sdk.common.Log.debug("Redo ModifyLimb");
		try {
			builder.build(getDb());
		} catch (Exception e) {
			// TODO Auto-generated catch block
			com.neuronrobotics.sdk.common.Log.error(e);
		}
	}

	// The limb kinematics are re-created when the AddRobotLimb operation is
	// redone, so a stale reference must be refreshed by scripting name
	private void checkLimb(MobileBaseBuilder builder) {
		if (builder == null || limbName == null)
			return;
		DHParameterKinematics current = builder.getMobileBase().getLimbByName(limbName);
		if (current == null || current == getLimb())
			return;
		setLimb(current);
	}

	/**
	 * @return the undo
	 */
	public boolean isUndo() {
		return undo;
	}

	/**
	 * @param undo the undo to set
	 */
	public void setUndo(boolean undo) {
		this.undo = undo;
	}

	public List<String> getNames() {
		return names;
	}

	void rebaseRootDefinition(TransformNR compensation) {
		if (base != null)
			base = compensation.times(base);
		if (basePrevious != null)
			basePrevious = compensation.times(basePrevious);
	}

}
