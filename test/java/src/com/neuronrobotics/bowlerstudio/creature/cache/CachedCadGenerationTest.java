package com.neuronrobotics.bowlerstudio.creature.cache;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.neuronrobotics.bowlerstudio.creature.ICachedCadGenerator;
import com.neuronrobotics.bowlerstudio.creature.IgenerateCad;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.scene.transform.Affine;

public class CachedCadGenerationTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	@Test
	public void hitPassesFilesAndFreshlyBoundPartsToScriptWithoutBuildingMeshes() throws Exception {
		File script = script();
		KinematicsCadCache cache = new KinematicsCadCache(temporary.getRoot().toPath());
		CachedCadGeneration generation = new CachedCadGeneration(cache);
		AtomicInteger builds = new AtomicInteger();
		AtomicInteger restores = new AtomicInteger();
		ICachedCadGenerator generator = (limb, index, cached) -> {
			ArrayList<CSG> parts;
			if (cached.isEmpty()) {
				builds.incrementAndGet();
				parts = new ArrayList<>(Arrays.asList(new Cube(3).toCSG().setName("green linkage"),
						new Cube(1).toCSG().setName("passive screw")));
				for (CSG part : parts)
					part.setManipulator((Affine) limb.getDhLink(index).getListener());
			} else {
				restores.incrementAndGet();
				for (Map.Entry<File, CSG> entry : cached.entrySet()) {
					assertTrue(entry.getKey().isFile());
					assertTrue(entry.getKey().getName().endsWith(".3mf"));
				}
				parts = new ArrayList<>(cached.values());
			}
			for (CSG part : parts)
				part.setManufacturing(incoming -> incoming);
			return parts;
		};
		DHParameterKinematics original = limb("<limb/>");
		ArrayList<CSG> cold = generation.generate(generator, script, original, 0, base(original));
		DHParameterKinematics replacement = limb("<limb/>");
		ArrayList<CSG> warm = generation.generate(generator, script, replacement, 0, base(replacement));
		assertEquals(1, builds.get());
		assertEquals(1, restores.get());
		assertEquals(2, warm.size());
		for (int i = 0; i < warm.size(); i++) {
			assertEquals(cold.get(i).getName(), warm.get(i).getName());
			assertSame(warm.get(i), warm.get(i).prepForManufacturing());
			assertSame(replacement.getDhLink(0).getListener(), warm.get(i).getManipulator());
			assertNotSame(cold.get(i), warm.get(i));
		}
		Affine moved = (Affine) replacement.getDhLink(0).getListener();
		moved.setTx(42);
		assertEquals(42, warm.get(1).getManipulator().getTx(), 0);
	}

	@Test
	public void legacyGeneratorIsNeverReplacedByBareCachedMeshes() throws Exception {
		IgenerateCad generator = mock(IgenerateCad.class);
		ArrayList<CSG> parts = new ArrayList<>(Collections.singletonList(new Cube(1).toCSG()));
		DHParameterKinematics limb = limb("<limb/>");
		when(generator.generateCad(limb, 0)).thenReturn(parts);
		CachedCadGeneration generation = new CachedCadGeneration(new KinematicsCadCache(temporary.getRoot().toPath()));
		File script = script();
		assertSame(parts, generation.generate(generator, script, limb, 0, base(limb)));
		assertSame(parts, generation.generate(generator, script, limb, 0, base(limb)));
		verify(generator, times(2)).generateCad(limb, 0);
		assertFalse(new File(temporary.getRoot(), "KinematicsCache").exists());
	}

	@Test
	public void sourceAndXmlEditsMissWhileUnchangedInputHits() throws Exception {
		File script = script();
		DHParameterKinematics limb = limb("<limb/>");
		MobileBase base = base(limb);
		AtomicInteger builds = new AtomicInteger();
		ICachedCadGenerator generator = counting(builds);
		CachedCadGeneration generation = new CachedCadGeneration(new KinematicsCadCache(temporary.getRoot().toPath()));
		generation.generate(generator, script, limb, 0, base);
		generation.generate(generator, script, limb, 0, base);
		assertEquals(1, builds.get());
		Files.write(script.toPath(), "changed source".getBytes(StandardCharsets.UTF_8));
		generation.generate(generator, script, limb, 0, base);
		when(limb.getXml()).thenReturn("<limb dh='changed'/>");
		generation.generate(generator, script, limb, 0, base);
		assertEquals(3, builds.get());
	}

	@Test
	public void snapshotsInputXmlBeforeScriptChangesVitaminConfiguration() throws Exception {
		File script = script();
		DHParameterKinematics limb = limb("before vitamins");
		MobileBase base = base(limb);
		AtomicInteger builds = new AtomicInteger();
		ICachedCadGenerator generator = (chain, index, cached) -> {
			when(chain.getXml()).thenReturn("after vitamins");
			if (!cached.isEmpty())
				return new ArrayList<>(cached.values());
			builds.incrementAndGet();
			return new ArrayList<>(Collections.singletonList(new Cube(2).toCSG()));
		};
		CachedCadGeneration generation = new CachedCadGeneration(new KinematicsCadCache(temporary.getRoot().toPath()));
		generation.generate(generator, script, limb, 0, base);
		when(limb.getXml()).thenReturn("before vitamins");
		generation.generate(generator, script, limb, 0, base);
		assertEquals(1, builds.get());
	}

	@Test
	public void missingGeometryRegeneratesTheLinkAndRepairsItsCache() throws Exception {
		File script = script();
		DHParameterKinematics limb = limb("<limb/>");
		MobileBase base = base(limb);
		AtomicInteger builds = new AtomicInteger();
		ICachedCadGenerator generator = counting(builds);
		KinematicsCadCache cache = new KinematicsCadCache(temporary.getRoot().toPath());
		CachedCadGeneration generation = new CachedCadGeneration(cache);
		generation.generate(generator, script, limb, 0, base);
		File geometry = cache.load(script, limb, 0, base).get().keySet().iterator().next();
		Files.delete(geometry.toPath());
		assertEquals(1, generation.generate(generator, script, limb, 0, base).size());
		assertEquals(2, builds.get());
		assertEquals(1, generation.generate(generator, script, limb, 0, base).size());
		assertEquals(2, builds.get());
		assertTrue(cache.load(script, limb, 0, base).isPresent());
	}

	@Test
	public void unresolvedScriptGeneratesNormallyWithoutCreatingACache() throws Exception {
		DHParameterKinematics limb = limb("<limb/>");
		AtomicInteger builds = new AtomicInteger();
		CachedCadGeneration generation = new CachedCadGeneration(new KinematicsCadCache(temporary.getRoot().toPath()));
		File missing = new File(temporary.getRoot(), "missing.groovy");
		assertEquals(1, generation.generate(counting(builds), missing, limb, 0, base(limb)).size());
		assertEquals(1, builds.get());
		assertFalse(new File(temporary.getRoot(), "KinematicsCache").exists());
	}

	@Test
	public void cacheWriteFailureStillReturnsGeneratedGeometry() throws Exception {
		File blocker = temporary.newFile("not-a-directory");
		AtomicInteger builds = new AtomicInteger();
		DHParameterKinematics limb = limb("<limb/>");
		CachedCadGeneration generation = new CachedCadGeneration(new KinematicsCadCache(blocker.toPath()));
		assertEquals(1, generation.generate(counting(builds), script(), limb, 0, base(limb)).size());
		assertEquals(1, builds.get());
	}

	@Test
	public void hookErrorsPropagateInsteadOfBeingCachedOrRegenerated() throws Exception {
		File script = script();
		DHParameterKinematics limb = limb("<limb/>");
		MobileBase base = base(limb);
		CachedCadGeneration generation = new CachedCadGeneration(new KinematicsCadCache(temporary.getRoot().toPath()));
		generation.generate(counting(new AtomicInteger()), script, limb, 0, base);
		IllegalStateException failure = new IllegalStateException("hook failed");
		try {
			generation.generate((ICachedCadGenerator) (chain, index, cached) -> {
				assertFalse(cached.isEmpty());
				throw failure;
			}, script, limb, 0, base);
			fail("Expected hook failure");
		} catch (IllegalStateException actual) {
			assertSame(failure, actual);
		}
	}

	private ICachedCadGenerator counting(AtomicInteger builds) {
		return (limb, index, cached) -> {
			if (!cached.isEmpty())
				return new ArrayList<>(cached.values());
			builds.incrementAndGet();
			return new ArrayList<>(Collections.singletonList(new Cube(2).toCSG().setName("link")));
		};
	}

	private File script() throws Exception {
		File script = temporary.newFile("ThreeDPrintCad.groovy");
		Files.write(script.toPath(), "script source".getBytes(StandardCharsets.UTF_8));
		return script;
	}

	private DHParameterKinematics limb(String xml) {
		DHParameterKinematics limb = mock(DHParameterKinematics.class);
		when(limb.getXml()).thenReturn(xml);
		when(limb.getNumberOfLinks()).thenReturn(1);
		when(limb.getRootListener()).thenReturn(new Affine());
		DHLink link = mock(DHLink.class);
		when(link.getListener()).thenReturn(new Affine());
		when(limb.getDhLink(0)).thenReturn(link);
		return limb;
	}

	private MobileBase base(DHParameterKinematics limb) {
		MobileBase base = mock(MobileBase.class);
		when(base.getRootListener()).thenReturn(new Affine());
		when(base.getAllDHChains()).thenReturn(new ArrayList<>(Collections.singletonList(limb)));
		return base;
	}
}
