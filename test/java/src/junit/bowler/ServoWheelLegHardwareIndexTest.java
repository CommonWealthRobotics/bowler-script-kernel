package junit.bowler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Element;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.google.gson.JsonObject;
import com.neuronrobotics.bowlerstudio.creature.ControllerFeatures;
import com.neuronrobotics.bowlerstudio.creature.LimbOption;
import com.neuronrobotics.bowlerstudio.creature.LimbType;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb;
import com.neuronrobotics.sdk.addons.kinematics.AbstractLink;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.PidRotoryLink;
import com.neuronrobotics.sdk.pid.GenericPIDDevice;
import com.neuronrobotics.sdk.pid.PIDChannel;

import eu.mihosoft.vrl.v3d.parametrics.CSGDatabaseInstance;

/** Real kinematics and XML from the loaded servo wheel/Mg92b leg example; no CAD or remote scripts. */
public class ServoWheelLegHardwareIndexTest {
	private static final File FIXTURE = new File("testStepFiles/servo-wheel-leg-channels");
	private static final Gson GSON = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();

	@Test
	public void newlyAddedWheelAndLegHaveUniqueConfiguredHardwareIndices() throws Exception {
		exercise(false, false);
	}

	@Test
	public void savedWheelAndLegHaveUniqueConfiguredHardwareIndices() throws Exception {
		exercise(true, false);
	}

	@Test
	public void newlyAddedWheelAndLegHaveUniqueLiveHardwareChannels() throws Exception {
		exercise(false, true);
	}

	@Test
	public void savedWheelAndLegHaveUniqueLiveHardwareChannels() throws Exception {
		exercise(true, true);
	}

	@Test
	public void eighthServoUsesLastChannelDespitePowerShortfallAndNinthIsRejected() throws Exception {
		String json = new String(Files.readAllBytes(new File(FIXTURE, "operations.json").toPath()),
				StandardCharsets.UTF_8);
		JsonArray operations = new JsonParser().parse(json).getAsJsonArray();
		AddRobotController controller = GSON.fromJson(operations.get(0).getAsJsonObject().get("data"),
				AddRobotController.class);
		MobileBase base = new MobileBase();
		base.setGitSelfSource(new String[] { "offline", "robot.xml" });
		MobileBaseCadManager renderer = mock(MobileBaseCadManager.class);
		RuntimeException renderBoundary = new RuntimeException("Stop before rendering and git export");
		doThrow(renderBoundary).when(renderer).render();
		MobileBaseBuilder builder = new MobileBaseBuilder(null, base) {
			@Override
			public MobileBaseCadManager getCadManager() {
				return renderer;
			}
		};
		ArrayList<DHParameterKinematics> created = new ArrayList<>();
		builder.addController(controller);
		try {
			int[] templates = { 1, 2, 2, 1 };
			int expectedIndex = 0;
			Set<Integer> channels = new HashSet<>();
			for (int i = 0; i < templates.length; i++) {
				JsonObject data = new JsonParser().parse(
						operations.get(templates[i]).getAsJsonObject().get("data").toString()).getAsJsonObject();
				data.addProperty("name", "limb-" + i);
				data.remove("actuatorIndexOrder");
				data.remove("actuatorAssignments");
				AddRobotLimb limb = GSON.fromJson(data, AddRobotLimb.class);
				if (i == 3) {
					assertEquals(1, builder.getCapibilities().getServoChannels());
					assertEquals(0.60, builder.getCapibilities().getBatteryPeakWatts(), 1e-9);
					assertTrue(builder.checkOptionSupported(limb.getLimbOption()));
				}
				builder.addLimb(limb);
				useLocalTemplate(limb, created);
				buildUntilRender(builder, renderBoundary);
				DHParameterKinematics kin = base.getLimbByName(limb.getName());
				assertNotNull(kin);
				for (int link = 0; link < kin.getNumberOfLinks(); link++) {
					PIDChannel channel = ((PidRotoryLink) kin.getAbstractLink(link)).getPIDChannel();
					assertEquals(expectedIndex++, channel.getGroup());
					assertEquals(kin.getLinkConfiguration(link).getHardwareIndex(), channel.getGroup());
					assertTrue(channels.add(channel.getGroup()));
				}
			}
			assertEquals(8, channels.size());
			assertTrue(channels.contains(7));
			assertEquals(0, builder.getCapibilities().getServoChannels());
			AddRobotLimb ninth = GSON.fromJson(operations.get(1).getAsJsonObject().get("data"), AddRobotLimb.class);
			try {
				builder.addLimb(ninth);
				fail("Expected ninth servo to exceed channel capacity");
			} catch (RuntimeException expected) {
				assertEquals(4, builder.getLimbs().size());
			}
		} finally {
			for (DHParameterKinematics limb : created)
				limb.disconnect();
			base.disconnect();
		}
	}

	private void exercise(boolean savedAssignments, boolean inspectLiveChannels) throws Exception {
		String json = new String(Files.readAllBytes(new File(FIXTURE, "operations.json").toPath()),
				StandardCharsets.UTF_8);
		JsonArray operations = new JsonParser().parse(json).getAsJsonArray();
		AddRobotController controller = GSON.fromJson(operations.get(0).getAsJsonObject().get("data"),
				AddRobotController.class);
		AddRobotLimb wheel = GSON.fromJson(operations.get(1).getAsJsonObject().get("data"), AddRobotLimb.class);
		AddRobotLimb leg = GSON.fromJson(operations.get(2).getAsJsonObject().get("data"), AddRobotLimb.class);
		ArrayList<DHParameterKinematics> created = new ArrayList<>();
		for (AddRobotLimb limb : Arrays.asList(wheel, leg)) {
			if (!savedAssignments) {
				limb.setActuatorIndexOrder(new ArrayList<>());
				limb.setActuatorAssignments(new ArrayList<>());
			}
			useLocalTemplate(limb, created);
		}

		MobileBase base = new MobileBase();
		base.setGitSelfSource(new String[] { "offline", "robot.xml" });
		MobileBaseCadManager renderer = mock(MobileBaseCadManager.class);
		RuntimeException renderBoundary = new RuntimeException("Stop before rendering and git export");
		doThrow(renderBoundary).when(renderer).render();
		MobileBaseBuilder builder = new MobileBaseBuilder(null, base) {
			@Override
			public MobileBaseCadManager getCadManager() {
				return renderer;
			}
		};
		try {
			builder.addController(controller);
			builder.addLimb(wheel, true);
			buildUntilRender(builder, renderBoundary);
			assertEquals(1, base.getLimbByName(wheel.getName()).getNumberOfLinks());
			builder.addLimb(leg, true);
			buildUntilRender(builder, renderBoundary);
			assertEquals(3, base.getLimbByName(leg.getName()).getNumberOfLinks());
			assertUniqueIndices(base, controller.getName(), wheel, leg, inspectLiveChannels);
			ArrayList<AbstractLink> linksBeforeRebuild = new ArrayList<>();
			for (DHParameterKinematics limb : created)
				for (int i = 0; i < limb.getNumberOfLinks(); i++)
					linksBeforeRebuild.add(limb.getAbstractLink(i));
			buildUntilRender(builder, renderBoundary);
			assertUniqueIndices(base, controller.getName(), wheel, leg, inspectLiveChannels);
			int linkIndex = 0;
			for (DHParameterKinematics limb : created)
				for (int i = 0; i < limb.getNumberOfLinks(); i++)
					assertSame("Unchanged assignments should retain their live links",
							linksBeforeRebuild.get(linkIndex++), limb.getAbstractLink(i));
			leg.setActuatorIndexOrder(new ArrayList<>(Arrays.asList(3, 2, 1)));
			buildUntilRender(builder, renderBoundary);
			assertUniqueIndices(base, controller.getName(), wheel, leg, inspectLiveChannels);
		} finally {
			for (DHParameterKinematics limb : created)
				limb.disconnect();
			base.disconnect();
		}
	}

	private static void assertUniqueIndices(MobileBase base, String controllerName, AddRobotLimb wheel,
			AddRobotLimb leg, boolean inspectLiveChannels) {
		Set<Integer> configuredIndices = new HashSet<>();
		Set<Integer> liveIndices = new HashSet<>();
		for (AddRobotLimb operation : Arrays.asList(wheel, leg)) {
			DHParameterKinematics limb = base.getLimbByName(operation.getName());
			assertNotNull(limb);
			for (int i = 0; i < limb.getNumberOfLinks(); i++) {
				LinkConfiguration configuration = limb.getLinkConfiguration(i);
				String context = operation.getLimbOption().getType() + " link " + i + " (" + configuration.getName() + ")";
				assertEquals(context, controllerName, configuration.getDeviceScriptingName());
				assertTrue("Duplicate configured hardware index " + configuration.getHardwareIndex() + " at " + context,
						configuredIndices.add(configuration.getHardwareIndex()));
				if (inspectLiveChannels) {
					PIDChannel channel = ((PidRotoryLink) limb.getAbstractLink(i)).getPIDChannel();
					assertTrue("Duplicate live hardware index " + channel.getGroup() + " at " + context,
							liveIndices.add(channel.getGroup()));
					assertEquals("Live hardware index differs from configuration at " + context,
							configuration.getHardwareIndex(), channel.getGroup());
					assertEquals("Live hardware device differs from configuration at " + context,
							controllerName, ((GenericPIDDevice) channel.getPid()).getScriptingName());
				}
			}
		}
		assertEquals(new HashSet<>(Arrays.asList(0, 1, 2, 3)), configuredIndices);
	}

	private static void buildUntilRender(MobileBaseBuilder builder, RuntimeException renderBoundary) throws Exception {
		try {
			builder.build(null);
			fail("Expected render boundary");
		} catch (RuntimeException failure) {
			if (failure != renderBoundary)
				throw failure;
		}
	}

	private static void useLocalTemplate(AddRobotLimb operation, ArrayList<DHParameterKinematics> created)
			throws Exception {
		LimbOption original = operation.getLimbOption();
		Element template = (Element) DocumentBuilderFactory.newInstance().newDocumentBuilder()
				.parse(new File(FIXTURE, original.getSourceFile())).getElementsByTagName("appendage").item(0);
		operation.setLimb(new LimbOption() {
			@Override
			public LimbType getType() {
				return original.getType();
			}

			@Override
			public ControllerFeatures getConsumes() {
				return original.getConsumes();
			}

			@Override
			public ControllerFeatures getProvides() {
				return original.getProvides();
			}

			@Override
			public DHParameterKinematics getDefaultDHPKinematics(CSGDatabaseInstance db, String name) {
				DHParameterKinematics limb = new DHParameterKinematics(null, (Element) template.cloneNode(true));
				limb.setScriptingName(name);
				created.add(limb);
				return limb;
			}
		});
	}
}
