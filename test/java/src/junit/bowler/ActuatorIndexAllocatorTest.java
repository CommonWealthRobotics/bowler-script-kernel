package junit.bowler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.neuronrobotics.bowlerstudio.creature.ActuatorIndexAllocator;
import com.neuronrobotics.bowlerstudio.creature.ControllerOption;
import com.neuronrobotics.bowlerstudio.creature.LimbOption;
import com.neuronrobotics.bowlerstudio.creature.LimbType;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseBuilder;
import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.LinkConfiguration;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleOperation;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotController;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.AddRobotLimb;
import com.neuronrobotics.bowlerstudio.scripting.cadoodle.robot.RobotResourceUnavailible;

public class ActuatorIndexAllocatorTest {
	private static final Gson GSON = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();

	@Test
	public void fillsEachLimbAndSpillsOntoNextController() throws Exception {
		AddRobotController first = controller("first", "servoChannels:3");
		AddRobotController second = controller("second", "servoChannels:3");
		AddRobotLimb a = limb("a", "servoChannels:2");
		AddRobotLimb b = limb("b", "servoChannels:3");
		ActuatorIndexAllocator allocator = allocator(first, second, a, b);
		allocator.allocate(a, 2);
		allocator.allocate(b, 3);
		assertEquals(Arrays.asList(0, 1), a.getActuatorIndexOrder());
		assertEquals(Arrays.asList(2, 0, 1), b.getActuatorIndexOrder());
		assertEquals("first", b.getActuatorAssignments().get(0).getDeviceScriptingName());
		assertEquals("second", b.getActuatorAssignments().get(1).getDeviceScriptingName());
	}

	@Test
	public void preservesSparseSavedIndicesAndReservesLaterLimbsBeforeNewOnes() throws Exception {
		AddRobotController controller = controller("controller", "servoChannels:8");
		AddRobotLimb fresh = limb("fresh", "servoChannels:3");
		AddRobotLimb saved = limb("saved", "servoChannels:2", 7, 1);
		ActuatorIndexAllocator allocator = allocator(controller, fresh, saved);
		allocator.allocate(fresh, 3);
		allocator.allocate(saved, 2);
		assertEquals(Arrays.asList(0, 2, 3), fresh.getActuatorIndexOrder());
		assertEquals(Arrays.asList(7, 1), saved.getActuatorIndexOrder());
	}

	@Test
	public void savedAssignmentsSurviveReloadWithoutTakingAnotherControllersChannel() throws Exception {
		AddRobotController first = controller("first", "servoChannels:1");
		AddRobotController second = controller("second", "servoChannels:2");
		AddRobotLimb removed = limb("removed", "servoChannels:1");
		AddRobotLimb saved = limb("saved", "servoChannels:1");
		ActuatorIndexAllocator allocator = allocator(first, second, removed, saved);
		allocator.allocate(removed, 1);
		allocator.allocate(saved, 1);
		saved = GSON.fromJson(GSON.toJson(saved), AddRobotLimb.class);
		AddRobotLimb fresh = limb("fresh", "servoChannels:1");
		allocator = allocator(first, second, saved, fresh);
		allocator.allocate(saved, 1);
		allocator.allocate(fresh, 1);
		assertEquals(Arrays.asList(0), saved.getActuatorIndexOrder());
		assertEquals("second", saved.getActuatorAssignments().get(0).getDeviceScriptingName());
		assertEquals(Arrays.asList(0), fresh.getActuatorIndexOrder());
		assertEquals("first", fresh.getActuatorAssignments().get(0).getDeviceScriptingName());
	}

	@Test
	public void incompleteSavedArrayIsCompletedAndRepeatedBuildIsStable() throws Exception {
		AddRobotController controller = controller("controller", "servoChannels:4");
		AddRobotLimb limb = limb("limb", "servoChannels:3", 2);
		ActuatorIndexAllocator allocator = allocator(controller, limb);
		allocator.allocate(limb, 3);
		assertEquals(Arrays.asList(2, 0, 1), limb.getActuatorIndexOrder());
		allocator.allocate(limb, 3);
		allocator(controller, limb).allocate(limb, 3);
		assertEquals(Arrays.asList(2, 0, 1), limb.getActuatorIndexOrder());
		assertEquals(3, limb.getActuatorAssignments().size());
	}

	@Test
	public void failedLimbDoesNotConsumeChannelsOrAppendPartialIndices() throws Exception {
		AddRobotController controller = controller("controller", "servoChannels:3");
		AddRobotLimb tooLarge = limb("large", "servoChannels:4", 2);
		AddRobotLimb fits = limb("fits", "servoChannels:2");
		ActuatorIndexAllocator allocator = allocator(controller, tooLarge, fits);
		try {
			allocator.allocate(tooLarge, 4);
			fail("Expected insufficient capacity");
		} catch (RobotResourceUnavailible expected) {
			assertEquals(Arrays.asList(2), tooLarge.getActuatorIndexOrder());
			assertTrue(tooLarge.getActuatorAssignments().isEmpty());
		}
		allocator.allocate(fits, 2);
		assertEquals(Arrays.asList(0, 1), fits.getActuatorIndexOrder());
	}

	@Test
	public void skipsIncompatibleControllerAndTracksFeatureNamespaces() throws Exception {
		AddRobotController first = controller("first", "motorChannels:2");
		AddRobotController second = controller("second", "servoChannels:2,motorChannels:2");
		AddRobotLimb limb = limb("limb", "servoChannels:2");
		allocator(first, second, limb).allocate(limb, 2);
		assertEquals(Arrays.asList(0, 1), limb.getActuatorIndexOrder());
		assertEquals("second", limb.getActuatorAssignments().get(0).getDeviceScriptingName());
		assertEquals(ActuatorIndexAllocator.Feature.servoChannels, limb.getActuatorAssignments().get(0).getFeature());
	}

	@Test
	public void rejectsInvalidSavedChannelsRatherThanRenumbering() throws Exception {
		for (List<Integer> invalid : Arrays.asList(Arrays.asList(-1), Arrays.asList(3), Arrays.asList(0, 0))) {
			AddRobotController controller = controller("controller", "servoChannels:3");
			AddRobotLimb limb = limb("limb", "servoChannels:2");
			limb.setActuatorIndexOrder(new ArrayList<>(invalid));
			try {
				allocator(controller, limb);
				fail("Expected invalid saved channel");
			} catch (RobotResourceUnavailible expected) {
				assertEquals(invalid, limb.getActuatorIndexOrder());
			}
		}
	}

	@Test
	public void explicitSavedAssignmentsTakePriorityOverLegacyInference() throws Exception {
		AddRobotController first = controller("first", "servoChannels:1");
		AddRobotController second = controller("second", "servoChannels:1");
		AddRobotLimb explicit = limb("explicit", "servoChannels:1");
		allocator(first, second, explicit).allocate(explicit, 1);
		AddRobotLimb legacy = limb("legacy", "servoChannels:1", 0);
		ActuatorIndexAllocator allocator = allocator(first, second, legacy, explicit);
		allocator.allocate(legacy, 1);
		allocator.allocate(explicit, 1);
		assertEquals("first", explicit.getActuatorAssignments().get(0).getDeviceScriptingName());
		assertEquals("second", legacy.getActuatorAssignments().get(0).getDeviceScriptingName());
		assertEquals(Arrays.asList(0), legacy.getActuatorIndexOrder());
	}

	@Test
	public void laterControllerCannotSupplyAnEarlierLimb() throws Exception {
		AddRobotLimb limb = limb("limb", "servoChannels:1");
		ActuatorIndexAllocator allocator = allocator(limb, controller("later", "servoChannels:1"));
		try {
			allocator.allocate(limb, 1);
			fail("Expected unavailable controller");
		} catch (RobotResourceUnavailible expected) {
			assertTrue(limb.getActuatorIndexOrder().isEmpty());
			assertTrue(limb.getActuatorAssignments().isEmpty());
		}
	}

	@Test
	public void builderPopulatesEveryLimbAndAppliesIndicesToLinkConfigurations() throws Exception {
		MobileBase base = mock(MobileBase.class);
		when(base.getGitSelfSource()).thenReturn(new String[] { "offline", "robot.xml" });
		when(base.isAvailable()).thenReturn(true);
		ArrayList<DHParameterKinematics> appendages = new ArrayList<>();
		when(base.getAppendages()).thenReturn(appendages);
		when(base.getLegs()).thenReturn(new ArrayList<>());
		when(base.getSteerable()).thenReturn(new ArrayList<>());
		when(base.getDrivable()).thenReturn(new ArrayList<>());
		MobileBaseCadManager renderer = mock(MobileBaseCadManager.class);
		RuntimeException rendered = new RuntimeException("Stop before git export");
		doThrow(rendered).when(renderer).render();
		MobileBaseBuilder builder = new MobileBaseBuilder(null, base) {
			@Override
			public MobileBaseCadManager getCadManager() {
				return renderer;
			}
		};
		AddRobotController first = controller("first", "servoChannels:3");
		AddRobotController second = controller("second", "servoChannels:3");
		builder.addController(first);
		builder.addController(second);
		AddRobotLimb a = limb("a", "servoChannels:2");
		AddRobotLimb b = limb("b", "servoChannels:3");
		for (AddRobotLimb limb : Arrays.asList(a, b)) {
			int links = limb == a ? 2 : 3;
			LimbOption option = mock(LimbOption.class);
			when(option.getConsumes()).thenReturn(limb.getLimbOption().getConsumes());
			when(option.getProvides()).thenReturn(limb.getLimbOption().getProvides());
			when(option.getType()).thenReturn(LimbType.arm);
			DHParameterKinematics kin = mock(DHParameterKinematics.class);
			when(kin.getNumberOfLinks()).thenReturn(links);
			when(kin.getRobotToFiducialTransform()).thenReturn(new TransformNR());
			for (int i = 0; i < links; i++)
				when(kin.getLinkConfiguration(i)).thenReturn(new LinkConfiguration());
			when(option.getDefaultDHPKinematics(null, limb.getName())).thenReturn(kin);
			limb.setLimb(option);
			builder.addLimb(limb, true);
		}
		try {
			builder.build(null);
			fail("Expected render boundary");
		} catch (RuntimeException failure) {
			if (failure != rendered)
				throw failure;
		}
		assertEquals(2, appendages.size());
		assertEquals(Arrays.asList(0, 1), a.getActuatorIndexOrder());
		assertEquals(Arrays.asList(2, 0, 1), b.getActuatorIndexOrder());
		for (AddRobotLimb limb : Arrays.asList(a, b))
			for (int i = 0; i < limb.getActuatorIndexOrder().size(); i++) {
				assertEquals(limb.getActuatorIndexOrder().get(i).intValue(),
						limb.getKinematics().getLinkConfiguration(i).getHardwareIndex());
				assertEquals(limb.getActuatorAssignments().get(i).getDeviceScriptingName(),
						limb.getKinematics().getLinkConfiguration(i).getDeviceScriptingName());
			}		assertEquals("first", b.getKinematics().getLinkConfiguration(0).getDeviceScriptingName());
		assertEquals("second", b.getKinematics().getLinkConfiguration(1).getDeviceScriptingName());
		assertEquals("second", b.getKinematics().getLinkConfiguration(2).getDeviceScriptingName());
		when(base.getLimbByName(a.getName())).thenReturn(a.getKinematics());
		when(base.getLimbByName(b.getName())).thenReturn(b.getKinematics());
		a.setActuatorIndexOrder(new ArrayList<>(Arrays.asList(1, 0)));
		try {
			builder.build(null);
			fail("Expected render boundary");
		} catch (RuntimeException failure) {
			if (failure != rendered)
				throw failure;
		}
		assertEquals(2, appendages.size());
		assertEquals(1, a.getKinematics().getLinkConfiguration(0).getHardwareIndex());
		assertEquals(0, a.getKinematics().getLinkConfiguration(1).getHardwareIndex());
		assertEquals("first", a.getKinematics().getLinkConfiguration(0).getDeviceScriptingName());
	}


	private static ActuatorIndexAllocator allocator(CaDoodleOperation... operations) throws Exception {
		return new ActuatorIndexAllocator(Arrays.asList(operations));
	}

	private static AddRobotController controller(String name, String provides) {
		AddRobotController controller = GSON.fromJson("{name:\"" + name + "\"}", AddRobotController.class).setController(
				GSON.fromJson("{linkDeviceName:\"shared-catalog-name\",provides:{" + provides + "},consumes:{},vitaminType:[],vitaminSize:[],vitaminPose:[]}", ControllerOption.class));
		return controller;
	}

	private static AddRobotLimb limb(String name, String consumes, Integer... indices) {
		AddRobotLimb limb = GSON.fromJson("{name:\"" + name + "\"}", AddRobotLimb.class).setLimb(
				GSON.fromJson("{consumes:{" + consumes + "},provides:{}}", LimbOption.class));
		limb.setActuatorIndexOrder(new ArrayList<>(Arrays.asList(indices)));
		return limb;
	}
}
