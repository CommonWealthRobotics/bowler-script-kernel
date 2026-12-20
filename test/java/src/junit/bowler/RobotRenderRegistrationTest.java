package junit.bowler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.neuronrobotics.bowlerstudio.creature.MobileBaseCadManager;
import com.neuronrobotics.sdk.addons.kinematics.DHParameterKinematics;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import javafx.scene.transform.Affine;

public class RobotRenderRegistrationTest {
	@Test
	public void renderingMustNotRestoreRegistrationOverConcurrentBodyMove() throws Exception {
		GatedMobileBase base = new GatedMobileBase();
		TransformNR oldFrame = new TransformNR(10, 20, 30);
		TransformNR movedFrame = new TransformNR(110, -25, 65);
		base.setGlobalToFiducialTransform(oldFrame, false);
		base.setRootListener(new Affine());
		MobileBaseCadManager manager = mock(MobileBaseCadManager.class, CALLS_REAL_METHODS);
		Method update = MobileBaseCadManager.class.getDeclaredMethod("updateMobileBase", MobileBase.class,
				TransformNR.class, HashMap.class, HashMap.class);
		update.setAccessible(true);
		HashMap<Affine, TransformNR> renderedFrames = new HashMap<>();
		HashMap<DHParameterKinematics, double[]> joints = new HashMap<>();
		FutureTask<Void> render = new FutureTask<>(() -> {
			update.invoke(manager, base, oldFrame, renderedFrames, joints);
			return null;
		});
		Thread renderThread = new Thread(render, "registration-regression-render");
		base.renderThread = renderThread;
		renderThread.start();
		try {
			assertTrue("Renderer did not reach frame composition", base.readingRobotFrame.await(10, TimeUnit.SECONDS));
			base.setGlobalToFiducialTransform(movedFrame, false);
			assertPose(movedFrame, base.getFiducialToGlobalTransform());
			base.continueRendering.countDown();
			render.get(10, TimeUnit.SECONDS);
			assertTrue("Root render frame was not produced", renderedFrames.containsKey(base.getRootListener()));
			assertPose(movedFrame, base.getFiducialToGlobalTransform());
		} finally {
			base.continueRendering.countDown();
			renderThread.interrupt();
			renderThread.join(10000);
		}
	}

	private static void assertPose(TransformNR expected, TransformNR actual) {
		for (int row = 0; row < 4; row++) {
			for (int column = 0; column < 4; column++) {
				assertEquals("Body registration at [" + row + ", " + column + "]",
						expected.getMatrixTransform().get(row, column), actual.getMatrixTransform().get(row, column),
						0.000001);
			}
		}
	}

	private static class GatedMobileBase extends MobileBase {
		final CountDownLatch readingRobotFrame = new CountDownLatch(1);
		final CountDownLatch continueRendering = new CountDownLatch(1);
		Thread renderThread;

		@Override
		public TransformNR getRobotToFiducialTransform() {
			if (Thread.currentThread() == renderThread) {
				readingRobotFrame.countDown();
				try {
					if (!continueRendering.await(10, TimeUnit.SECONDS)) {
						throw new AssertionError("Body move did not release renderer");
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new AssertionError("Renderer interrupted while awaiting body move", e);
				}
			}
			return super.getRobotToFiducialTransform();
		}
	}
}
