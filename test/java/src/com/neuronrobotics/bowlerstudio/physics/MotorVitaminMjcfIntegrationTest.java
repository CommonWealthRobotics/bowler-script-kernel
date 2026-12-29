package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.mujoco.xml.Body;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.google.gson.JsonParser;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MaterialMassCalculator;
import com.neuronrobotics.bowlerstudio.vitamins.Vitamins;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.transform.Affine;

@RunWith(Parameterized.class)
public class MotorVitaminMjcfIntegrationTest {
	private enum LoadingPath {
		DIRECT, CADOODLE_SCENE
	}

	@Parameterized.Parameters
	public static Collection<Object[]> loadingPaths() {
		return Arrays.asList(new Object[]{LoadingPath.DIRECT}, new Object[]{LoadingPath.CADOODLE_SCENE});
	}

	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	private final LoadingPath path;

	public MotorVitaminMjcfIntegrationTest(LoadingPath path) {
		this.path = path;
	}

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Test
	public void numericRatingsReachSerializedActuatorInMotorCoordinates() throws Exception {
		assertMotor(serialize(false, 25.0, 2.5, 4.0), 25, 2.5, 4);
	}

	@Test
	public void stringRatingsReachSerializedActuatorInMotorCoordinates() throws Exception {
		assertMotor(serialize(false, "80", "1.6", "8"), 80, 1.6, 8);
	}

	@Test
	public void passiveLinkKeepsOutputRangeWithoutAnyActuator() throws Exception {
		Document document = serialize(true, 25.0, 2.5, 4.0);
		assertJointRange(document);
		assertEquals(0, document.getElementsByTagName("position").getLength());
		NodeList actuators = document.getElementsByTagName("actuator");
		for (int i = 0; i < actuators.getLength(); i++)
			assertEquals(0, ((Element) actuators.item(i)).getElementsByTagName("*").getLength());
	}

	@Test
	public void explicitVitaminGainsReachTheMotorWithoutBeingRecalculated() throws Exception {
		Map<String, Object> gains = new HashMap<>();
		gains.put("Kp", "0.000012");
		gains.put("Kv", "0.002");
		Document document = serialize(false, 25.0, 2.5, 4.0, gains);
		assertJointRange(document);
		Element motor = (Element) document.getElementsByTagName("position").item(0);
		assertVector(motor, "kp", 0.000012);
		assertVector(motor, "kv", 0.002);
		assertVector(motor, "gear", 25);
		assertVector(motor, "forcerange", -2.5 / 25, 2.5 / 25);
	}

	private Document serialize(boolean passive, Object gear, Object torque, Object speed) throws Exception {
		return serialize(passive, gear, torque, speed, Collections.emptyMap());
	}

	private Document serialize(boolean passive, Object gear, Object torque, Object speed, Map<String, Object> gains)
			throws Exception {
		String type = "motor-mjcf-" + UUID.randomUUID();
		ConcurrentHashMap<String, Object> ratings = new ConcurrentHashMap<>();
		ratings.put("GearRatio", gear);
		ratings.put("MaxTorqueNewtonmeters", torque);
		ratings.put("MaxFreeSpeedRadPerSec", speed);
		ratings.putAll(gains);
		ConcurrentHashMap<String, ConcurrentHashMap<String, Object>> catalog = new ConcurrentHashMap<>();
		catalog.put("fixture", ratings);
		Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>> catalogs = catalogs();
		catalogs.put(type, catalog);
		try {
			CSGDatabaseInstance database = new CSGDatabaseInstance(
					temporary.getRoot().toPath().resolve("csg.json").toFile());
			MobileBase base = mock(MobileBase.class);
			DHParameterKinematics chain = mock(DHParameterKinematics.class);
			AbstractLink link = mock(AbstractLink.class);
			LinkConfiguration configuration = new LinkConfiguration();
			configuration.setPassive(passive);
			configuration.setMassKg(0.1);
			configuration.getElectroMechanicalVitamin(true);
			configuration.setElectroMechanicalType(type);
			configuration.setElectroMechanicalSize("fixture");
			Affine tip = new Affine();
			when(base.getRootListener()).thenReturn(new Affine());
			when(base.getMassKg()).thenReturn(0.2);
			when(base.getCenterOfMassFromCentroid()).thenReturn(new TransformNR());
			when(base.getAllDHChains()).thenReturn(new ArrayList<>(Collections.singletonList(chain)));
			when(chain.getRootListener()).thenReturn(new Affine());
			when(chain.getRobotToFiducialTransform()).thenReturn(new TransformNR());
			when(chain.getNumberOfLinks()).thenReturn(1);
			when(chain.getAbstractLink(0)).thenReturn(link);
			when(link.getLinkConfiguration()).thenReturn(configuration);
			when(link.getGlobalPositionListener()).thenReturn(tip);
			when(link.getMinEngineeringUnits()).thenReturn(-35.0);
			when(link.getMaxEngineeringUnits()).thenReturn(110.0);
			DHLink dh = new DHLink(0, 0, 10, 0);
			when(chain.getDhLink(0)).thenReturn(dh);
			when(chain.getDhLink(link)).thenReturn(dh);
			when(chain.getDHStep(0)).thenReturn(new TransformNR(dh.DhStep(0)));

			MuJoCoPhysicsManager manager;
			if (path == LoadingPath.CADOODLE_SCENE) {
				CSG part = new Cube(10).toCSG().setManipulator(tip);
				CaDoodleFile file = mock(CaDoodleFile.class);
				when(file.getCurrentState()).thenReturn(Collections.singletonList(part));
				when(file.getMobileBases()).thenReturn(new ArrayList<>(Collections.singletonList(base)));
				when(file.getCsgDBinstance()).thenReturn(database);
				CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, temporary.getRoot());
				scene.useMaterials(new MaterialMassCalculator(
						new JsonParser().parse("{\"FDM\":{\"PLA\":{\"density_g_cm3\":1.24}}}").getAsJsonObject()));
				manager = scene;
			} else {
				manager = new MuJoCoPhysicsManager(database, "motor-fixture", new ArrayList<MobileBase>(),
						new ArrayList<CSG>(), new ArrayList<CSG>(), temporary.getRoot());
			}
			try {
				manager.initializeModel("motor-fixture");
				manager.actuators = manager.builder.addActuator();
				if (path == LoadingPath.CADOODLE_SCENE) {
					manager.loadBase(database, base);
				} else {
					manager.mapNameToLink.put("fixture-joint", link);
					Body.Builder<?> parent = manager.globalFrameBody.addBody().withName("parent");
					manager.loadLink(base, chain, 0, new ArrayList<CSG>(), parent,
							new HashMap<AbstractLink, Body.Builder<?>>());
				}
				return DocumentBuilderFactory.newInstance().newDocumentBuilder()
						.parse(new InputSource(new StringReader(manager.getXML())));
			} finally {
				manager.close();
			}
		} finally {
			catalogs.remove(type);
		}
	}

	private static void assertMotor(Document document, double gear, double torque, double speed) {
		Element joint = assertJointRange(document);
		NodeList positions = document.getElementsByTagName("position");
		assertEquals(1, positions.getLength());
		Element motor = (Element) positions.item(0);
		assertEquals(joint.getAttribute("name"), motor.getAttribute("joint"));
		assertVector(motor, "gear", gear);
		assertVector(motor, "forcerange", -torque / gear, torque / gear);
		assertEquals("true", motor.getAttribute("forcelimited"));
		assertVector(motor, "kp", 0.000006);
		assertVector(motor, "kv", torque / speed / gear / gear);
		assertVector(motor, "ctrlrange", Math.toRadians(-35) * gear, Math.toRadians(110) * gear);
	}

	private static Element assertJointRange(Document document) {
		Element option = (Element) document.getElementsByTagName("option").item(0);
		assertEquals("implicit", option.getAttribute("integrator"));
		Element compiler = (Element) document.getElementsByTagName("compiler").item(0);
		assertEquals("radian", compiler.getAttribute("angle"));
		NodeList joints = document.getElementsByTagName("joint");
		assertEquals(1, joints.getLength());
		Element joint = (Element) joints.item(0);
		assertVector(joint, "range", Math.toRadians(-35), Math.toRadians(110));
		return joint;
	}

	private static void assertVector(Element element, String attribute, double... expected) {
		assertTrue("Expected emitted " + attribute, element.hasAttribute(attribute));
		String[] values = element.getAttribute(attribute).trim().split("\\s+");
		assertEquals(attribute + " component count", expected.length, values.length);
		for (int i = 0; i < expected.length; i++)
			assertEquals(attribute + " component " + i, expected[i], Double.parseDouble(values[i]), 1e-12);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>> catalogs()
			throws Exception {
		Field field = Vitamins.class.getDeclaredField("databaseSet");
		field.setAccessible(true);
		return (Map<String, ConcurrentHashMap<String, ConcurrentHashMap<String, Object>>>) field.get(null);
	}
}
