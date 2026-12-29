package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.File;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Collections;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.common.Log;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotBodyTransforms;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotFiducialGeometry;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.MissingManipulatorException;
import eu.mihosoft.vrl.v3d.PrepForManufacturing;
import eu.mihosoft.vrl.v3d.parametrics.IParametric;
import javafx.scene.paint.Color;
import javafx.scene.transform.Affine;

public class Group extends AbstractAddFrom {
	@Expose(serialize = true, deserialize = true)
	private List<String> names = new ArrayList<String>();
	@Expose(serialize = true, deserialize = true)
	public String groupID = null;
	@Expose(serialize = true, deserialize = true)
	public boolean hull = false;
	@Expose(serialize = true, deserialize = true)
	public boolean intersect = false;

	@Override
	public String getType() {
		return "Group";
	}

	@Override
	public List<CSG> process(List<CSG> incoming) {
		ArrayList<CSG> holes = new ArrayList<CSG>();
		ArrayList<CSG> solids = new ArrayList<CSG>();
		ArrayList<CSG> back = new ArrayList<CSG>();
		ArrayList<CSG> replace = new ArrayList<CSG>();
		back.addAll(incoming);
		String mobileBase = null;
		// Choose ownership before boolean evaluation; member order must not choose the frame.
		for (CSG c : incoming) {
			if (names.contains(c.getName()) && !c.isLock() && !c.isInGroup() && c.getMobileBaseName().isPresent()) {
				mobileBase = c.getMobileBaseName().get();
				break;
			}
		}
		MobileBase bodyBase = null;
		if (mobileBase != null && getRobots().containsKey(mobileBase)) {
			MobileBase candidate = getRobots().get(mobileBase).getMobileBase();
			for (CSG c : incoming)
				if (names.contains(c.getName()) && !c.isLock() && !c.isInGroup()
						&& RobotBodyTransforms.owns(candidate, c))
					bodyBase = candidate;
		}
		boolean noscale = false;
		Affine manip = null;
		boolean nomove = false;
		PrepForManufacturing mfg = null;
		//		if(c.hasManufacturing())
		//			cachedVer.setManufacturing(c.getManufacturing());
		for (CSG csg : incoming) {
			if (csg.isLock())
				continue;

			for (String name : names) {
				if (name.contentEquals(csg.getName())) {
					if (csg.isInGroup()) {
						Log.error(new Exception("Groups can not be made with objects that are within groups"));
						continue;
					}
					Optional<String> mobileBaseName = csg.getMobileBaseName();
					if (mobileBaseName.isPresent()) {
						if (mobileBase == null)
							mobileBase = mobileBaseName.get();
						if (!mobileBase.contentEquals(mobileBaseName.get())) {
							continue;// skip grouping any item that is of a different mobile base;
						}
					}
					if (csg.hasManipulator())
						try {
							manip = csg.getManipulator();
						} catch (MissingManipulatorException e) {
							// TODO Auto-generated catch block
							e.printStackTrace();
						}
					replace.add(csg);
					CSG clone = csg.clone();

					CSG c = clone.syncProperties(getCaDoodleFile().getCsgDBinstance(), csg)
							.setRegenerate(csg.getRegenerate()).setName(name);
					c.addGroupMembership(getGroupID());
					back.add(c);
					if (csg.hasManipulator()) {
						c = c.transformed(
								TransformFactory.nrToCSG(RobotBodyTransforms.worldFromLocal(getCaDoodleFile(), csg)))
								.syncProperties(getCaDoodleFile().getCsgDBinstance(), csg)
								.setRegenerate(csg.getRegenerate()).setName(name);
						c.addGroupMembership(getGroupID());
					}
					if (csg.isHole()) {
						holes.add(c);
					} else
						solids.add(c);

				}
			}
		}
		for (CSG c : replace) {
			back.remove(c);
		}
		// Preserve fixed-size features; cutters cannot immobilize or suppress manufacturing of a solid;
		for (CSG member : replace) {
			noscale |= member.isNoScale();
			if (!solids.isEmpty() && member.isHole())
				continue;
			nomove |= member.isMotionLock();
			if (member.hasManufacturing())
				mfg = member.getManufacturing();
		}
		CSG result = null;
		if (holes.size() > 0 && solids.size() == 0) {
			result = CSG.unionAll(holes);
			if (hull)
				result = result.hull();
			result.setIsHole(true);

		} else {
			CSG holecutter = null;
			if (holes.size() > 0) {
				if (intersect)
					holecutter = intersect(holes);
				else
					holecutter = holes.size() == 1 ? holes.get(0) : CSG.unionAll(holes);
				if (hull)
					holecutter = holecutter.hull();
			}
			if (intersect)
				result = intersect(solids);
			else
				result = solids.size() == 1 ? solids.get(0).clone() : CSG.unionAll(solids);
			Color c = result.getColor();
			if (hull) {
				result = result.hull();
			}
			if (holecutter != null) {
				if (result.getBounds().isBoundsTouching(holecutter.getBounds())) {
					result = result.difference(holecutter);
				}
			}

			result.setIsHole(false);
			result.setColor(c);
		}
		if (bodyBase != null) {
			manip = RobotBodyTransforms.root(bodyBase);
			result.getStorage().delete("LimbName");
		}
		if (manip != null) {
			result = result.transformed(TransformFactory.nrToCSG((bodyBase == null
					? TransformFactory.affineToNr(manip)
					: RobotBodyTransforms.worldFromRoot(bodyBase)).inverse()));
			result.setManipulator(manip);
		}
		if (mfg != null)
			result.setManufacturing(mfg);
		if (mobileBase != null)
			result.setMobileBaseName(mobileBase);
		HashMap<String, IParametric> mapOfparametrics = result
				.getMapOfparametrics(getCaDoodleFile().getCsgDBinstance());
		if (mapOfparametrics != null)
			mapOfparametrics.clear();
		result.getStorage().delete(RobotFiducialGeometry.OWNER_KEY);
		result.addIsGroupResult(getGroupID());
		result.setName(getGroupID());
		result.setUserDefinedName("Group of " + names.size());
		result.setNoScale(noscale);
		result.setIsMotionLock(nomove);
		result.setIsAlwaysShow(false);
		addNameInThisOperation(result.getName());
		back.add(result);
		if (bodyBase != null) {
			final MobileBase owner = bodyBase;
			final String ownerName = mobileBase;
			CaDoodleFile.applyToAllConstituantElements(false, Collections.singletonList(getGroupID()), back,
					(c, depth) -> {
						ArrayList<CSG> attached = new ArrayList<CSG>();
						boolean foreign = c.getMobileBaseName().isPresent()
								&& !ownerName.equals(c.getMobileBaseName().get());
						// Link frames remain articulated; ordinary constituents inherit the body root.
						attached.add(foreign || c.getLimbName().isPresent()
								|| c.isMotionLock() && !RobotBodyTransforms.owns(owner, c)
										? c
										: RobotBodyTransforms.attach(getCaDoodleFile(), c, ownerName, owner));
						return attached;
					}, 1);
		}
		return back;
	}

	public static CSG intersect(ArrayList<CSG> solids) {
		CSG first = solids.get(0);
		for (int i = 1; i < solids.size(); i++) {
			first = first.intersect(solids.get(i));
		}
		return first;
	}


	public Group setNames(List<String> names) {
		this.names = names;
		return this;
	}

	public String getGroupID() {
		if (groupID == null)
			groupID = RandomStringFactory.generateRandomString();
		return groupID;
	}

	public Group setIntersect(boolean intersect) {
		this.intersect = intersect;
		return this;
	}

	public Group setHull(boolean hull) {
		this.hull = hull;
		return this;
	}

	@Override
	public File getFile() throws NoSuchFileException {
		throw new NoSuchFileException(null);
	}
}
