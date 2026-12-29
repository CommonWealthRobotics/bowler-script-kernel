package com.neuronrobotics.bowlerstudio.creature;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import com.neuronrobotics.bowlerstudio.physics.MuJoCoPhysicsManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import eu.mihosoft.vrl.v3d.parametrics.LengthParameter;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.transform.Affine;

public class MobileBaseCadManagerDisplayTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	public static CSG sharedVitamin;

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Test
	public void configurationWrapperMarksEveryBodyAndLinkPartOnEveryCall() {
		MobileBase base = mock(MobileBase.class);
		DHParameterKinematics chain = mock(DHParameterKinematics.class);
		ArrayList<CSG> body = parts();
		ArrayList<CSG> link = parts();
		ICadGenerator generator = mock(ICadGenerator.class);
		when(generator.generateBody(base)).thenReturn(body);
		when(generator.generateCad(chain, 3)).thenReturn(link);
		ICadGenerator display = MobileBaseCadManager.displayOnlyGenerator(generator);
		assertSame(body, display.generateBody(base));
		assertSame(link, display.generateCad(chain, 3));
		assertMarked(body);
		assertMarked(link);
		body.get(0).getStorage().delete("no-physics");
		link.get(1).getStorage().set("no-physics", false);
		assertMarked(display.generateBody(base));
		assertMarked(display.generateCad(chain, 3));
		verify(generator, times(2)).generateBody(base);
		verify(generator, times(2)).generateCad(chain, 3);
	}

	@Test
	public void configurationWrapperAcceptsNullEmptyAndNullPartOutputs() {
		ICadGenerator generator = mock(ICadGenerator.class);
		when(generator.generateBody(null)).thenReturn(null);
		when(generator.generateCad(null, 0)).thenReturn(null);
		ICadGenerator display = MobileBaseCadManager.displayOnlyGenerator(generator);
		assertNull(display.generateBody(null));
		assertNull(display.generateCad(null, 0));
		ArrayList<CSG> empty = new ArrayList<>();
		when(generator.generateBody(null)).thenReturn(empty);
		when(generator.generateCad(null, 0)).thenReturn(empty);
		assertSame(empty, display.generateBody(null));
		assertSame(empty, display.generateCad(null, 0));
		ArrayList<CSG> nullable = parts();
		nullable.add(null);
		when(generator.generateBody(null)).thenReturn(nullable);
		when(generator.generateCad(null, 0)).thenReturn(nullable);
		assertMarked(display.generateBody(null));
		assertMarked(display.generateCad(null, 0));
	}

	@Test
	public void cachedConfigurationGeneratorTagsOutsideConfigurationMode() throws Exception {
		CSGDatabaseInstance db = database();
		MobileBaseCadManager manager = manager(db);
		ICadGenerator generator = mock(ICadGenerator.class);
		when(generator.generateBody(null)).thenReturn(parts());
		when(generator.generateCad(null, 1)).thenReturn(parts());
		Field cache = field(MobileBaseCadManager.class, "cadEngineConfiguration");
		Object previous = cache.get(null);
		try {
			cache.set(null, null);
			String[] script = cacheGenerator(manager, generator);
			field(MobileBaseCadManager.class, "configDisplayData").set(manager, script);
			Method getter = MobileBaseCadManager.class.getDeclaredMethod("getConfigurationDisplay",
					CSGDatabaseInstance.class);
			getter.setAccessible(true);
			assertFalse(manager.isConfigMode());
			ICadGenerator fallback = (ICadGenerator) getter.invoke(manager, db);
			assertMarked(fallback.generateBody(null));
			assertMarked(fallback.generateCad(null, 1));
			assertSame(fallback, getter.invoke(manager, db));
			field(MobileBaseCadManager.class, "configMode").set(manager, true);
			Method bodyGetter = MobileBaseCadManager.class.getDeclaredMethod("getIgenerateBody",
					CSGDatabaseInstance.class, MobileBase.class);
			Method linkGetter = MobileBaseCadManager.class.getDeclaredMethod("getIgenerateCad",
					CSGDatabaseInstance.class, DHParameterKinematics.class);
			bodyGetter.setAccessible(true);
			linkGetter.setAccessible(true);
			assertSame(fallback, bodyGetter.invoke(manager, db, null));
			assertSame(fallback, linkGetter.invoke(manager, db, null));
		} finally {
			cache.set(null, previous);
		}
	}

	@Test
	public void manufacturingGeneratorsRemainPhysical() throws Exception {
		CSGDatabaseInstance db = database();
		MobileBaseCadManager manager = manager(db);
		ICadGenerator generator = mock(ICadGenerator.class);
		MobileBase base = mock(MobileBase.class);
		DHParameterKinematics chain = mock(DHParameterKinematics.class);
		String[] script = cacheGenerator(manager, generator);
		when(base.getGitCadEngine()).thenReturn(script);
		when(chain.getGitCadEngine()).thenReturn(script);
		when(generator.generateBody(base)).thenReturn(parts());
		when(generator.generateCad(chain, 0)).thenReturn(parts());
		Method bodyGetter = MobileBaseCadManager.class.getDeclaredMethod("getIgenerateBody", CSGDatabaseInstance.class,
				MobileBase.class);
		Method linkGetter = MobileBaseCadManager.class.getDeclaredMethod("getIgenerateCad", CSGDatabaseInstance.class,
				DHParameterKinematics.class);
		bodyGetter.setAccessible(true);
		linkGetter.setAccessible(true);
		IgenerateBody bodyGenerator = (IgenerateBody) bodyGetter.invoke(manager, db, base);
		IgenerateCad linkGenerator = (IgenerateCad) linkGetter.invoke(manager, db, chain);
		assertSame(generator, bodyGenerator);
		assertSame(generator, linkGenerator);
		for (CSG part : bodyGenerator.generateBody(base))
			assertPhysical(part);
		for (CSG part : linkGenerator.generateCad(chain, 0))
			assertPhysical(part);
	}

	@Test
	public void scriptedVitaminDisplayIsTaggedOnCreationAndCacheHitButPhysicalVitaminIsNot() throws Exception {
		Files.write(temporary.getRoot().toPath().resolve("vitamin.groovy"),
				"return new eu.mihosoft.vrl.v3d.Cube(7).toCSG()\n".getBytes(StandardCharsets.UTF_8));
		CSGDatabaseInstance db = database();
		MobileBaseCadManager manager = manager(db);
		VitaminLocation vitamin = new VitaminLocation(true, "scripted", temporary.getRoot().getAbsolutePath(),
				"vitamin.groovy", new TransformNR());
		CSG raw = MobileBaseCadManager.vitaminMakeCSG(db, vitamin);
		CSG physical = manager.getVitamin(db, vitamin);
		CSG display = manager.getVitaminDisplay(db, vitamin, new Affine(), null);
		assertNotNull(display);
		assertMarked(display);
		display.getStorage().delete("no-physics");
		assertSame(display, manager.getVitaminDisplay(db, vitamin, new Affine(), null));
		assertMarked(display);
		assertPhysical(raw);
		assertPhysical(physical);
		assertPhysical(manager.getVitamin(db, vitamin));
		MuJoCoPhysicsManager physics = new MuJoCoPhysicsManager(db, "display-exclusion", new ArrayList<MobileBase>(),
				new ArrayList<CSG>(), new ArrayList<CSG>(), temporary.getRoot());
		try {
			physics.initializeModel("display-exclusion");
			physics.addPart(Arrays.asList(display, physical));
			assertEquals(1,
					DocumentBuilderFactory.newInstance().newDocumentBuilder()
							.parse(new InputSource(new StringReader(physics.getXML()))).getElementsByTagName("mesh")
							.getLength());
		} finally {
			physics.close();
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	public void sharedCatalogVitaminKeepsSourceGeometryStorageAndParameterBindingsIsolated() throws Exception {
		String type = "display-isolation-" + temporary.getRoot().getName();
		CSGDatabaseInstance db = database();
		sharedVitamin = new Cube(9).toCSG().setName("shared");
		LengthParameter width = new LengthParameter(db, "display-width", 9.0,
				new ArrayList<>(Arrays.asList(20.0, 1.0)));
		sharedVitamin.setParameter(db, width);
		sharedVitamin.getStorage().set("fixture-metadata", "retained");
		Affine sourceManipulator = new Affine();
		sharedVitamin.setManipulator(sourceManipulator);
		Files.write(temporary.getRoot().toPath().resolve("shared.groovy"),
				("return " + MobileBaseCadManagerDisplayTest.class.getName() + ".sharedVitamin\n")
						.getBytes(StandardCharsets.UTF_8));
		Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>> catalogs = (Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>>) field(
				Vitamins.class, "databaseSet").get(null);
		ConcurrentHashMap<String, ConcurrentHashMap<String, Object>> catalog = new ConcurrentHashMap<>();
		ConcurrentHashMap<String, Object> meta = new ConcurrentHashMap<>();
		meta.put("scriptGit", temporary.getRoot().getAbsolutePath());
		meta.put("scriptFile", "shared.groovy");
		catalog.put("meta", meta);
		catalog.put("fixture", new ConcurrentHashMap<String, Object>());
		catalogs.put(type, catalog);
		try {
			VitaminLocation vitamin = new VitaminLocation(false, "shared", type, "fixture", new TransformNR());
			CSG raw = MobileBaseCadManager.vitaminMakeCSG(db, vitamin);
			assertSame(sharedVitamin, raw);
			double[] vertices = raw.getVertices().clone();
			int transforms = raw.getMesh().getTransforms().size();
			MobileBaseCadManager manager = manager(db);
			CSG display = manager.getVitaminDisplay(db, vitamin, new Affine(), null);
			assertNotNull(display);
			assertNotSame(raw, display);
			assertNotSame(raw.getStorage(), display.getStorage());
			assertTrue(display.hasManufacturing());
			assertNull(display.prepForManufacturing());
			assertNotSame(raw.getVertices(), display.getVertices());
			assertNotSame(raw.getTriangles(), display.getTriangles());
			assertEquals("retained", display.getStorage().getValue("fixture-metadata").get());
			assertTrue(display.getParameters(db).contains("display-width"));
			assertSame(width, db.get("display-width"));
			assertSame(sourceManipulator, raw.getManipulator());
			assertEquals(transforms, raw.getMesh().getTransforms().size());
			assertArrayEquals(vertices, raw.getVertices(), 0);
			assertMarked(display);
			assertPhysical(raw);
			assertPhysical(manager.getVitamin(db, vitamin));
			assertPhysical(raw);
		} finally {
			catalogs.remove(type);
			sharedVitamin = null;
		}
	}

	private CSGDatabaseInstance database() {
		return new CSGDatabaseInstance(temporary.getRoot().toPath().resolve("csg.json").toFile());
	}

	private String[] cacheGenerator(MobileBaseCadManager manager, ICadGenerator generator) throws Exception {
		Files.write(temporary.getRoot().toPath().resolve("cad.groovy"),
				"throw new AssertionError('Use the cached generator')\n".getBytes(StandardCharsets.UTF_8));
		String[] script = {temporary.getRoot().getAbsolutePath(), "cad.groovy"};
		HashMap<String, Object> cache = new HashMap<>();
		cache.put(script[0] + ":" + script[1], generator);
		field(MobileBaseCadManager.class, "cadScriptCache").set(manager, cache);
		return script;
	}

	private static MobileBaseCadManager manager(CSGDatabaseInstance db) throws Exception {
		// Real display methods with isolated caches; avoid constructor script loading and render threads;
		MobileBaseCadManager manager = mock(MobileBaseCadManager.class, CALLS_REAL_METHODS);
		field(MobileBaseCadManager.class, "db").set(manager, db);
		field(MobileBaseCadManager.class, "vitaminCad").set(manager, new HashMap<VitaminLocation, CSG>());
		field(MobileBaseCadManager.class, "vitaminDisplay").set(manager, new HashMap<VitaminLocation, CSG>());
		field(MobileBaseCadManager.class, "vitaminLocation").set(manager, new HashMap<VitaminLocation, Affine>());
		return manager;
	}

	private static Field field(Class<?> type, String name) throws Exception {
		Field field = type.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private static ArrayList<CSG> parts() {
		return new ArrayList<>(Arrays.asList(new Cube(2).toCSG(), new Cube(3).toCSG()));
	}

	private static void assertMarked(ArrayList<CSG> parts) {
		for (CSG part : parts)
			if (part != null)
				assertMarked(part);
	}

	private static void assertMarked(CSG part) {
		assertEquals(Boolean.TRUE, part.getStorage().getValue("no-physics").orElse(false));
	}

	private static void assertPhysical(CSG part) {
		assertFalse(part.getStorage().contains("no-physics"));
	}
}
