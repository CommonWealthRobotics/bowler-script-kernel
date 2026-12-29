package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import javafx.embed.swing.JFXPanel;
import javafx.application.Platform;


import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import eu.mihosoft.vrl.v3d.parametrics.LengthParameter;
import eu.mihosoft.vrl.v3d.parametrics.Parameter;
import eu.mihosoft.vrl.v3d.parametrics.StringParameter;

public class PhysicsVitaminDatabaseIsolationTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();
	private Path directory;
	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Before
	public void setDirectory() {
		directory = temporary.getRoot().toPath();
	}

	@Test
	public void catalogVitaminLoadingCannotNotifyOrReplaceLiveParameters() throws Exception {
		String type = "physics-isolation-" + UUID.randomUUID();
		Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>> catalogs = catalogs();
		ConcurrentHashMap<String, Object> metadata = new ConcurrentHashMap<>();
		metadata.put("scriptGit", directory.toString());
		metadata.put("scriptFile", "vitamin.groovy");
		ConcurrentHashMap<String, Object> properties = new ConcurrentHashMap<>();
		properties.put("massKg", 0.125);
		properties.put("massCentroidX", 2.0);
		properties.put("massCentroidY", 0.0);
		properties.put("massCentroidZ", 0.0);
		ConcurrentHashMap<String, ConcurrentHashMap<String, Object>> catalog = new ConcurrentHashMap<>();
		catalog.put("meta", metadata);
		catalog.put("fixture", properties);
		catalog.put("other", properties);
		catalogs.put(type, catalog);
		try {
			assertIsolated(new VitaminLocation(false, "servo", type, "fixture", new TransformNR()), false);
		} finally {
			catalogs.remove(type);
		}
	}

	@Test
	public void scriptVitaminUsesUnsavedProjectValuesWithoutChangingTheProject() throws Exception {
		assertIsolated(new VitaminLocation(true, "scripted", directory.toString(), "vitamin.groovy", new TransformNR()),
				false);
	}

	@Test
	public void failedScriptCannotLeaveChangedParametersOrSavedProjectData() throws Exception {
		assertIsolated(new VitaminLocation(true, "broken", directory.toString(), "vitamin.groovy", new TransformNR()),
				true);
	}

	@Test
	public void declaringAnUnchangedLengthParameterDoesNotRegenerateTheDocument() throws Exception {
		CSGDatabaseInstance project = new CSGDatabaseInstance(directory.resolve("project.json").toFile());
		Parameter offset = new LengthParameter(project, "printerOffset", 0.5, new ArrayList<>(Arrays.asList(2.0, 0.0)));
		AtomicInteger changes = new AtomicInteger();
		project.addParameterListener("printerOffset", (name, parameter) -> changes.incrementAndGet());
		Files.write(directory.resolve("unchanged.groovy"),
				("new eu.mihosoft.vrl.v3d.parametrics.LengthParameter(csgdb, 'printerOffset', 0.5d, [2d, 0d])\n"
						+ "return new eu.mihosoft.vrl.v3d.Cube(10).toCSG()\n").getBytes(StandardCharsets.UTF_8));
		MobileBase base = new MobileBase();
		base.addVitamin(
				new VitaminLocation(true, "unchanged", directory.toString(), "unchanged.groovy", new TransformNR()));
		assertEquals(1, KinematicVitaminPlacement.usingDatabase(project).placeBase(base).size());
		assertEquals(0, changes.get());
		assertSame(offset, project.get("printerOffset"));
		assertEquals(0.5, offset.getMM(), 0);
	}

	private void assertIsolated(VitaminLocation vitamin, boolean fail) throws Exception {
		CSGDatabaseInstance project = new CSGDatabaseInstance(directory.resolve("project.json").toFile());
		Parameter offset = new LengthParameter(project, "printerOffset", 0.5, new ArrayList<>(Arrays.asList(2.0, 0.0)));
		Parameter bolt = new LengthParameter(project, "Bolt Length", 12.0, new ArrayList<>(Arrays.asList(100.0, 0.0)));
		Parameter mode = new StringParameter(project, "mode", "selected",
				new ArrayList<>(Arrays.asList("selected", "physics")));
		if (!vitamin.isScript())
			new StringParameter(project, vitamin.getType() + " Default", "other",
					new ArrayList<>(Arrays.asList("fixture", "other")));
		project.saveDatabase();
		byte[] saved = Files.readAllBytes(project.getDbFile().toPath());
		bolt.setMM(17);
		String parameters = project.getDataBaseString();
		AtomicInteger changes = new AtomicInteger();
		for (String key : project.getDatabase().keySet())
			project.addParameterListener(key, (name, parameter) -> changes.incrementAndGet());
		String script = "import eu.mihosoft.vrl.v3d.parametrics.*\n"
				+ "def offset = new LengthParameter(csgdb, 'printerOffset', 0.5d, [2d, 0d])\n"
				+ "def bolt = new LengthParameter(csgdb, 'Bolt Length', 12d, [100d, 0d])\n"
				+ "double width = bolt.getMM()\n" + "offset.setMM(offset.getMM())\n" + "bolt.setMM(42)\n"
				+ "csgdb.get('mode').setStrValue('physics')\n"
				+ "csgdb.get('mode').getOptions().add('private-option')\n"
				+ "new StringParameter(csgdb, 'physics-only', 'created', ['created'])\n" + "csgdb.saveDatabase()\n"
				+ (fail
						? "throw new IllegalStateException('fixture failure')\n"
						: "return new eu.mihosoft.vrl.v3d.Cube(width, 10, 10).toCSG()\n");
		Files.write(directory.resolve("vitamin.groovy"), script.getBytes(StandardCharsets.UTF_8));
		MobileBase base = new MobileBase();
		base.addVitamin(vitamin);
		String configured = vitamin.getXML();
		KinematicVitaminPlacement loader = KinematicVitaminPlacement.usingDatabase(project);
		if (fail) {
			try {
				loader.placeBase(base);
				fail("Broken vitamin scripts must fail the physics build");
			} catch (IllegalArgumentException expected) {
				assertTrue(expected.getMessage().contains(vitamin.getName()));
			}
		} else {
			for (int i = 0; i < 2; i++) {
				CSG part = loader.placeBase(base).get(0);
				assertEquals("Physics must use unsaved project parameter values", 17, part.getTotalX(), 1e-8);
				if (!vitamin.isScript()) {
					assertEquals(0.125, part.getMassKG(0), 1e-12);
					assertEquals(2, KinematicVitaminPlacement.massProperties(part, part, new TransformNR(), 1000)
							.getCenterMillimeters().x, 1e-9);
				}
				assertEquals("Physics must not invoke document regeneration listeners", 0, changes.get());
			}
		}
		assertEquals(0, changes.get());
		assertEquals(parameters, project.getDataBaseString());
		assertArrayEquals(saved, Files.readAllBytes(project.getDbFile().toPath()));
		assertSame(offset, project.get("printerOffset"));
		assertSame(bolt, project.get("Bolt Length"));
		assertSame(mode, project.get("mode"));
		assertEquals(configured, vitamin.getXML());
		assertEquals(Collections.singletonList(vitamin), base.getVitamins());
		project.get("printerOffset").setMM(0.8);
		assertEquals("Document listeners must remain active after physics loading", 1, changes.get());
	}

	@SuppressWarnings("unchecked")
	private static Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>> catalogs()
			throws Exception {
		Field field = Vitamins.class.getDeclaredField("databaseSet");
		field.setAccessible(true);
		return (Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>>) field.get(null);
	}
}
