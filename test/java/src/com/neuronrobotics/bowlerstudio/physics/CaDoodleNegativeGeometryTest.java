package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import com.google.gson.JsonObject;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MaterialMassCalculator;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.VitaminLocation;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.transform.Affine;

public class CaDoodleNegativeGeometryTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Test
	public void freeFixedAndUnownedHolesDoNotContributeMassCollisionOrMissingBindings() throws Exception {
		CSG solid = new Cube(10).toCSG().movez(30).setMassKG(0.01);
		CSG freeHole = hole().movez(30);
		CSG fixedHole = hole().movez(-30);
		CSG unownedHole = hole().setManipulator(new Affine());
		List<CSG> document = Arrays.asList(solid, freeHole, fixedHole, unownedHole);
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file(document), temporary.getRoot());
		try {
			assertEquals(1, scene.freeObjects.size());
			assertTrue(scene.fixedObjects.isEmpty());
			scene.useMaterials(new MaterialMassCalculator(new JsonObject()));
			scene.initializeModel("free-negative-geometry");
			scene.addFreePart(scene.freeObjects);
			scene.verifyBindings();
			assertModel(scene, 1, 0.01);
			for (CSG hole : Arrays.asList(freeHole, fixedHole, unownedHole))
				assertOrdinaryHole(hole);
			assertEquals(4, document.size());
		} finally {
			scene.close();
		}
	}

	@Test
	public void robotCutterIsExcludedWhileActualHardwareIsAddedExactlyOnce() throws Exception {
		MobileBase base = base();
		CSG cutter = hole().setManipulator((Affine) base.getRootListener());
		when(base.getVitamins()).thenReturn(new ArrayList<VitaminLocation>(Collections
				.singletonList(new VitaminLocation(false, "real-servo", "fixture", "servo", new TransformNR()))));
		CaDoodleFile file = file(Collections.singletonList(cutter), base);
		AtomicInteger loads = new AtomicInteger();
		KinematicVitaminPlacement vitamins = new KinematicVitaminPlacement(vitamin -> {
			loads.incrementAndGet();
			return new Cube(10).toCSG().setMassKG(0.0138);
		});
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, temporary.getRoot(),
				CaDoodlePhysicsDisplay.cachedMeshes(), vitamins);
		try {
			assertTrue(scene.bases.isEmpty());
			scene.verifyBindings();
			scene.prepareVitamins();
			scene.prepareVitamins();
			assertEquals(1, loads.get());
			assertEquals(Collections.singletonList(base), scene.bases);
			assertEquals(1, scene.getBaseCad(null, base).size());
			CSG hardware = scene.getBaseCad(null, base).get(0);
			assertFalse(hardware.isHole());
			assertEquals(0.0138, hardware.getMassKG(0), 0);
			assertSame(base.getRootListener(), hardware.getManipulator());
			scene.useMaterials(new MaterialMassCalculator(new JsonObject()));
			scene.initializeModel("robot-negative-geometry");
			scene.loadBase(file.getCsgDBinstance(), base);
			scene.verifyBindings();
			assertModel(scene, 1, 0.0138);
			assertSame(base.getRootListener(), cutter.getManipulator());
			assertOrdinaryHole(cutter);
		} finally {
			scene.close();
		}
	}

	@Test
	public void linkHoleDoesNotMakeAnOtherwiseEmptyLinkPhysical() throws Exception {
		MobileBase base = base();
		DHParameterKinematics chain = mock(DHParameterKinematics.class);
		AbstractLink link = mock(AbstractLink.class);
		LinkConfiguration configuration = new LinkConfiguration();
		Affine tip = new Affine();
		when(base.getAllDHChains()).thenReturn(new ArrayList<DHParameterKinematics>(Collections.singletonList(chain)));
		when(chain.getRootListener()).thenReturn(new Affine());
		when(chain.getNumberOfLinks()).thenReturn(1);
		when(chain.getAbstractLink(0)).thenReturn(link);
		when(link.getGlobalPositionListener()).thenReturn(tip);
		when(link.getLinkConfiguration()).thenReturn(configuration);
		CSG cutter = hole().setManipulator(tip);
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(
				file(Collections.singletonList(cutter), base), temporary.getRoot());
		try {
			assertTrue(scene.getLinkCad(null, configuration).isEmpty());
			assertFalse(scene.checkLinkPhysics(null, configuration));
			assertTrue(scene.bases.isEmpty());
			scene.verifyBindings();
			assertOrdinaryHole(cutter);
		} finally {
			scene.close();
		}
	}

	private static CSG hole() {
		return new Cube(10).toCSG().setIsHole(true).setMassKG(0.0138);
	}

	private static void assertOrdinaryHole(CSG hole) {
		assertTrue(hole.isHole());
		assertFalse(hole.isHide());
		assertFalse(hole.getStorage().contains("no-physics"));
		assertNotNull(hole.prepForManufacturing());
		assertEquals(0.0138, hole.getMassKG(0), 0);
	}

	private static MobileBase base() {
		MobileBase base = mock(MobileBase.class);
		when(base.getRootListener()).thenReturn(new Affine());
		when(base.getAllDHChains()).thenReturn(new ArrayList<DHParameterKinematics>());
		when(base.getCenterOfMassFromCentroid()).thenReturn(new TransformNR());
		return base;
	}

	private static CaDoodleFile file(List<CSG> parts, MobileBase... bases) {
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCurrentState()).thenReturn(parts);
		when(file.getMobileBases()).thenReturn(new ArrayList<MobileBase>(Arrays.asList(bases)));
		return file;
	}

	private static void assertModel(CaDoodlePhysicsManager.Scene scene, int geometries, double mass) throws Exception {
		Document xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
				.parse(new InputSource(new StringReader(scene.getXML())));
		assertEquals(geometries, xml.getElementsByTagName("geom").getLength());
		assertEquals(1, xml.getElementsByTagName("inertial").getLength());
		Element inertia = (Element) xml.getElementsByTagName("inertial").item(0);
		assertEquals(mass, Double.parseDouble(inertia.getAttribute("mass")), 1e-12);
	}
}
