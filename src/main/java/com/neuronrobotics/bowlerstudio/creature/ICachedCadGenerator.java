package com.neuronrobotics.bowlerstudio.creature;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;

import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;

import eu.mihosoft.vrl.v3d.CSG;

/**
 * A limb generator that can restore script behavior on cached geometry.
 * Existing IgenerateCad implementations continue to generate normally.
 */
@FunctionalInterface
public interface ICachedCadGenerator extends IgenerateCad {
	/**
	 * An empty map requests normal geometry generation. Otherwise, values are loaded
	 * in original output order, with their manipulators bound to the current robot.
	 * Keys are the individual 3MF files. Restore parameters, manufacturing callbacks
	 * and assembly steps on these objects, then return the finished list.
	 */
	ArrayList<CSG> generateCad(DHParameterKinematics dh, int linkIndex, Map<File, CSG> cachedParts);

	@Override
	default ArrayList<CSG> generateCad(DHParameterKinematics dh, int linkIndex) {
		return generateCad(dh, linkIndex, Collections.emptyMap());
	}
}
