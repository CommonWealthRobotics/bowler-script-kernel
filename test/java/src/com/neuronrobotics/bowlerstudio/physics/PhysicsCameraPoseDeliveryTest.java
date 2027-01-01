package com.neuronrobotics.bowlerstudio.physics;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.neuronrobotics.bowlerstudio.scripting.cadoodle.CaDoodleFile;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import eu.mihosoft.vrl.v3d.CSG;
import eu.mihosoft.vrl.v3d.Cube;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.transform.Affine;

public class PhysicsCameraPoseDeliveryTest {
	@BeforeClass
	public static void startFx() {
		new JFXPanel();
		Platform.setImplicitExit(false);
	}

	@Test
	public void publishesBaseFrameWithoutGeometryOffsetAndStopsPublishingAfterDeactivation() throws Exception {
		FutureTask<Void> task = new FutureTask<>(() -> {
			Affine root = new Affine();
			CSG part = new Cube(10).toCSG().toZMin().movez(1).setManipulator(root);
			MobileBase base = mock(MobileBase.class);
			when(base.getRootListener()).thenReturn(root);
			when(base.getAllDHChains()).thenReturn(new ArrayList<DHParameterKinematics>());
			CaDoodleFile file = mock(CaDoodleFile.class);
			when(file.getCurrentState()).thenReturn(Collections.singletonList(part));
			when(file.getMobileBases()).thenReturn(new ArrayList<>(Collections.singletonList(base)));
			CaDoodlePhysicsDisplay display = mock(CaDoodlePhysicsDisplay.class);
			CaDoodlePhysicsManager.Scene scene = new CaDoodlePhysicsManager.Scene(file, null, display);
			try {
				String name = scene.getMujocoName(base);
				scene.registerAnimation(part, name, new TransformNR(4, 5, 6));
				scene.activate();
				TransformNR pose = new TransformNR(10, 20, 30);
				scene.animateBody(name, pose);
				ArgumentCaptor<TransformNR> received = ArgumentCaptor.forClass(TransformNR.class);
				verify(display).updateBasePose(eq(base), received.capture());
				assertNotSame(pose, received.getValue());
				assertEquals(10, received.getValue().getX(), 1e-9);
				assertEquals(20, received.getValue().getY(), 1e-9);
				assertEquals(30, received.getValue().getZ(), 1e-9);
				assertEquals(14, root.getTx(), 1e-9);
				scene.animateBody("unrelated", pose);
				scene.deactivate();
				scene.animateBody(name, new TransformNR(100, 200, 300));
				verify(display, times(1)).updateBasePose(any(), any());
			} finally {
				scene.deactivate();
				scene.restore();
				scene.close();
			}
			return null;
		});
		Platform.runLater(task);
		task.get(10, TimeUnit.SECONDS);
	}
}
