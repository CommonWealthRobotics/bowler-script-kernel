package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;

public class MuJoCoGroundPlaneTest {
	@Rule
	public TemporaryFolder directory = new TemporaryFolder();

	@Test
	public void fixedObjectsNeverReplaceGroundRegardlessOfHeightOrPhysicsFlag() throws Exception {
		for (double top : new double[]{-100, 0, 100}) {
			for (boolean physicsDisabled : new boolean[]{false, true}) {
				CSG obstacle = new Cube(10).toCSG().toZMax().movez(top).setName("obstacle");
				if (physicsDisabled)
					obstacle.getStorage().set("no-physics", true);
				List<CSG> supplied = new ArrayList<CSG>(Collections.singletonList(obstacle));
				MuJoCoPhysicsManager engine = engine(supplied);
				engine.initializeModel("ground-test");
				assertGround(engine);
				assertTrue(engine.fixedObjects.contains(obstacle));
				assertEquals(Collections.singletonList(obstacle), supplied);
				engine.addPart(engine.fixedObjects);
				assertGroundGeometry(engine);
			}
		}
	}

	@Test
	public void absentAndImmutableFixedObjectListsStillGetGround() throws Exception {
		List<List<CSG>> configurations = Arrays.asList(null, Collections.<CSG>emptyList(),
				Collections.singletonList(new Cube(10).toCSG().toZMax()));
		for (List<CSG> fixed : configurations) {
			MuJoCoPhysicsManager engine = engine(fixed);
			engine.initializeModel("ground-test");
			assertGround(engine);
		}
	}

	@Test
	public void repeatedInitializationDoesNotDuplicateGround() throws Exception {
		MuJoCoPhysicsManager engine = engine(new ArrayList<CSG>());
		for (int i = 0; i < 3; i++) {
			engine.initializeModel("ground-test");
			assertGround(engine);
			assertEquals(1, engine.fixedObjects.size());
			engine.addPart(engine.fixedObjects);
			assertGroundGeometry(engine);
		}
	}

	@Test
	public void explicitlySuppliedGroundIsNotDuplicated() throws Exception {
		MuJoCoPhysicsManager engine = engine(new ArrayList<CSG>());
		engine.fixedObjects = Collections.singletonList(engine.floor);
		engine.initializeModel("ground-test");
		assertGround(engine);
		assertEquals(1, engine.fixedObjects.size());
	}

	@Test
	public void anotherObjectWithTheSameCsgIdCannotReplaceGround() throws Exception {
		MuJoCoPhysicsManager engine = engine(new ArrayList<CSG>());
		CSG obstacle = new Cube(10).toCSG().toZMax().setID(engine.floor);
		engine.fixedObjects.add(obstacle);
		engine.initializeModel("ground-test");
		assertGround(engine);
		assertEquals(2, engine.fixedObjects.size());
	}

	private MuJoCoPhysicsManager engine(List<CSG> fixed) throws Exception {
		return new MuJoCoPhysicsManager(null, "ground-test", Collections.<MobileBase>emptyList(),
				Collections.<CSG>emptyList(), fixed, directory.getRoot());
	}

	private static void assertGround(MuJoCoPhysicsManager engine) {
		long count = engine.fixedObjects.stream().filter(part -> part == engine.floor).count();
		assertEquals("Exactly one built-in ground must be present", 1, count);
		assertEquals(0, engine.floor.getMaxZ(), 0.000001);
	}

	private static void assertGroundGeometry(MuJoCoPhysicsManager engine) throws Exception {
		NodeList geometries = DocumentBuilderFactory.newInstance().newDocumentBuilder()
				.parse(new InputSource(new StringReader(engine.getXML()))).getElementsByTagName("geom");
		int grounds = 0;
		for (int i = 0; i < geometries.getLength(); i++) {
			Element geometry = (Element) geometries.item(i);
			if (geometry.getAttribute("name").startsWith("floor-")) {
				grounds++;
				assertEquals("worldbody", geometry.getParentNode().getNodeName());
				assertEquals("mesh", geometry.getAttribute("type"));
			}
		}
		assertEquals("Ground must be emitted as a static collision geometry", 1, grounds);
	}
}
