package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;

import java.io.StringReader;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mujoco.xml.Mujoco;

import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;

public class MuJoCoObjAssetTest {
	@Rule
	public TemporaryFolder directory = new TemporaryFolder();

	@Test
	public void createsMissingMeshFilesAndReplacesStaleMeshes() throws Exception {
		MuJoCoPhysicsManager engine = new MuJoCoPhysicsManager(null, "asset-test", Collections.<MobileBase>emptyList(),
				Collections.<CSG>emptyList(), Collections.<CSG>emptyList(), directory.getRoot());
		engine.builder = Mujoco.builder().withModel("asset-test");
		engine.asset = engine.builder.addAsset();
		for (boolean free : new boolean[]{false, true}) {
			String name = free ? "free-part" : "fixed-part";
			CSG mesh = new Cube(10).toCSG();
			engine.putCSGInAssets(name, mesh, free);
			Path output = meshFile(engine, name);
			assertTrue(Files.isRegularFile(output));
			assertEquals(mesh.toObjString(), new String(Files.readAllBytes(output), StandardCharsets.UTF_8));
			Files.write(output, "stale".getBytes(StandardCharsets.UTF_8));
			CSG replacement = new Cube(20).toCSG();
			engine.putCSGInAssets(name, replacement, free);
			assertEquals(output, meshFile(engine, name));
			assertEquals(replacement.toObjString(), new String(Files.readAllBytes(output), StandardCharsets.UTF_8));
		}
	}

	private Path meshFile(MuJoCoPhysicsManager engine, String name) throws Exception {
		NodeList meshes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
				.parse(new InputSource(new StringReader(engine.getXML()))).getElementsByTagName("mesh");
		for (int i = 0; i < meshes.getLength(); i++) {
			Element mesh = (Element) meshes.item(i);
			if (name.equals(mesh.getAttribute("name")))
				return directory.getRoot().toPath().resolve(mesh.getAttribute("file"));
		}
		throw new AssertionError("Missing mesh asset: " + name);
	}
}
