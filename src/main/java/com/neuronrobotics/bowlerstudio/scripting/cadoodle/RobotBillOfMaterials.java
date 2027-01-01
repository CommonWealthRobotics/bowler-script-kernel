package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import com.neuronrobotics.bowlerstudio.vitamins.VitaminBomManager;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;

final class RobotBillOfMaterials {
	private RobotBillOfMaterials() {
	}

	static void collect(VitaminBomManager bom, List<MobileBase> bases) {
		Set<MobileBase> visited = Collections.newSetFromMap(new IdentityHashMap<MobileBase, Boolean>());
		for (int i = 0; i < bases.size(); i++) {
			collectBase(bom, bases.get(i), "robot/" + i, visited);
		}
	}

	private static void collectBase(VitaminBomManager bom, MobileBase base, String path, Set<MobileBase> visited) {
		if (!visited.add(base))
			return;
		collectVitamins(bom, base.getVitamins(), path + "/body");
		List<DHParameterKinematics> chains = base.getAllDHChains();
		for (int chainIndex = 0; chainIndex < chains.size(); chainIndex++) {
			DHParameterKinematics chain = chains.get(chainIndex);
			for (int link = 0; link < chain.getNumberOfLinks(); link++) {
				String linkPath = path + "/chain/" + chainIndex + "/link/" + link;
				collectVitamins(bom, chain.getVitamins(link), linkPath);
				MobileBase follower = chain.getFollowerMobileBase(link);
				if (follower != null)
					collectBase(bom, follower, linkPath + "/follower", visited);
			}
		}
	}

	private static void collectVitamins(VitaminBomManager bom, List<VitaminLocation> vitamins, String path) {
		for (int i = 0; i < vitamins.size(); i++) {
			VitaminLocation source = vitamins.get(i);
			String name = path + "/vitamin/" + i + "/" + source.getName();
			// BOM names are global; keep robot placements distinct from ordinary shapes.
			while (bom.getByName(name) != null)
				name = "robot/" + name;
			VitaminLocation copy = new VitaminLocation(source.isScript(), name, source.getType(), source.getSize(),
					source.getLocation().copy());
			copy.setFrame(source.getFrame());
			bom.addVitamin(copy, false);
		}
	}
}
