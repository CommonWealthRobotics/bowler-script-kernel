package com.neuronrobotics.bowlerstudio.creature.cache;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;

import com.neuronrobotics.bowlerstudio.creature.ICachedCadGenerator;
import com.neuronrobotics.bowlerstudio.creature.IgenerateCad;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.common.Log;

import eu.mihosoft.vrl.v3d.CSG;

/** Coordinates geometry caching while leaving executable behavior to the script. */
public final class CachedCadGeneration {
	private final KinematicsCadCache cache;

	public CachedCadGeneration(KinematicsCadCache cache) {
		this.cache = cache;
	}

	public ArrayList<CSG> generate(IgenerateCad generator, File script, DHParameterKinematics limb, int linkIndex,
			MobileBase base) {
		if (!(generator instanceof ICachedCadGenerator))
			return generator.generateCad(limb, linkIndex);
		ICachedCadGenerator cachedGenerator = (ICachedCadGenerator) generator;
		if (script == null || !script.isFile())
			return cachedGenerator.generateCad(limb, linkIndex, Collections.emptyMap());

		KinematicsCadCache.Entry entry;
		try {
			// Capture the input XML before scripts register vitamins or otherwise update it;
			entry = cache.entry(script, limb.getXml(), linkIndex);
		} catch (IOException error) {
			Log.error("Cannot prepare kinematics cache for " + script + ": " + error);
			return cachedGenerator.generateCad(limb, linkIndex, Collections.emptyMap());
		}
		Optional<Map<File, CSG>> loaded = cache.load(entry, limb, base);
		ArrayList<CSG> parts = cachedGenerator.generateCad(limb, linkIndex, loaded.orElseGet(Collections::emptyMap));
		// Empty/error outputs still follow the manager's configuration-display fallback;
		if (!loaded.isPresent() && parts != null && !parts.isEmpty()) {
			try {
				cache.store(entry, limb, base, parts);
			} catch (IOException error) {
				Log.error("Cannot write kinematics cache for " + script + ": " + error);
			}
		}
		return parts;
	}
}
