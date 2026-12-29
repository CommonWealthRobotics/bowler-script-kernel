package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonParser;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Transform;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import eu.mihosoft.vrl.v3d.parametrics.LengthParameter;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.paint.Color;
import javafx.scene.transform.Affine;

public class PrintedPartPhysicalMetadataTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Test
	public void clearsOnlyInheritedOverridesAndLeavesHardwareAndCadPropertiesIntact() throws Exception {
		CSGDatabaseInstance database = new CSGDatabaseInstance(
				temporary.getRoot().toPath().resolve("csg.json").toFile());
		CSG hardware = hardware();
		hardware.setParameter(database,
				new LengthParameter(database, "servo-clearance", 0.5, new ArrayList<Double>(Arrays.asList(2.0, 0.0))));
		for (String flag : Arrays.asList("servo-lid", "servo-screw-support")) {
			CSG printed = new Cube(10).toCSG();
			printed.syncProperties(database, hardware);
			printed.setMaterialType("FDM").setMaterial("PLA").setMaterialInfillPercent(20);
			printed.setColor(Color.RED).setIsHole(false).setManipulator(new Affine());
			printed.getStorage().set(flag, true);
			printed.getStorage().set("servo-vitamin-owner", "servo-one");
			Set<String> retained = new HashSet<String>(printed.getStorage().getKeys());
			retained.removeAll(Arrays.asList("massKg", "massCentroid", "materialDensity"));
			Affine frame = (Affine) printed.getManipulator();
			PrintedPartPhysicalMetadata.clearInheritedMass(printed);
			PrintedPartPhysicalMetadata.clearInheritedMass(printed);
			assertEquals(retained, printed.getStorage().getKeys());
			assertFalse(printed.hasMassSet());
			assertFalse(printed.getStorage().contains("massCentroid"));
			assertFalse(printed.getMateriaDensity().isPresent());
			assertEquals(hardware.getParameters(database), printed.getParameters(database));
			assertEquals(Color.RED, printed.getColor());
			assertSame(frame, printed.getManipulator());
			assertEquals(Boolean.TRUE, printed.getStorage().getValue(flag).get());
			assertEquals("servo-one", printed.getStorage().getValue("servo-vitamin-owner").get());
			assertFalse(printed.isHole());
			assertFalse(printed.getStorage().contains("no-physics"));
			assertEquals("FDM", printed.getMaterialType().get());
			assertEquals("PLA", printed.getMaterial().get());
			assertEquals(20, printed.getMateriaInfillPercent().get(), 0);
		}
		assertEquals(0.0138, hardware.getMassKG(0), 0);
		assertTrue(hardware.getStorage().contains("massCentroid"));
		assertEquals(7.8, hardware.getMateriaDensity().get(), 0);
	}

	@Test
	public void printedMassFollowsGeometryMaterialAndInfillRatherThanServoRating() {
		CSGDatabaseInstance database = new CSGDatabaseInstance(
				temporary.getRoot().toPath().resolve("csg.json").toFile());
		MaterialMassCalculator calculator = new MaterialMassCalculator(new JsonParser()
				.parse("{\"FDM\":{\"PLA\":{\"density_g_cm3\":1.24},\"ABS\":{\"density_g_cm3\":1.04},"
						+ "\"20\":{\"effective_density_multiplier\":0.35},\"100\":{\"effective_density_multiplier\":1}}}")
				.getAsJsonObject());
		CSG hardware = hardware();
		for (double side : new double[]{10, 20}) {
			CSG printed = new Cube(side).toCSG().movex(30);
			printed.syncProperties(database, hardware);
			assertEquals(0.0138, calculator.massKg(printed), 0);
			PrintedPartPhysicalMetadata.clearInheritedMass(printed);
			double volumeCm3 = side * side * side / 1000;
			assertEquals(volumeCm3 * 1.24 * 0.35 / 1000, calculator.massKg(printed), 1e-12);
			assertEquals(30, printed.getCenterOfMass().getX(), 1e-9);
			printed.setMaterialInfillPercent(100);
			assertEquals(volumeCm3 * 1.24 / 1000, calculator.massKg(printed), 1e-12);
			printed.setMaterial("ABS");
			assertEquals(volumeCm3 * 1.04 / 1000, calculator.massKg(printed), 1e-12);
		}
		assertEquals(0.0138, calculator.massKg(hardware), 0);
	}

	private static CSG hardware() {
		CSG hardware = new Cube(10).toCSG().setMassKG(0.0138).setMaterialDensity(7.8);
		hardware.getStorage().set("massCentroid", new Transform().movex(2));
		return hardware;
	}
}
