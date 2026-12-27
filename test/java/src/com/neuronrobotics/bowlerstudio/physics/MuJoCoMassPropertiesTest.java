package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.junit.Test;
import org.mujoco.MuJoCoModelManager;
import org.mujoco.xml.Body;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Vector3d;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.scene.transform.Affine;

public class MuJoCoMassPropertiesTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();
	private Path directory;
	@BeforeClass
	public static void startFx() {
		new javafx.embed.swing.JFXPanel();
		javafx.application.Platform.setImplicitExit(false);
	}
	private CSG.OptType previousBackend;
	private CSGDatabaseInstance database;
	private MuJoCoPhysicsManager manager;

	@Before
	public void setUp() throws Exception {
		directory = temporary.getRoot().toPath();
		previousBackend = CSG.getDefaultOptionType();
		CSG.setDefaultOptType(CSG.OptType.Manifold3d);
		database = new CSGDatabaseInstance(directory.resolve("csg.json").toFile());
		manager = new MuJoCoPhysicsManager(database, "mass-properties", new ArrayList<MobileBase>(),
				new ArrayList<CSG>(), new ArrayList<CSG>(), directory.toFile());
		manager.initializeModel("mass-properties");
	}

	@After
	public void tearDown() {
		try {
			if (manager != null)
				manager.close();
		} finally {
			CSG.setDefaultOptType(previousBackend);
		}
	}

	@Test
	public void tenMillimeterFreeCubeUsesFullPlaDensityAndAnalyticInertia() throws Exception {
		manager.addFreePart(Collections.singletonList(new Cube(10).toCSG().movez(30).setName("cube")));
		Element body = first(xml(), "body");
		assertVector(body, "pos", 0, 0, 0.03);
		assertMass(first(body, "geom"), 0.00125);
		Element inertia = first(body, "inertial");
		assertMass(inertia, 0.00125);
		assertVector(inertia, "pos", 0, 0, 0);
		double moment = 0.00125 * 0.01 * 0.01 / 6;
		assertVector(inertia, "fullinertia", moment, moment, moment, 0, 0, 0);
	}

	@Test
	public void disconnectedGeometryUsesVolumeWeightedCentroidAndFullTensorNotItsHull() throws Exception {
		CSG part = disconnected();
		manager.addFreePart(Collections.singletonList(part));
		Element body = first(xml(), "body");
		assertVector(body, "pos", 0.0175, 0.0125, 0.03);
		Element inertia = first(body, "inertial");
		assertMass(first(body, "geom"), 0.01125);
		assertMass(inertia, 0.01125);
		assertVector(inertia, "pos", (80.0 / 3 - 17.5) / 1000, (160.0 / 9 - 12.5) / 1000, 0);
		double intrinsic = 0.00125 * 0.01 * 0.01 / 6 + 0.01 * 0.02 * 0.02 / 6;
		double reducedMass = 0.00125 * 0.01 / 0.01125;
		assertVector(inertia, "fullinertia", intrinsic + reducedMass * 0.02 * 0.02,
				intrinsic + reducedMass * 0.03 * 0.03, intrinsic + reducedMass * (0.03 * 0.03 + 0.02 * 0.02),
				-reducedMass * 0.03 * 0.02, 0, 0);
	}

	@Test
	public void groupedVitaminAndPrintedPartUseMassWeightedCentroid() throws Exception {
		CSG printed = new Cube(10).toCSG().movez(30).setName("printed");
		CSG vitamin = new Cube(10).toCSG().movex(40).movez(30).setName("vitamin").setMassKG(0.1);
		manager.addFreePart(Arrays.asList(printed, vitamin));
		Element body = first(xml(), "body");
		NodeList geoms = body.getElementsByTagName("geom");
		assertEquals(2, geoms.getLength());
		assertMass((Element) geoms.item(0), 0.00125);
		assertMass((Element) geoms.item(1), 0.1);
		Element inertia = first(body, "inertial");
		assertMass(inertia, 0.10125);
		assertVector(inertia, "pos", 0.1 * 0.04 / 0.10125, 0, 0);
		assertVector(body, "pos", 0, 0, 0.03);
	}

	@Test
	public void fixedGeometryHasExplicitVolumeMassAndPreservesItsPosition() throws Exception {
		manager.addPart(Arrays.asList(new Cube(10).toCSG().movex(25).setName("fixed-print"),
				new Cube(10).toCSG().movex(50).setName("fixed-vitamin").setMassKG(0.1)));
		NodeList geoms = first(xml(), "worldbody").getElementsByTagName("geom");
		assertEquals(2, geoms.getLength());
		assertMass((Element) geoms.item(0), 0.00125);
		assertVector((Element) geoms.item(0), "pos", 0.025, 0, 0);
		assertMass((Element) geoms.item(1), 0.1);
	}

	@Test
	public void serializationIsIdempotentAndInitializationDiscardsPreviousMasses() throws Exception {
		manager.addFreePart(Collections.singletonList(new Cube(10).toCSG().setName("old")));
		assertEquals(1, xml().getElementsByTagName("inertial").getLength());
		assertEquals(1, xml().getElementsByTagName("inertial").getLength());
		manager.initializeModel("replacement");
		assertEquals(0, xml().getElementsByTagName("inertial").getLength());
		manager.addFreePart(Collections.singletonList(new Cube(20).toCSG().setName("new")));
		Document replacement = xml();
		assertEquals(1, replacement.getElementsByTagName("body").getLength());
		assertEquals(1, replacement.getElementsByTagName("inertial").getLength());
		assertMass(first(replacement, "inertial"), 0.01);
	}

	@Test
	public void nativeModelUsesExplicitMassAndCentroidInsteadOfConvexHullProperties() throws Exception {
		manager.addFreePart(Collections.singletonList(disconnected()));
		String bodyName = first(xml(), "body").getAttribute("name");
		manager.setmRuntime(new MuJoCoModelManager(manager.getXMLFile()));
		MuJoCoModelManager runtime = manager.getmRuntime();
		int index = runtime.getBodyIndex(bodyName);
		assertTrue(index > 0);
		assertEquals(0.01125, runtime.getModel().body_mass().get(index), 1e-12);
		assertEquals((80.0 / 3 - 17.5) / 1000, runtime.getModel().body_ipos().get(3 * index), 1e-10);
		assertEquals((160.0 / 9 - 12.5) / 1000, runtime.getModel().body_ipos().get(3 * index + 1), 1e-10);
		assertEquals(0, runtime.getModel().body_ipos().get(3 * index + 2), 1e-10);
	}

	@Test
	public void sceneIdentityCopyKeepsVitaminMassThroughNativeCompilation() throws Exception {
		CSG vitamin = new Cube(10).toCSG().movez(30).setName("vitamin").setMassKG(0.1);
		CSG displayCopy = vitamin.clone();
		displayCopy.getStorage().set("no-physics", true);
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState()).thenReturn(Arrays.asList(vitamin, displayCopy));
		when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>());
		when(file.getCsgDBinstance()).thenReturn(database);
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, directory.toFile());
		try {
			assertEquals(1, scene.freeObjects.size());
			scene.initialize();
			Document document = parse(scene.getXML());
			Element body = first(document, "body");
			assertMass(first(body, "geom"), 0.1);
			assertMass(first(body, "inertial"), 0.1);
			int index = scene.getmRuntime().getBodyIndex(body.getAttribute("name"));
			assertEquals(0.1, scene.getmRuntime().getModel().body_mass().get(index), 1e-12);
			assertEquals(30, vitamin.getCenter().z, 1e-8);
			assertFalse(vitamin.hasManipulator());
		} finally {
			scene.close();
		}
	}

	@Test
	public void rootBaseUsesGeometryMassRatherThanConfiguredMassAndRetainsPlacement() throws Exception {
		MobileBase base = mock(MobileBase.class);
		Affine root = new Affine();
		when(base.getRootListener()).thenReturn(root);
		when(base.getScriptingName()).thenReturn("fixture");
		when(base.getRobotToFiducialTransform()).thenReturn(new TransformNR(100, 200, 0));
		when(base.getCenterOfMassFromCentroid()).thenReturn(new TransformNR(4, 5, 6));
		when(base.getAllDHChains()).thenReturn(new ArrayList<DHParameterKinematics>());
		when(base.getMassKg()).thenReturn(99.0);
		CSG part = new Cube(10).toCSG().movex(20).setManipulator(root).setName("root");
		MobileBaseCadManager cad = mock(MobileBaseCadManager.class);
		when(cad.getAllCad()).thenReturn(new ArrayList<CSG>(Collections.singletonList(part)));
		when(cad.computeLowestPoint()).thenReturn(new Vector3d(0, 0, -5));
		when(cad.isCADstarted()).thenReturn(true);
		when(cad.getProcesIndictor()).thenReturn(new SimpleDoubleProperty(1));
		Field field = MobileBaseCadManager.class.getDeclaredField("cadmap");
		field.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<MobileBase, MobileBaseCadManager> cache = (Map<MobileBase, MobileBaseCadManager>) field.get(null);
		cache.put(base, cad);
		try {
			manager.loadBase(database, base);
			Element body = first(xml(), "body");
			assertVector(body, "pos", 0.1, 0.2, 0.005);
			assertMass(first(body, "geom"), 0.00125);
			assertMass(first(body, "inertial"), 0.00125);
			assertVector(first(body, "inertial"), "pos", 0.02, 0, 0);
		} finally {
			cache.remove(base);
		}
	}

	@Test
	public void articulatedLinkUsesPreHullGeometryInItsRotatedDhFrame() throws Exception {
		MobileBase base = mock(MobileBase.class);
		DHParameterKinematics chain = mock(DHParameterKinematics.class);
		AbstractLink link = mock(AbstractLink.class);
		LinkConfiguration configuration = mock(LinkConfiguration.class);
		Affine frame = new Affine();
		when(link.getLinkConfiguration()).thenReturn(configuration);
		when(link.getMaxEngineeringUnits()).thenReturn(90.0);
		when(link.getMinEngineeringUnits()).thenReturn(-90.0);
		when(configuration.getCenterOfMassFromCentroid()).thenReturn(new TransformNR());
		when(configuration.isPassive()).thenReturn(true);
		when(configuration.getMassKg()).thenReturn(99.0);
		when(chain.getAbstractLink(0)).thenReturn(link);
		when(chain.getRobotToFiducialTransform()).thenReturn(new TransformNR(100, 0, 0));
		DHLink dh = new DHLink(15, Math.PI / 2, 0, 0);
		when(chain.getDhLink(0)).thenReturn(dh);
		when(chain.getDhLink(link)).thenReturn(dh);
		manager.mapNameToLink.put("joint", link);
		manager.affineNameMap.put(frame, "joint");
		CSG part = disconnected().setManipulator(frame);
		String type = "mass-link-" + UUID.randomUUID();
		when(configuration.getElectroMechanicalType()).thenReturn(type);
		when(configuration.getElectroMechanicalSize()).thenReturn("fixture");
		Field field = Vitamins.class.getDeclaredField("databaseSet");
		field.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>> databases = (Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>>) field
				.get(null);
		ConcurrentHashMap<String, ConcurrentHashMap<String, Object>> fixture = new ConcurrentHashMap<>();
		fixture.put("fixture", new ConcurrentHashMap<String, Object>());
		databases.put(type, fixture);
		try {
			Body.Builder<?> parent = manager.globalFrameBody.addBody().withName("parent");
			manager.loadLink(base, chain, 0, new ArrayList<CSG>(Collections.singletonList(part)), parent,
					new HashMap<AbstractLink, Body.Builder<?>>());
			Element body = first(first(xml(), "body"), "body");
			assertVector(body, "pos", 0.1, 0, 0);
			assertMass(first(body, "geom"), 0.01125);
			assertMass(first(body, "inertial"), 0.01125);
			assertVector(first(body, "inertial"), "pos", -160.0 / 9000, 80.0 / 3000, 0.045);
			double intrinsic = 0.00125 * 0.01 * 0.01 / 6 + 0.01 * 0.02 * 0.02 / 6;
			double reducedMass = 0.00125 * 0.01 / 0.01125;
			assertVector(first(body, "inertial"), "fullinertia", intrinsic + reducedMass * 0.03 * 0.03,
					intrinsic + reducedMass * 0.02 * 0.02, intrinsic + reducedMass * (0.03 * 0.03 + 0.02 * 0.02),
					reducedMass * 0.03 * 0.02, 0, 0);
		} finally {
			databases.remove(type);
		}
	}

	private CSG disconnected() {
		return new Cube(10).toCSG().union(new Cube(20).toCSG().movex(30).movey(20)).movez(30).setName("disconnected");
	}

	private Document xml() throws Exception {
		return parse(manager.getXML());
	}

	private static Document parse(String xml) throws Exception {
		return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
	}

	private static Element first(Document document, String tag) {
		NodeList nodes = document.getElementsByTagName(tag);
		assertTrue("Expected emitted " + tag, nodes.getLength() > 0);
		return (Element) nodes.item(0);
	}

	private static Element first(Element parent, String tag) {
		NodeList nodes = parent.getElementsByTagName(tag);
		assertTrue("Expected emitted " + tag, nodes.getLength() > 0);
		return (Element) nodes.item(0);
	}

	private static void assertMass(Element element, double expected) {
		assertTrue("Mass must be explicit in emitted XML", element.hasAttribute("mass"));
		assertEquals(expected, Double.parseDouble(element.getAttribute("mass")), 1e-12);
	}

	private static void assertVector(Element element, String attribute, double... expected) {
		assertTrue("Expected emitted " + attribute, element.hasAttribute(attribute));
		String[] values = element.getAttribute(attribute).trim().split("\\s+");
		assertEquals(expected.length, values.length);
		for (int i = 0; i < expected.length; i++)
			assertEquals(attribute + " component " + i, expected[i], Double.parseDouble(values[i]), 1e-11);
	}
}
