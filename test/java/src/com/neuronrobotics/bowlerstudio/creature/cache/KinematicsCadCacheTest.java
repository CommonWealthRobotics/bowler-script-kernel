package com.neuronrobotics.bowlerstudio.creature.cache;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Stream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.neuronrobotics.sdk.addons.kinematics.DHLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.scene.paint.Color;
import javafx.scene.transform.Affine;

public class KinematicsCadCacheTest {
	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();
	private KinematicsCadCache cache;
	private File script;
	private TestLimb limb;
	private MobileBase base;

	/** Isolated frame fixture; no devices, database or kinematics solvers are needed. */
	private static class TestLimb extends DHParameterKinematics {
		private final List<DHLink> links = Arrays.asList(new DHLink(0, 0, 0, 0), new DHLink(0, 0, 0, 0));
		private String xml = "<limb/>";
		TestLimb() {
			setScriptingName("test-limb");
			setRootListener(new Affine());
			for (DHLink link : links)
				link.setListener(new Affine());
		}

		@Override
		public int getNumberOfLinks() {
			return links == null ? 0 : links.size();
		}

		@Override
		public DHLink getDhLink(int i) {
			return links.get(i);
		}

		@Override
		public String getXml() {
			return xml;
		}
	}

	@Before
	public void setup() throws Exception {
		cache = new KinematicsCadCache(temporary.getRoot().toPath());
		script = temporary.newFile("cad.groovy");
		Files.write(script.toPath(), "original".getBytes(StandardCharsets.UTF_8));
		limb = new TestLimb();
		base = new MobileBase();
		base.setRootListener(new Affine());
		base.getLegs().add(limb);
	}

	private CSG part(String name) {
		return new Cube(2).toCSG().setName(name);
	}

	private List<CSG> loaded(int index) {
		Optional<Map<File, CSG>> result = cache.load(script, limb, index, base);
		assertTrue(result.isPresent());
		return new ArrayList<>(result.get().values());
	}

	private Path manifest(int index) throws IOException {
		try (Stream<Path> files = Files.walk(temporary.getRoot().toPath())) {
			return files.filter(p -> p.getFileName().toString().equals("link-" + index + ".json")).findFirst().get();
		}
	}

	@Test
	public void directoryUsesScriptFilenameAndHashesOfSourceBytesAndLimbXml() throws Exception {
		CSG source = part("motor bracket");
		cache.store(script, limb, 0, base, Collections.singletonList(source));
		Path expected = temporary.getRoot().toPath().resolve("KinematicsCache").resolve(script.getName())
				.resolve(sha256(Files.readAllBytes(script.toPath())))
				.resolve(sha256(limb.getXml().getBytes(StandardCharsets.UTF_8)));
		assertEquals(expected.resolve("link-0.json"), manifest(0));
		Map<File, CSG> result = cache.load(script, limb, 0, base).get();
		assertEquals(1, result.size());
		File geometry = result.keySet().iterator().next();
		assertEquals(expected, geometry.toPath().getParent());
		assertTrue(geometry.getName().startsWith("link-0-0-motor_bracket-"));
		assertTrue(geometry.getName().endsWith(".3mf"));
	}

	@Test
	public void tetrahedralPartsCanBeLoadedFromCache() throws Exception {
		CSG source = new CSG(new double[]{0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1},
				new long[]{0, 2, 1, 0, 1, 3, 1, 2, 3, 0, 3, 2}, Color.CYAN).setName("tetrahedral spacer");
		assertEquals(4, source.getVertCount());
		cache.store(script, limb, 0, base, Collections.singletonList(source));
		CSG restored = loaded(0).get(0);
		assertEquals(source.getName(), restored.getName());
		assertEquals(4, restored.getVertCount());
		assertEquals(4, restored.getNumberOfTriangles());
		assertEquals(source.getMinX(), restored.getMinX(), 1e-8);
		assertEquals(source.getMaxZ(), restored.getMaxZ(), 1e-8);
	}

	private static String sha256(byte[] bytes) throws Exception {
		StringBuilder result = new StringBuilder();
		for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes))
			result.append(String.format(Locale.ROOT, "%02x", value & 255));
		return result.toString();
	}

	@Test
	public void realRoundTripPreservesLocalGeometryMetadataAndTypedProperties() throws Exception {
		CSG source = part("<&\" original").setColor(new Color(.12, .34, .56, .27)).setIsHole(true).setIsWireFrame(true);
		source.setManufacturing(incoming -> {
			throw new AssertionError("Writing display geometry must not invoke manufacturing");
		});
		source.getStorage().set("no-physics", true);
		source.getStorage().set("integer", 42);
		source.getStorage().set("long", Long.MAX_VALUE);
		source.getStorage().set("byte", (byte) 7);
		source.getStorage().set("short", (short) 8);
		source.getStorage().set("float", 1.25f);
		source.getStorage().set("double", 2.5d);
		source.getStorage().set("char", 'x');
		source.getStorage().set("strings", Arrays.asList("a", "b"));
		source.getStorage().set("set", new LinkedHashSet<>(Arrays.asList("b", "a")));
		source.getStorage().set("unsupported", new Object());
		cache.store(script, limb, 0, base, Collections.singletonList(source));
		CSG result = loaded(0).get(0);
		assertEquals(source.getName(), result.getName());
		assertEquals(source.getColor(), result.getColor());
		assertTrue(result.isHole());
		assertTrue(result.isWireFrame());
		assertFalse(result.hasManipulator());
		assertEquals(source.getMinX(), result.getMinX(), 1e-8);
		assertEquals(source.getMaxZ(), result.getMaxZ(), 1e-8);
		assertEquals(source.getTriangles().length, result.getTriangles().length);
		for (String key : Arrays.asList("no-physics", "integer", "long", "byte", "short", "float", "double", "char",
				"strings", "set"))
			assertEquals(source.getStorage().getValue(key), result.getStorage().getValue(key));
		assertFalse(result.getStorage().contains("unsupported"));
	}

	@Test
	public void rebindsRootPreviousCurrentOtherLimbAndFollowerFramesByIdentity() throws Exception {
		TestLimb other = new TestLimb();
		base.getLegs().add(other);
		MobileBase follower = new MobileBase();
		follower.setRootListener(new Affine());
		limb.getDhLink(0).setSlaveMobileBase(follower);
		List<CSG> parts = new ArrayList<>();
		List<Object> original = Arrays.asList(limb.getRootListener(), limb.getDhLink(0).getListener(),
				limb.getDhLink(1).getListener(), base.getRootListener(), other.getRootListener(),
				follower.getRootListener());
		for (Object frame : original) {
			((Affine) frame).setTx(123);
			parts.add(part("frame").setManipulator((Affine) frame));
		}
		cache.store(script, limb, 1, base, parts);
		limb = new TestLimb();
		other = new TestLimb();
		base.getLegs().clear();
		base.getLegs().add(limb);
		base.getLegs().add(other);
		base.setRootListener(new Affine());
		follower = new MobileBase();
		follower.setRootListener(new Affine());
		limb.getDhLink(0).setSlaveMobileBase(follower);
		List<Object> current = Arrays.asList(limb.getRootListener(), limb.getDhLink(0).getListener(),
				limb.getDhLink(1).getListener(), base.getRootListener(), other.getRootListener(),
				follower.getRootListener());
		List<CSG> result = loaded(1);
		for (int i = 0; i < result.size(); i++) {
			assertSame(current.get(i), result.get(i).getManipulator());
			assertNotSame(original.get(i), result.get(i).getManipulator());
			assertEquals(parts.get(i).getMinX(), result.get(i).getMinX(), 1e-8);
		}
	}

	@Test
	public void namesAreContextualUniqueSafeAndOrderedAcrossIndependentLinks() throws Exception {
		CSG a = part("../../<&");
		CSG b = part("../../<&");
		b.getStorage().set("kinematics-cache-name", "../named/context");
		cache.store(script, limb, 0, base, Arrays.asList(a, b, part("last")));
		cache.store(script, limb, 1, base, Collections.singletonList(part("other link")));
		Map<File, CSG> result = cache.load(script, limb, 0, base).get();
		assertEquals(3, result.size());
		int ordinal = 0;
		for (File file : result.keySet()) {
			assertTrue(file.getName().startsWith("link-0-" + ordinal++ + "-"));
			assertEquals(manifest(0).getParent(), file.toPath().getParent());
			assertFalse(file.getName().contains(".."));
		}
		assertEquals(Arrays.asList(a.getName(), b.getName(), "last"),
				Arrays.asList(loaded(0).get(0).getName(), loaded(0).get(1).getName(), loaded(0).get(2).getName()));
		assertEquals("other link", loaded(1).get(0).getName());
	}

	@Test
	public void invalidatesScriptBytesAndXmlButCapturedEntrySurvivesMutation() throws Exception {
		KinematicsCadCache.Entry entry = cache.entry(script, limb.getXml(), 0);
		limb.xml = "<changed/>";
		cache.store(entry, limb, base, Collections.singletonList(part("snapshot")));
		assertTrue(cache.load(entry, limb, base).isPresent());
		assertFalse(cache.load(script, limb, 0, base).isPresent());
		limb.xml = "<limb/>";
		assertTrue(cache.load(script, limb, 0, base).isPresent());
		Files.write(script.toPath(), "changed".getBytes(StandardCharsets.UTF_8));
		assertFalse(cache.load(script, limb, 0, base).isPresent());
	}

	@Test
	public void differentLimbNamesDoNotReuseScriptOwnedMetadata() throws Exception {
		cache.store(script, limb, 0, base, Collections.singletonList(part("named limb")));
		limb.setScriptingName("another-limb");
		assertFalse(cache.load(script, limb, 0, base).isPresent());
	}

	@Test
	public void emptyCompleteOutputIsNotMissingManifest() throws Exception {
		assertFalse(cache.load(script, limb, -1, base).isPresent());
		cache.store(script, limb, -1, base, Collections.emptyList());
		assertTrue(loaded(-1).isEmpty());
		Files.delete(manifest(-1));
		assertFalse(cache.load(script, limb, -1, base).isPresent());
	}

	@Test
	public void missingOrCorruptGeometryAndManifestCauseWholeLinkMiss() throws Exception {
		cache.store(script, limb, 0, base, Arrays.asList(part("first"), part("second")));
		File file = new ArrayList<>(cache.load(script, limb, 0, base).get().keySet()).get(1);
		Files.delete(file.toPath());
		assertFalse(cache.load(script, limb, 0, base).isPresent());
		cache.store(script, limb, 0, base, Arrays.asList(part("first"), part("second")));
		file = cache.load(script, limb, 0, base).get().keySet().iterator().next();
		Files.write(file.toPath(), "not a zip".getBytes(StandardCharsets.UTF_8));
		assertFalse(cache.load(script, limb, 0, base).isPresent());
		cache.store(script, limb, 0, base, Collections.emptyList());
		for (String malformed : Arrays.asList("{", "null", "{}", "{\"version\":1,\"linkIndex\":0}")) {
			Files.write(manifest(0), malformed.getBytes(StandardCharsets.UTF_8));
			assertFalse(cache.load(script, limb, 0, base).isPresent());
		}
	}

	@Test
	public void unsupportedFrameFailsWithoutReplacingPreviouslyCommittedLink() throws Exception {
		cache.store(script, limb, 0, base, Collections.singletonList(part("committed")));
		try {
			cache.store(script, limb, 0, base, Arrays.asList(part("staged"), part("bad").setManipulator(new Affine())));
			fail("Unregistered manipulator must not be flattened");
		} catch (IOException expected) {
			assertEquals("committed", loaded(0).get(0).getName());
		}
		cache.store(script, limb, 1, base,
				Collections.singletonList(part("root").setManipulator((Affine) limb.getRootListener())));
		limb.setRootListener(null);
		assertFalse(cache.load(script, limb, 1, base).isPresent());
	}
}
