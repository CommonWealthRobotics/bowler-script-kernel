package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.io.File;
import java.io.FileReader;
import java.util.Objects;
import java.util.Optional;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.neuronrobotics.bowlerstudio.scripting.ScriptingEngine;
import com.neuronrobotics.bowlerstudio.physics.MeshMassProperties;

import eu.mihosoft.vrl.v3d.CSG;

/** Material density and mass calculations for millimeter-based CSG geometry. */
public final class MaterialMassCalculator {
	private final JsonObject materials;

	public MaterialMassCalculator(JsonObject materials) {
		this.materials = Objects.requireNonNull(materials, "materials");
	}

	public static MaterialMassCalculator load() throws Exception {
		File file = ScriptingEngine.fileFromGit("https://github.com/madhephaestus/CaDoodle-Example-Objects.git",
				"materials_density.json");
		try (FileReader reader = new FileReader(file)) {
			return new MaterialMassCalculator(new Gson().fromJson(reader, JsonObject.class));
		}
	}

	/** Stored materialDensity is effective g/cm3; do not apply infill twice. */
	public double densityKgPerCubicMeter(CSG shape) {
		Optional<Double> storedDensity = shape.getMateriaDensity();
		if (storedDensity.isPresent())
			return storedDensity.get() * 1000.0;

		String type = shape.getMaterialType().orElse("FDM");
		String material = shape.getMaterial().orElse("PLA");
		String infill = Integer.toString(shape.getMateriaInfillPercent().orElse(20.0).intValue());
		double density = 1.0;
		if (materials.has(type)) {
			JsonObject section = materials.getAsJsonObject(type);
			if (section.has(material)) {
				JsonObject entry = section.getAsJsonObject(material);
				if (entry.has("density_g_cm3")) {
					density = entry.get("density_g_cm3").getAsDouble();
					if ("FDM".equals(type) && section.has(infill)) {
						JsonObject infillEntry = section.getAsJsonObject(infill);
						if (infillEntry.has("effective_density_multiplier"))
							density *= infillEntry.get("effective_density_multiplier").getAsDouble();
					}
				}
			}
		}
		return density * 1000.0;
	}

	/** Explicit massKg metadata (including vitamin mass) takes precedence over geometry. */
	public double massKg(CSG shape) {
		if (shape.hasMassSet())
			return shape.getMassKG(0.0);
		return MeshMassProperties.of(shape, densityKgPerCubicMeter(shape)).getMassKg();
	}
}
