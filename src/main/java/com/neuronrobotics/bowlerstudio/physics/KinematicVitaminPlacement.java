package com.neuronrobotics.bowlerstudio.physics;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.sdk.addons.kinematics.IVitaminHolder;
import com.neuronrobotics.sdk.addons.kinematics.VitaminFrame;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

/** Places kinematic vitamins in the local coordinates of their owning rigid frame. */
public final class KinematicVitaminPlacement {
	private static final String CENTER = "physicsVitaminCenter";
	public interface Loader {
		CSG load(VitaminLocation vitamin) throws Exception;
	}
	private final Loader loader;
	public KinematicVitaminPlacement(Loader loader) {
		this.loader = loader;
	}

	public static KinematicVitaminPlacement usingDatabase(CSGDatabaseInstance database) {
		return new KinematicVitaminPlacement(vitamin -> {
			// Scripts may replace parameters and save their database; isolate values, listeners, and backing file.
			Path snapshot = Files.createTempFile("cadoodle-physics-vitamin-", ".json");
			try {
				Files.write(snapshot, database.getDataBaseString().getBytes(StandardCharsets.UTF_8));
				CSGDatabaseInstance isolated = new CSGDatabaseInstance(snapshot.toFile());
				return MobileBaseCadManager.vitaminMakeCSG(isolated, vitamin);
			} finally {
				Files.deleteIfExists(snapshot);
			}
		});
	}

	public List<CSG> placeBase(IVitaminHolder holder) {
		List<CSG> result = new ArrayList<CSG>();
		for (VitaminLocation vitamin : holder.getVitamins())
			result.add(place(vitamin, new TransformNR()));
		return result;
	}

	public Map<VitaminFrame, List<CSG>> placeLink(IVitaminHolder holder, TransformNR originToTip) {
		Map<VitaminFrame, List<CSG>> result = new EnumMap<VitaminFrame, List<CSG>>(VitaminFrame.class);
		for (VitaminFrame frame : VitaminFrame.values())
			result.put(frame, new ArrayList<CSG>());
		for (VitaminLocation vitamin : holder.getVitamins()) {
			VitaminFrame frame = vitamin.getFrame();
			result.get(frame).add(place(vitamin, frame == VitaminFrame.LinkOrigin ? originToTip : new TransformNR()));
		}
		return result;
	}

	private CSG place(VitaminLocation vitamin, TransformNR offset) {
		try {
			CSG source = loader.load(vitamin);
			Transform transform = TransformFactory.nrToCSG(offset.times(vitamin.getLocation()));
			CSG placed = source.transformed(transform).setName(vitamin.getName());
			source.getMateriaDensity().ifPresent(placed::setMaterialDensity);
			if (source.getStorage().getValue("massCentroid").isPresent()) {
				Transform center = (Transform) source.getStorage().getValue("massCentroid").get();
				placed.getStorage().set(CENTER, new Vector3d(0, 0, 0).transformed(center).transformed(transform));
			}
			return placed;
		} catch (Exception failure) {
			throw new IllegalArgumentException("Cannot load physics vitamin: " + vitamin.getName(), failure);
		}
	}

	public static MeshMassProperties massProperties(CSG source, CSG bodyGeometry, TransformNR sourceToBody,
			double density) {
		MeshMassProperties properties = MeshMassProperties.of(bodyGeometry, density);
		if (source.getStorage().getValue(CENTER).isPresent()) {
			Vector3d center = (Vector3d) source.getStorage().getValue(CENTER).get();
			properties = properties.withCenterMillimeters(center.transformed(TransformFactory.nrToCSG(sourceToBody)));
		}
		return properties;
	}
}
