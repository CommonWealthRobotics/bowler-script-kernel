package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonParser;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.MaterialMassCalculator;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.transform.Affine;

public class CaDoodleCadManagerIsolationTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	private static final class DocumentBase extends MobileBase {
		@Override
		public String[] getGitWalkingEngine() {
			throw new AssertionError("Physics must not invoke the CAD manager's script loader");
		}
	}

	@Test
	public void cacheMissBuildUsesDocumentGeometryWithoutCreatingManagerOrChangingConfiguration() throws Exception {
		MobileBase base = new DocumentBase();
		base.setRootListener(new Affine());
		AtomicInteger changes = new AtomicInteger();
		base.setConfigurationUpdate(changes::incrementAndGet);
		CSG part = new Cube(10).toCSG().setManipulator((Affine) base.getRootListener());
		CSGDatabaseInstance database = new CSGDatabaseInstance(
				temporary.getRoot().toPath().resolve("csg.json").toFile());
		CaDoodleFile file = mock(CaDoodleFile.class);
		when(file.getCsgDBinstance()).thenReturn(database);
		when(file.getMobileBases()).thenReturn(new ArrayList<>(Collections.singletonList(base)));
		when(file.getCurrentState()).thenReturn(Collections.singletonList(part));
		CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, temporary.getRoot());
		scene.useMaterials(new MaterialMassCalculator(new JsonParser()
				.parse("{\"FDM\":{\"PLA\":{\"density_g_cm3\":1.24},\"20\":{\"effective_density_multiplier\":0.35}}}")
				.getAsJsonObject()));
		assertFalse(MobileBaseCadManager.exists(base));
		try {
			scene.initializeModel("document-cache-miss");
			scene.loadBase(database, base);
			scene.verifyBindings();
			assertTrue(scene.getXML().contains("<geom"));
			assertFalse(MobileBaseCadManager.exists(base));
			assertEquals(0, changes.get());
			base.setGitWalkingEngine(new String[]{"fixture", "fixture.groovy"});
			assertEquals("Configuration callback remains installed", 1, changes.get());
		} finally {
			scene.close();
			managerCache().remove(base);
		}
	}

	@Test
	public void existingManagerLookupFindsFollowerOwnersWithoutCreatingManagers() throws Exception {
		MobileBase owner = mock(MobileBase.class);
		MobileBase follower = new DocumentBase();
		MobileBase unknown = new DocumentBase();
		DHParameterKinematics chain = mock(DHParameterKinematics.class);
		DHLink link = mock(DHLink.class);
		when(owner.getAllDHChains()).thenReturn(new ArrayList<>(Collections.singletonList(chain)));
		when(chain.getNumberOfLinks()).thenReturn(1);
		when(chain.getDhLink(0)).thenReturn(link);
		when(link.getSlaveMobileBase()).thenReturn(follower);
		MobileBaseCadManager manager = mock(MobileBaseCadManager.class);
		managerCache().put(owner, manager);
		try {
			assertSame(manager, MobileBaseCadManager.getExisting(owner).get());
			assertSame(manager, MobileBaseCadManager.getExisting(follower).get());
			assertFalse(MobileBaseCadManager.getExisting(unknown).isPresent());
			assertFalse(MobileBaseCadManager.exists(follower));
			assertFalse(MobileBaseCadManager.exists(unknown));
		} finally {
			managerCache().remove(owner);
		}
	}

	@SuppressWarnings("unchecked")
	private static Map<MobileBase, MobileBaseCadManager> managerCache() throws Exception {
		Field field = MobileBaseCadManager.class.getDeclaredField("cadmap");
		field.setAccessible(true);
		return (Map<MobileBase, MobileBaseCadManager>) field.get(null);
	}
}
