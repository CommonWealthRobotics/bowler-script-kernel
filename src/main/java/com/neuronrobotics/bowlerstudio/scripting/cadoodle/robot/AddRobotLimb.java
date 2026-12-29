package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.io.File;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.ControllerFeatures;
import com.neuronrobotics.bowlerstudio.creature.ActuatorIndexAllocator.Assignment;
import com.neuronrobotics.bowlerstudio.creature.LimbOption;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.AbstractAddFrom;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.ICadoodleOperationUndo;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.common.Log;

import eu.mihosoft.vrl.v3d.CSG;

public class AddRobotLimb extends AbstractAddFrom implements ICadoodleOperationUndo {
	@Expose(serialize = true, deserialize = true)
	private String builderName;
	@Expose(serialize = true, deserialize = true)
	private LimbOption limb;
	@Expose(serialize = true, deserialize = true)
	private TransformNR location = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR asAddedBase = null;
	@Expose(serialize = true, deserialize = true)
	private TransformNR localLocation;
	@Expose(serialize = true, deserialize = true)
	private List<String> names;
	@Expose(serialize = true, deserialize = true)
	private ArrayList<Integer> actuatorIndexOrder;
	@Expose(serialize = true, deserialize = true)
	private ArrayList<Assignment> actuatorAssignments = new ArrayList<>();

	private ControllerFeatures unallocatedNeeds;

	public boolean forceLoad = false;
	private DHParameterKinematics kin;
	private ControllerFeatures unallocatedProvides;
	@Override
	public void pruneCleanup() {
		if (getBuilderName() != null) {
			MobileBaseBuilder builder = getRobots().get(getBuilderName());
			builder.removeLimb(this);
		}
	}

	@Override
	public File getFile() throws NoSuchFileException {
		throw new NoSuchFileException("");
	}

	@Override
	public void undo() {
		Log.debug("Undo " + name);
		if (getBuilderName() == null)
			return;
		MobileBaseBuilder builder = getRobots().get(getBuilderName());
		if (builder == null)
			return;
		builder.removeLimb(this);
	}

	@Override
	public void redo() {
		Log.debug("Redo " + name);
		if (getBuilderName() == null)
			return;
		MobileBaseBuilder builder = getRobots().get(getBuilderName());
		if (builder == null)
			return;
		builder.addLimb(this, forceLoad);
		try {
			builder.build(getDb());
		} catch (Exception e) {
			com.neuronrobotics.sdk.common.Log.error(e);
		}
	}

	@Override
	public String getType() {
		return "AddRobotLimb";
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		nameIndex = 0;
		if (builderName == null)
			setBuilderName(getBuilder(names, incoming));
		ArrayList<CSG> back = new ArrayList<CSG>();
		back.addAll(incoming);
		if (getBuilderName() != null) {
			MobileBaseBuilder builder = getRobots().get(getBuilderName());
			if (localLocation == null)
				localLocation = RobotBodyTransforms.worldFromRoot(builder.getMobileBase()).inverse()
						.times(getLocation());
			builder.addLimb(this, forceLoad);
			try {
				builder.build(getDb());
			} catch (Exception e) {
				com.neuronrobotics.sdk.common.Log.error(e);
			}

			DHParameterKinematics newLimb = builder.getMobileBase().getLimbByName(getName());
			if (newLimb == null)
				throw new RuntimeException("Failed to create a limb!");
			MobileBaseCadManager manager = builder.getCadManager();
			ArrayList<CSG> limbCad = manager.generateCad(getDb(), newLimb);
			int outputIndex = 1;
			for (CSG c : limbCad) {
				c.setName(getOrderedName());
				c.setUserDefinedNameIfMissing("Limb part " + outputIndex++);
				c.setLimbName(name);
				c.setMobileBaseName(getBuilderName());
				c.setNoScale(true);
				c.setIsMotionLock(true);
				back.add(c);
			}
			manager.render();
		}
		return back;
	}

	public AddRobotLimb setLimb(LimbOption o) {
		limb = o;
		return this;
	}

	public AddRobotLimb setNames(List<String> names) {
		this.names = names;
		return this;
	}

	public LimbOption getLimbOption() {
		return limb;
	}

	public AddRobotLimb setLocation(TransformNR location) {
		this.location = location.copy();
		localLocation = null;
		return this;
	}

	public TransformNR getLocation() {
		if (location == null)
			location = new TransformNR();
		return localLocation == null ? location : localLocation;
	}

	/**
	 * @return the base this limb was created at, or null before the first
	 *         build
	 */
	public TransformNR getAsAddedBase() {
		return asAddedBase;
	}

	public AddRobotLimb setAsAddedBase(TransformNR asAddedBase) {
		this.asAddedBase = asAddedBase;
		return this;
	}

	public String getBuilderName() {
		return builderName;
	}

	public void setBuilderName(String builderName) {
		this.builderName = builderName;
	}

	public MobileBaseBuilder getMobilBaseBuilder() {
		return getRobots().get(getBuilderName());
	}

	public void setKinematics(DHParameterKinematics kin) {
		this.kin = kin;
	}

	public DHParameterKinematics getKinematics() {
		return kin;
	}

	public ArrayList<Integer> getActuatorIndexOrder() {
		if (actuatorIndexOrder == null)
			actuatorIndexOrder = new ArrayList<Integer>();
		return actuatorIndexOrder;
	}

	public void setActuatorIndexOrder(ArrayList<Integer> actuatorIndexOrder) {
		this.actuatorIndexOrder = actuatorIndexOrder;
	}

	public ArrayList<Assignment> getActuatorAssignments() {
		return actuatorAssignments;
	}

	public void setActuatorAssignments(ArrayList<Assignment> assignments) {
		actuatorAssignments = assignments;
	}

	public ControllerFeatures getUnallocatedNeeds() {
		if (unallocatedNeeds == null)
			unallocatedNeeds = limb.getConsumes().copy();
		return unallocatedNeeds;
	}

	public ControllerFeatures getUnallocatedProvides() {
		if (unallocatedProvides == null)
			unallocatedProvides = new ControllerFeatures();
		return unallocatedProvides;
	}

	void rebaseRootDefinition(TransformNR compensation) {
		if (localLocation != null)
			localLocation = compensation.times(localLocation);
		if (asAddedBase != null)
			asAddedBase = compensation.times(asAddedBase);
	}

}
