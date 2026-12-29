package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;

import java.io.File;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mujoco.MuJoCoModelManager;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;

public class MuJoCoMeshPathTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Test
	public void hierarchicalNamesWithIdenticalLeavesLoadAsDistinctNativeMeshes() throws Exception {
		File directory = temporary.newFolder("model with spaces");
		MuJoCoPhysicsManager engine = engine(directory);
		try {
			String first = "robot-0/servoMount/link-0/minusY";
			String second = "robot-0/servoMount/link-1/minusY";
			addMesh(engine, first, new Cube(10).toCSG());
			addMesh(engine, second, new Cube(20).toCSG().movex(50));
			engine.setmRuntime(new MuJoCoModelManager(engine.getXMLFile()));
			assertNotNull(engine.getmRuntime().getModel());
			List<Element> meshes = meshes(engine);
			assertEquals(2, meshes.size());
			assertEquals(first, meshes.get(0).getAttribute("name"));
			assertEquals(second, meshes.get(1).getAttribute("name"));
			assertFlatFiles(directory, meshes);
			Path firstFile = directory.toPath().resolve(meshes.get(0).getAttribute("file"));
			Path secondFile = directory.toPath().resolve(meshes.get(1).getAttribute("file"));
			assertFalse(new String(Files.readAllBytes(firstFile), StandardCharsets.UTF_8)
					.equals(new String(Files.readAllBytes(secondFile), StandardCharsets.UTF_8)));
		} finally {
			engine.close();
		}
	}

	@Test
	public void logicalNamesCannotBecomePathsOrCollideAfterFlattening() throws Exception {
		File directory = temporary.newFolder("assets");
		MuJoCoPhysicsManager engine = engine(directory);
		try {
			StringBuilder longName = new StringBuilder();
			for (int i = 0; i < 600; i++)
				longName.append('x');
			String[] names = {"mount/a", "mount\\a", "mount_a", "../escape", "mesh-0", "MESH-0", longName.toString()};
			for (String name : names)
				engine.putCSGInAssets(name, new Cube(10).toCSG(), true);
			List<Element> meshes = meshes(engine);
			assertEquals(names.length, meshes.size());
			assertFlatFiles(directory, meshes);
			assertFalse(Files.exists(temporary.getRoot().toPath().resolve("escape.obj")));
			for (int i = 0; i < names.length; i++)
				assertEquals(names[i], meshes.get(i).getAttribute("name"));
		} finally {
			engine.close();
		}
	}

	@Test
	public void temporaryModelsUseResolvableFilesWithoutTreatingNamesAsPaths() throws Exception {
		MuJoCoPhysicsManager engine = engine(null);
		try {
			addMesh(engine, "temporary/servoMount/minusY", new Cube(10).toCSG());
			engine.setmRuntime(new MuJoCoModelManager(engine.getXMLFile()));
			assertNotNull(engine.getmRuntime().getModel());
			Path file = Paths.get(meshes(engine).get(0).getAttribute("file"));
			assertTrue(file.isAbsolute());
			assertTrue(Files.isRegularFile(file));
		} finally {
			engine.close();
		}
	}

	@Test
	public void modelReinitializationRewritesFilesInsteadOfReusingStaleGeometry() throws Exception {
		File directory = temporary.newFolder("regeneration");
		MuJoCoPhysicsManager engine = engine(directory);
		try {
			engine.putCSGInAssets("old/part", new Cube(10).toCSG(), true);
			engine.initializeModel("new-model");
			CSG replacement = new Cube(20).toCSG();
			engine.putCSGInAssets("new/part", replacement, true);
			List<Element> meshes = meshes(engine);
			assertEquals(1, meshes.size());
			assertFlatFiles(directory, meshes);
			Path file = directory.toPath().resolve(meshes.get(0).getAttribute("file"));
			assertEquals(replacement.toObjString(), new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
		} finally {
			engine.close();
		}
	}

	private static MuJoCoPhysicsManager engine(File directory) throws Exception {
		MuJoCoPhysicsManager engine = new MuJoCoPhysicsManager(null, "mesh-paths", new ArrayList<MobileBase>(),
				new ArrayList<CSG>(), new ArrayList<CSG>(), directory);
		engine.initializeModel("mesh-paths");
		return engine;
	}

	private static void addMesh(MuJoCoPhysicsManager engine, String name, CSG geometry) throws Exception {
		engine.putCSGInAssets(name, geometry, true);
		engine.setCSGMeshToGeom(name, engine.globalFrameBody.addGeom());
	}

	private static List<Element> meshes(MuJoCoPhysicsManager engine) throws Exception {
		Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
				.parse(new InputSource(new StringReader(engine.getXML())));
		NodeList nodes = document.getElementsByTagName("mesh");
		List<Element> meshes = new ArrayList<>();
		for (int i = 0; i < nodes.getLength(); i++)
			meshes.add((Element) nodes.item(i));
		return meshes;
	}

	private static void assertFlatFiles(File directory, List<Element> meshes) {
		Set<String> names = new HashSet<>();
		for (Element mesh : meshes) {
			String filename = mesh.getAttribute("file");
			assertFalse(Paths.get(filename).isAbsolute());
			assertFalse(filename.contains("/"));
			assertFalse(filename.contains("\\"));
			assertTrue(names.add(filename));
			assertTrue(Files.isRegularFile(directory.toPath().resolve(filename)));
		}
	}
}
