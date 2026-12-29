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
import com.neuronrobotics.sdk.common.TickToc;

import eu.mihosoft.vrl.v3d.CSG;

public class ModifyLimb extends AbstractAddFrom implements ICadoodleOperationUndo {
	@Expose(serialize = true, deserialize = true)
	String limbName;
	@Expose(serialize = true, deserialize = true)
	private TransformNR base = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR tip = null;
	@Expose(serialize = true, deserialize = true)
	private double[] jointHomeValues = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR elbow = null;

	boolean undo = false;

	@Expose(serialize = true, deserialize = true)
	private TransformNR basePrevious = null;

	@Expose(serialize = true, deserialize = true)
	private double[] jointHomeValuesPrevious = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR elbowPrevious = null;
	@Expose(serialize = true, deserialize = true)
	private List<String> names;

	@Expose(serialize = true, deserialize = true)
	private String builderName;
	private DHParameterKinematics newLimb;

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
			if (getLimb() != current)
				setLimb(current);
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
		return back;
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
		if (tip != null) {
			if (jointHomeValues == null) {
				TransformNR inverseOffset = newLimb.inverseOffset(tip);
				TickToc.tic("inverseOffset");
				try {
					jointHomeValues = newLimb.inverseKinematics(inverseOffset);
					tip = null;
				} catch (Exception e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
			}
		}
		return isUndo() ? jointHomeValuesPrevious : jointHomeValues;
	}

	double[] getTipForReplay(double[] previousJoints) throws Exception {
		if (isUndo())
			return jointHomeValuesPrevious;
		if (tip != null && jointHomeValues == null) {
			TransformNR localTip = newLimb.inverseOffset(tip);
			jointHomeValues = newLimb.getDhChain().inverseKinematics(localTip, previousJoints.clone());
			tip = null;
		}
		return jointHomeValues;
	}

	public TransformNR getTipTF() {
		double[] vector = getTip();
		TransformNR fwd = newLimb.forwardKinematics(vector);
		return newLimb.forwardOffset(fwd);
	}

	/**
	 * @param tip the tip to set
	 */
	public ModifyLimb setTip(TransformNR tip) {
		this.tip = tip;
		jointHomeValues = null;
		getTip();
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
		this.newLimb = newLimb;
		if (limbName == null)
			limbName = newLimb.getScriptingName();
		if (basePrevious == null)
			basePrevious = newLimb.getRobotToFiducialTransform().copy();
		if (jointHomeValuesPrevious == null)
			jointHomeValuesPrevious = newLimb.getCurrentJointSpaceTarget();
		return this;
	}

	ModifyLimb setLimb(DHParameterKinematics newLimb, double[] previousJoints) {
		if (jointHomeValuesPrevious == null)
			jointHomeValuesPrevious = previousJoints.clone();
		return setLimb(newLimb);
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
