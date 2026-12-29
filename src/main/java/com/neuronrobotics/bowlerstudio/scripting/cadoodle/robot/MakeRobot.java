package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.io.File;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.AbstractAddFrom;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import eu.mihosoft.vrl.v3d.CSG;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;

public class MakeRobot extends AbstractAddFrom {
	@Expose(serialize = true, deserialize = true)
	private List<String> assignedAsBase = new ArrayList<String>();
	@Expose(serialize = true, deserialize = true)
	private TransformNR initialPose;
	@Expose
	private TransformNR initialRootFrame;
	// Builder is runtime state;
	MobileBaseBuilder builder;

	@Override
	public String getType() {
		return "MakeRobot";
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		ArrayList<CSG> result = new ArrayList<CSG>(incoming);
		try {
			MobileBase base = getBuilder().build(getDb());
			if (initialPose == null)
				initialPose = base.getFiducialToGlobalTransform().copy();
			if (initialRootFrame == null)
				initialRootFrame = recoverInitialRootFrame(base);
			RobotBodyTransforms.setRootFrame(base, initialRootFrame);
			RobotBodyTransforms.setPose(base, initialPose);
			CaDoodleFile.applyToAllConstituantElements(false, assignedAsBase, result, (c, depth) -> {
				ArrayList<CSG> attached = new ArrayList<CSG>();
				attached.add(RobotBodyTransforms.attach(getCaDoodleFile(), c, getName(), base));
				return attached;
			}, 1);
		} catch (Exception e) {
			com.neuronrobotics.sdk.common.Log.error(e);
		}
		return result;
	}


	private TransformNR recoverInitialRootFrame(MobileBase base) {
		// Legacy projects may have already saved the relocated root to builder XML;
		for (CaDoodleOperation operation : getCaDoodleFile().getOperations()) {
			if (operation instanceof SetRobotFiducial) {
				SetRobotFiducial fiducial = (SetRobotFiducial) operation;
				if (getName().equals(fiducial.getRobotName()))
					return fiducial.rootBeforeSnapshot().orElseGet(() -> base.getRobotToFiducialTransform().copy());
			}
		}
		return base.getRobotToFiducialTransform().copy();
	}

	@Override
	public List<String> getNamesAddedInThisOperation() {
		return new ArrayList<String>();
	}

	@Override
	public File getFile() throws NoSuchFileException {
		try {
			return getBuilder().getFile();
		} catch (Exception e) {
			throw new NoSuchFileException(getName());
		}
	}

	public List<String> getNames() {
		return assignedAsBase;
	}

	public void setNames(List<String> assignedAsBase) {
		if (assignedAsBase.size() == 0)
			throw new RuntimeException("Can not create a robot without specifying a base");
		this.assignedAsBase = assignedAsBase;
	}

	/**
	 * @return the builder
	 */
	public MobileBaseBuilder getBuilder() {
		if (builder == null) {
			String strValue = getCaDoodleFile().getSelf().getAbsolutePath();
			File parentFile = new File(strValue).getParentFile();
			String source = parentFile.getAbsolutePath();
			builder = new MobileBaseBuilder(getDb(), source, getName() + "-mobilbase.xml");
		}
		return builder;
	}

}
