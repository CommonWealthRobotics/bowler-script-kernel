package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import javax.vecmath.Matrix4d;

import com.google.gson.annotations.Expose;
import com.neuronrobotics.bowlerstudio.creature.RobotKinematicFrames;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.MissingManipulatorException;
import eu.mihosoft.vrl.v3d.PropertyStorage;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.scene.transform.Affine;

/** Object names map to locations in a robot's kinematic tree, never to saved render poses. */
public final class FrozenRobotFrames {
	@Expose
	private Integer version;
	@Expose
	private Map<String, Frame> bindings;

	private enum Kind {
		WORLD, BASE, LIMB_ROOT, LINK
	}

	private static final class Follower {
		@Expose
		String limb;
		@Expose
		Integer link;
	}

	private static final class Frame {
		@Expose
		Kind kind;
		@Expose
		String robot;
		@Expose
		List<Follower> followers;
		@Expose
		String limb;
		@Expose
		Integer link;
	}

	private static final class Binding {
		final CSG object;
		final Optional<Supplier<Object>> frame;
		Binding(CSG object, Optional<Supplier<Object>> frame) {
			this.object = object;
			this.frame = frame;
		}
	}

	public static FrozenRobotFrames capture(Map<String, MobileBase> robots, List<CSG> objects) {
		IdentityHashMap<Affine, Frame> frames = new IdentityHashMap<>();
		for (Map.Entry<String, MobileBase> robot : robots.entrySet())
			index(robot.getKey(), robot.getValue(), new ArrayList<>(), frames, new IdentityHashMap<>());
		FrozenRobotFrames snapshot = new FrozenRobotFrames();
		snapshot.version = 1;
		snapshot.bindings = new LinkedHashMap<>();
		for (CSG object : objects) {
			require(object != null && object.getName() != null, "missing object name");
			require(!snapshot.bindings.containsKey(object.getName()),
					"duplicate cached object name: " + object.getName());
			Frame frame = object.hasManipulator() ? frames.get(manipulator(object)) : null;
			if (frame == null) {
				require(!object.hasManipulator() || !object.getMobileBaseName().isPresent(),
						"robot object refers to an unknown kinematic frame: " + object.getName());
				frame = new Frame();
				frame.kind = Kind.WORLD;
			}
			snapshot.bindings.put(object.getName(), frame);
		}
		return snapshot;
	}

	private static void index(String robot, MobileBase base, List<Follower> path, IdentityHashMap<Affine, Frame> frames,
			IdentityHashMap<MobileBase, Boolean> active) {
		require(robot != null && base != null && active.put(base, Boolean.TRUE) == null,
				"invalid or cyclic robot tree");
		add(frames, base.getRootListener(), reference(Kind.BASE, robot, path, null, null));
		Map<String, Boolean> names = new HashMap<>();
		for (DHParameterKinematics limb : base.getAllDHChains()) {
			String name = limb.getScriptingName();
			require(name != null && names.put(name, Boolean.TRUE) == null, "duplicate or unnamed limb");
			add(frames, limb.getRootListener(), reference(Kind.LIMB_ROOT, robot, path, name, null));
			for (int i = 0; i < limb.getNumberOfLinks(); i++) {
				Frame frame = reference(Kind.LINK, robot, path, name, i);
				add(frames, limb.getAbstractLink(i).getGlobalPositionListener(), frame);
				add(frames, limb.getDhLink(i).getListener(), frame);
				MobileBase follower = limb.getSlaveMobileBase(i);
				if (follower != null) {
					Follower step = new Follower();
					step.limb = name;
					step.link = i;
					List<Follower> nested = new ArrayList<>(path);
					nested.add(step);
					index(robot, follower, nested, frames, active);
				}
			}
		}
		active.remove(base);
	}

	private static Frame reference(Kind kind, String robot, List<Follower> followers, String limb, Integer link) {
		Frame frame = new Frame();
		frame.kind = kind;
		frame.robot = robot;
		frame.followers = new ArrayList<>(followers);
		frame.limb = limb;
		frame.link = link;
		return frame;
	}

	private static void add(IdentityHashMap<Affine, Frame> frames, Object listener, Frame frame) {
		if (listener instanceof Affine && !frames.containsKey(listener))
			frames.put((Affine) listener, frame);
	}

	/** Non-kinematic transforms belong in the frozen geometry, not the robot mapping JSON. */
	List<CSG> frozenGeometry(List<CSG> objects, CSGDatabaseInstance database) {
		List<CSG> result = new ArrayList<>();
		for (CSG object : objects) {
			Frame frame = bindings.get(object.getName());
			require(frame != null, "object is absent from the mapping");
			if (frame.kind == Kind.WORLD && object.hasManipulator()) {
				Affine affine = manipulator(object);
				Matrix4d matrix;
				synchronized (affine) {
					matrix = new Matrix4d(affine.getMxx(), affine.getMxy(), affine.getMxz(), affine.getTx(),
							affine.getMyx(), affine.getMyy(), affine.getMyz(), affine.getTy(), affine.getMzx(),
							affine.getMzy(), affine.getMzz(), affine.getTz(), 0, 0, 0, 1);
				}
				CSG copy = object.transformed(new Transform(matrix)).setStorage(new PropertyStorage())
						.syncProperties(database, object).setName(object.getName())
						.setRegenerate(object.getRegenerate());
				copy.clearManipulator();
				if (object.hasManufacturing())
					copy.setManufacturing(object.getManufacturing());
				result.add(copy);
			} else {
				result.add(object);
			}
		}
		return result;
	}

	void retainObjects(List<CSG> objects) {
		Map<String, Frame> retained = new LinkedHashMap<>();
		for (CSG object : objects) {
			Frame frame = bindings.get(object.getName());
			require(frame != null && !retained.containsKey(object.getName()), "unknown or duplicate refreshed object");
			retained.put(object.getName(), frame);
		}
		bindings = retained;
	}

	/** Resolve references to the live affines constructed by the robot's kinematics; call on FX. */
	public void restore(Map<String, MobileBase> robots, List<CSG> objects) {
		prepare(robots, objects).run();
	}

	Runnable prepare(Map<String, MobileBase> robots, List<CSG> objects) {
		require(Integer.valueOf(1).equals(version) && bindings != null, "missing or unsupported mapping version");
		List<Binding> resolved = new ArrayList<>();
		Map<String, Boolean> names = new HashMap<>();
		for (CSG object : objects) {
			require(object != null && object.getName() != null && names.put(object.getName(), Boolean.TRUE) == null,
					"missing or duplicate object name");
			Frame frame = bindings.get(object.getName());
			require(frame != null && frame.kind != null, "object is absent from the mapping: " + object.getName());
			if (frame.kind == Kind.WORLD) {
				require(frame.robot == null && frame.limb == null && frame.link == null
						&& (frame.followers == null || frame.followers.isEmpty()), "WORLD frame has a robot reference");
				resolved.add(new Binding(object, Optional.empty()));
			} else {
				resolved.add(new Binding(object, Optional.of(resolve(robots, frame))));
			}
		}
		require(names.keySet().equals(bindings.keySet()), "cached objects do not match the frame mapping");
		return () -> {
			for (MobileBase base : robots.values())
				RobotKinematicFrames.initialize(base);
			List<Runnable> changes = new ArrayList<>();
			Map<String, Optional<Affine>> identities = new HashMap<>();
			for (Binding binding : resolved) {
				Optional<Affine> frame = binding.frame.map(supplier -> {
					Object value = supplier.get();
					require(value instanceof Affine, "kinematics did not initialize its render frame");
					return (Affine) value;
				});
				String id = binding.object.getUniqueId();
				require(!identities.containsKey(id) || identities.get(id).equals(frame),
						"conflicting object identities");
				identities.put(id, frame);
				changes.add(() -> {
					if (frame.isPresent())
						binding.object.setManipulator(frame.get());
					else
						binding.object.clearManipulator();
				});
			}
			for (Runnable change : changes)
				change.run();
		};
	}

	private static Supplier<Object> resolve(Map<String, MobileBase> robots, Frame frame) {
		require(frame.robot != null && robots.containsKey(frame.robot) && frame.followers != null,
				"unknown robot frame");
		MobileBase base = robots.get(frame.robot);
		for (Follower follower : frame.followers) {
			require(follower != null, "invalid follower path");
			DHParameterKinematics limb = limb(base, follower.limb);
			checkLink(limb, follower.link);
			base = limb.getSlaveMobileBase(follower.link);
			require(base != null, "missing follower base");
		}
		if (frame.kind == Kind.BASE) {
			require(frame.limb == null && frame.link == null, "invalid base frame");
			return base::getRootListener;
		}
		DHParameterKinematics limb = limb(base, frame.limb);
		if (frame.kind == Kind.LIMB_ROOT) {
			require(frame.link == null, "invalid limb root frame");
			return limb::getRootListener;
		}
		require(frame.kind == Kind.LINK, "invalid kinematic frame kind");
		checkLink(limb, frame.link);
		return limb.getAbstractLink(frame.link)::getGlobalPositionListener;
	}

	private static DHParameterKinematics limb(MobileBase base, String name) {
		require(name != null, "missing limb reference");
		List<DHParameterKinematics> matches = new ArrayList<>();
		for (DHParameterKinematics limb : base.getAllDHChains()) {
			if (name.equals(limb.getScriptingName()))
				matches.add(limb);
		}
		require(matches.size() == 1, "unknown or ambiguous limb: " + name);
		return matches.get(0);
	}

	private static void checkLink(DHParameterKinematics limb, Integer index) {
		require(index != null && index >= 0 && index < limb.getNumberOfLinks(), "invalid link index");
	}

	private static Affine manipulator(CSG object) {
		try {
			return object.getManipulator();
		} catch (MissingManipulatorException failure) {
			throw new IllegalArgumentException("Missing cached object manipulator", failure);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition)
			throw new IllegalArgumentException("Invalid frozen robot mapping: " + message);
	}
}
