package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonParser;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MaterialMassCalculator;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminFrame;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.Transform;

import org.junit.Rule;
import org.junit.BeforeClass;
import org.junit.rules.TemporaryFolder;
import javafx.embed.swing.JFXPanel;
import javafx.application.Platform;
import javafx.scene.transform.Affine;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import org.mockito.ArgumentCaptor;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import java.io.StringReader;

public class CaDoodleSceneMassTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();
	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	private static MaterialMassCalculator materials() {
		return new MaterialMassCalculator(new JsonParser().parse(
				"{\"FDM\":{\"PLA\":{\"density_g_cm3\":1.24},\"20\":{\"effective_density_multiplier\":0.35}},\"Metal\":{\"Steel\":{\"density_g_cm3\":7.8}}}")
				.getAsJsonObject());
	}

	@Test
	public void aggregateMassOverwritesStoredLinkValuesInTipCoordinates() throws Exception {
		CSG first = new Cube(10).toCSG().movex(10).setMassKG(1);
		CSG second = new Cube(10).toCSG().movex(40).setMassKG(3);
		TransformNR tipToBody = new TransformNR(100, -20, 30, new RotationNR(0, 0, 90));
		MeshMassProperties combined = MeshMassProperties.combine(
				Arrays.asList(MeshMassProperties.of(first.transformed(TransformFactory.nrToCSG(tipToBody)), 434),
						MeshMassProperties.of(second.transformed(TransformFactory.nrToCSG(tipToBody)), 434)));
		LinkConfiguration configuration = new LinkConfiguration();
		configuration.setMassKg(99);
		configuration.setCenterOfMassFromCentroid(new TransformNR(999, 999, 999));
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState()).thenReturn(Collections.emptyList());
		when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>());
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, null);
		scene.updateLinkMass(configuration, tipToBody, combined);
		assertEquals(4, configuration.getMassKg(), 1e-12);
		assertEquals(32.5, configuration.getCenterOfMassFromCentroid().getX(), 1e-9);
		assertEquals(0, configuration.getCenterOfMassFromCentroid().getY(), 1e-9);
		assertEquals(0, configuration.getCenterOfMassFromCentroid().getZ(), 1e-9);
	}


	@Test
	public void sceneLoadsMaterialAndVitaminsIntoPhysicsAndOverwritesChain() throws Exception {
		Affine root = new Affine();
		Affine chainFrame = new Affine();
		Affine tip = new Affine();
		MobileBase base = mock(MobileBase.class);
		DHParameterKinematics chain = mock(DHParameterKinematics.class);
		AbstractLink link = mock(AbstractLink.class);
		LinkConfiguration configuration = new LinkConfiguration();
		configuration.setPassive(true);
		configuration.setMassKg(99);
		configuration.setCenterOfMassFromCentroid(new TransformNR(999, 0, 0));
		configuration.setVitamins(new ArrayList<VitaminLocation>(
				Arrays.asList(vitamin("tipVitamin", VitaminFrame.DefaultFrame, new TransformNR(40, 0, 0)),
						vitamin("originVitamin", VitaminFrame.LinkOrigin, new TransformNR(5, 0, 0)),
						vitamin("electroMechanical", VitaminFrame.previousLinkTip, new TransformNR(7, 0, 0)))));
		when(base.getRootListener()).thenReturn(root);
		when(base.getCenterOfMassFromCentroid()).thenReturn(new TransformNR(500, 0, 0));
		when(base.getAllDHChains()).thenReturn(new ArrayList<>(Collections.singletonList(chain)));
		when(chain.getRootListener()).thenReturn(chainFrame);
		when(chain.getRobotToFiducialTransform()).thenReturn(new TransformNR(0, 50, 0));
		when(chain.getNumberOfLinks()).thenReturn(1);
		when(chain.getAbstractLink(0)).thenReturn(link);
		when(link.getLinkConfiguration()).thenReturn(configuration);
		when(link.getGlobalPositionListener()).thenReturn(tip);
		when(link.getMaxEngineeringUnits()).thenReturn(90.0);
		when(link.getMinEngineeringUnits()).thenReturn(-90.0);
		DHLink dh = new DHLink(0, 0, 100, 0);
		when(chain.getDhLink(0)).thenReturn(dh);
		when(chain.getDhLink(link)).thenReturn(dh);
		when(chain.getDHStep(0)).thenReturn(new TransformNR(dh.DhStep(0)));
		CSG printed = new Cube(10).toCSG().movex(10).setManipulator(tip);
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState()).thenReturn(Collections.singletonList(printed));
		when(file.getMobileBases()).thenReturn(new ArrayList<>(Collections.singletonList(base)));
		CSGDatabaseInstance database = new CSGDatabaseInstance(
				temporary.getRoot().toPath().resolve("csg.json").toFile());
		when(file.getCsgDBinstance()).thenReturn(database);
		java.util.concurrent.atomic.AtomicInteger loads = new java.util.concurrent.atomic.AtomicInteger();
		KinematicVitaminPlacement vitamins = new KinematicVitaminPlacement(vitamin -> {
			loads.incrementAndGet();
			CSG shape = new Cube(10).toCSG().setMassKG(0.2);
			shape.getStorage().set("massCentroid", new Transform().movex(2));
			return shape;
		});
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, temporary.getRoot(),
				CaDoodlePhysicsDisplay.cachedMeshes(), vitamins);
		assertEquals(0, loads.get());
		scene.prepareVitamins();
		scene.prepareVitamins();
		assertEquals(3, loads.get());
		scene.useMaterials(materials());
		scene.initializeModel("fixture");
		MobileBaseCadManager cad = mock(MobileBaseCadManager.class);
		Field cacheField = MobileBaseCadManager.class.getDeclaredField("cadmap");
		cacheField.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<MobileBase, MobileBaseCadManager> cache = (Map<MobileBase, MobileBaseCadManager>) cacheField.get(null);
		cache.put(base, cad);
		String type = "physics-fixture-" + UUID.randomUUID();
		configuration.setElectroMechanicalType(type);
		configuration.setElectroMechanicalSize("fixture");
		Field catalogField = Vitamins.class.getDeclaredField("databaseSet");
		catalogField.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>> catalog = (Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>>) catalogField
				.get(null);
		ConcurrentHashMap<String, ConcurrentHashMap<String, Object>> entries = new ConcurrentHashMap<>();
		entries.put("fixture", new ConcurrentHashMap<String, Object>());
		catalog.put(type, entries);
		try {
			scene.loadBase(database, base);
			double printedMass = materials().massKg(printed);
			double mass = printedMass + 0.4;
			assertEquals(mass, configuration.getMassKg(), 1e-12);
			assertEquals((printedMass * 10 + 0.2 * 42 + 0.2 * -93) / mass,
					configuration.getCenterOfMassFromCentroid().getX(), 1e-8);
			verify(base).setMassKg(0.2);
			ArgumentCaptor<TransformNR> center = ArgumentCaptor.forClass(TransformNR.class);
			verify(base).setCenterOfMassFromCentroid(center.capture());
			assertEquals(9, center.getValue().getX(), 1e-9);
			assertEquals(50, center.getValue().getY(), 1e-9);
			Document xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
					.parse(new InputSource(new StringReader(scene.getXML())));
			assertEquals(4, xml.getElementsByTagName("geom").getLength());
			Element inertia = (Element) xml.getElementsByTagName("inertial").item(1);
			assertEquals(mass, Double.parseDouble(inertia.getAttribute("mass")), 1e-12);
			double physicsX = Double.parseDouble(inertia.getAttribute("pos").split("\\s+")[0]);
			assertEquals((configuration.getCenterOfMassFromCentroid().getX() + 100) / 1000, physicsX, 1e-9);
		} finally {
			scene.close();
			cache.remove(base);
			catalog.remove(type);
		}
	}

	@Test
	public void freeBodyCopyUsesSourceMaterialDensity() throws Exception {
		CSG source = new Cube(10).toCSG().movez(30).setMaterialDensity(0.7);
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState()).thenReturn(Collections.singletonList(source));
		when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>());
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, temporary.getRoot());
		try {
			scene.useMaterials(materials());
			scene.initializeModel("free-material");
			scene.addFreePart(scene.freeObjects);
			Document xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
					.parse(new InputSource(new StringReader(scene.getXML())));
			Element inertia = (Element) xml.getElementsByTagName("inertial").item(0);
			assertEquals(materials().massKg(source), Double.parseDouble(inertia.getAttribute("mass")), 1e-12);
		} finally {
			scene.close();
		}
	}

	@Test
	public void vitaminOnlyBaseIsIncludedAfterBackgroundPreparation() throws Exception {
		MobileBase base = mock(MobileBase.class);
		when(base.getRootListener()).thenReturn(new Affine());
		when(base.getVitamins()).thenReturn(new ArrayList<>(Collections
				.singletonList(vitamin("bodyVitamin", VitaminFrame.DefaultFrame, new TransformNR(15, 0, 0)))));
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState()).thenReturn(Collections.emptyList());
		when(file.getMobileBases()).thenReturn(new ArrayList<>(Collections.singletonList(base)));
		KinematicVitaminPlacement vitamins = new KinematicVitaminPlacement(
				vitamin -> new Cube(10).toCSG().setMassKG(0.2));
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, temporary.getRoot(),
				CaDoodlePhysicsDisplay.cachedMeshes(), vitamins);
		assertTrue(scene.bases.isEmpty());
		scene.prepareVitamins();
		assertEquals(Collections.singletonList(base), scene.bases);
		assertEquals(1, scene.getBaseCad(null, base).size());
		CSG part = scene.getBaseCad(null, base).get(0);
		assertEquals(15, part.getCenter().x, 1e-10);
		assertEquals(0.2, part.getMassKG(0), 1e-12);
		assertSame(base.getRootListener(), part.getManipulator());
		scene.close();
	}

	private static VitaminLocation vitamin(String name, VitaminFrame frame, TransformNR location) {
		VitaminLocation vitamin = new VitaminLocation(false, name, "fixture", "small", location);
		vitamin.setFrame(frame);
		return vitamin;
	}

}
