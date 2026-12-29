package com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.ControllerFeatures;
import com.neuronrobotics.bowlerstudio.creature.ControllerOption;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.AbstractAddFrom;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MoveCenter;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Transform;

public class AddRobotController extends AbstractAddFrom {
	@Expose(serialize = true, deserialize = true)
	private String builderName;
	@Expose(serialize = true, deserialize = true)
	private ControllerOption controller;
	@Expose(serialize = true, deserialize = true)
	private TransformNR location = null;
	@Expose(serialize = true, deserialize = true)
	private List<String> names;
	@Expose(serialize = true, deserialize = true)
	private TransformNR localLocation;
	private ControllerFeatures unallocatedProvides;
	private ControllerFeatures unallocatedNeeds;

	@Override
	public void pruneCleanup() {
		if (builderName != null) {
			MobileBaseBuilder builder = getRobots().get(getBuilderName());
			builder.removeController(this);
		}
	}

	@Override
	public File getFile() throws NoSuchFileException {
		throw new NoSuchFileException("");
	}

	@Override
	public String getType() {
		return "AddRobotController";
	}

	public ArrayList<VitaminLocation> getVitamins(String prefix) {
		return controller.getVitamins(localLocation == null ? getLocation() : localLocation, prefix);
	}

	public AddRobotController setNames(List<String> names) {
		this.names = names;
		return this;
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		nameIndex = 0;
		ArrayList<CSG> back = new ArrayList<CSG>();
		back.addAll(incoming);
		builderName = getBuilder(names, incoming);
		if (builderName != null && localLocation == null)
			localLocation = RobotBodyTransforms.worldFromRoot(getRobots().get(builderName).getMobileBase()).inverse()
					.times(getLocation());
		try {
			controller.runLinkLoader();
		} catch (FileNotFoundException e) {
		}
		for (int i = 0; i < controller.getVitaminNumber(); i++) {
			CSG source = controller.getVitaminCSG(getCaDoodleFile().getCsgDBinstance(), i);
			CSG csg = source.cloneShallow();
			if (source.isUserDefinedName())
				csg.setUserDefinedNameIfMissing(source.getUserDefinedName());
			csg.setUserDefinedNameIfMissing("Controller part " + (i + 1));
			TransformNR offset = (localLocation == null ? getLocation() : localLocation)
					.times(controller.getVitaminPose(i));
			Transform nrToCSG = TransformFactory.nrToCSG(offset);
			String orderedName = getOrderedName();
			csg.setIsHole(true);
			csg.setNoScale(true);
			csg.setIsAlwaysShow(true);
			if (getBuilderName() != null) {
				csg.setMobileBaseName(getBuilderName());
			}
			CSG tmp = csg.transformed(nrToCSG).syncProperties(getCaDoodleFile().getCsgDBinstance(), csg)
					.setRegenerate(csg.getRegenerate()).setName(orderedName);
			if (builderName != null)
				tmp.setManipulator(RobotBodyTransforms.root(getRobots().get(builderName).getMobileBase()));
			back.add(tmp);
			MoveCenter.set(getName(), tmp, nrToCSG);
		}
		if (builderName != null) {
			MobileBaseBuilder builder = getRobots().get(getBuilderName());
			builder.addController(this);
		}
		return back;
	}

	public ControllerOption getController() {
		return controller;
	}

	public AddRobotController setController(ControllerOption controller) {
		this.controller = controller;
		return this;
	}

	public TransformNR getLocation() {
		if (location == null)
			location = new TransformNR();
		return location;
	}

	public AddRobotController setLocation(TransformNR location) {
		this.location = location;
		return this;
	}

	public String getBuilderName() {
		return builderName;
	}

	public ControllerFeatures getUnallocatedNeeds() {
		if (unallocatedNeeds == null)
			unallocatedNeeds = controller.getConsumes().copy();
		return unallocatedNeeds;
	}

	public ControllerFeatures getUnallocatedProvides() {
		if (unallocatedProvides == null)
			unallocatedProvides = new ControllerFeatures();
		return unallocatedProvides;
	}

	public int getNextIndex(AddRobotLimb limbOperation) throws RobotResourceUnavailible {
		ControllerFeatures unallocated = limbOperation.getUnallocatedNeeds();
		ControllerFeatures provides = getUnallocatedProvides();


		return ControllerFeatures.getNextIndex(unallocated, provides, controller.getProvides());
	}

	void rebaseRootDefinition(TransformNR compensation) {
		if (localLocation != null)
			localLocation = compensation.times(localLocation);
	}

}
