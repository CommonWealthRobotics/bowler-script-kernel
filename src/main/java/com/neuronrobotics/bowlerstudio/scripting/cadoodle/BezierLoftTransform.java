package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Transform;

/** Affine mapping from generated Bezier loft coordinates to the current geometry. */
public final class BezierLoftTransform {
	private static final String KEY = "CaDoodle_BezierLoft_Transform";

	private BezierLoftTransform() {
	}

	public static void initialize(CSG csg) {
		csg.getStorage().set(KEY, new Transform());
	}

	public static Transform get(CSG csg) {
		return csg.getStorage().<Transform>getValue(KEY).map(value -> new Transform().apply(value))
				.orElseGet(Transform::new);
	}

	public static void accumulate(CSG incoming, CSG result, Transform applied) {
		if (incoming.getStorage().contains(KEY))
			result.getStorage().set(KEY, new Transform().apply(applied).apply(get(incoming)));
	}
}
