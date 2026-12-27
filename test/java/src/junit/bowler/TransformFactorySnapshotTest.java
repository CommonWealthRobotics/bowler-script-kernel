package junit.bowler;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.neuronrobotics.bowlerstudio.physics.TransformFactory;
import com.neuronrobotics.sdk.addons.kinematics.math.RotationNR;
import com.neuronrobotics.sdk.addons.kinematics.math.TransformNR;

import javafx.scene.transform.Affine;

public class TransformFactorySnapshotTest {
	private static final double EPS = 0.000001;

	@Test
	public void propertyListenersObserveTheCompletePose() {
		Affine affine = new Affine();
		TransformNR pose = new TransformNR(11, 22, 33, new RotationNR(0, 180, 0));
		List<TransformNR> snapshots = new ArrayList<>();
		List<Throwable> failures = new ArrayList<>();
		affine.mxxProperty().addListener(observable -> {
			try {
				snapshots.add(TransformFactory.affineToNr(affine));
			} catch (Throwable failure) {
				failures.add(failure);
			}
		});
		assertSame(affine, TransformFactory.nrToAffine(pose, affine));
		assertTrue("A property listener saw an invalid pose: " + failures, failures.isEmpty());
		assertFalse("The changed rotation must notify its listener", snapshots.isEmpty());
		for (TransformNR snapshot : snapshots)
			assertPose(pose, snapshot);
		assertPose(pose, TransformFactory.affineToNr(affine));
	}

	@Test
	public void concurrentReadersObserveOnlyCompletePublishedPoses() throws Exception {
		Affine affine = new Affine();
		TransformNR identity = new TransformNR();
		TransformNR rotated = new TransformNR(11, 22, 33, new RotationNR(0, 180, 0));
		CyclicBarrier start = new CyclicBarrier(2);
		CyclicBarrier finish = new CyclicBarrier(2);
		FutureTask<Void> writer = new FutureTask<>(() -> {
			for (int i = 0; i < 64; i++) {
				start.await(10, TimeUnit.SECONDS);
				TransformFactory.nrToAffine(i % 2 == 0 ? rotated : identity, affine);
				finish.await(10, TimeUnit.SECONDS);
			}
			return null;
		});
		Thread thread = new Thread(writer, "transform-snapshot-writer");
		thread.start();
		try {
			TransformNR snapshot = new TransformNR();
			for (int i = 0; i < 64; i++) {
				start.await(10, TimeUnit.SECONDS);
				assertSame(snapshot, TransformFactory.affineToNr(snapshot, affine));
				assertTrue("Reader saw a mixture of published poses",
						matches(identity, snapshot) || matches(rotated, snapshot));
				finish.await(10, TimeUnit.SECONDS);
				assertPose(i % 2 == 0 ? rotated : identity, TransformFactory.affineToNr(affine));
			}
			writer.get(10, TimeUnit.SECONDS);
		} finally {
			thread.interrupt();
			thread.join(10000);
		}
	}

	private static boolean matches(TransformNR expected, TransformNR actual) {
		for (int row = 0; row < 4; row++)
			for (int column = 0; column < 4; column++)
				if (!(Math.abs(expected.getMatrixTransform().get(row, column)
						- actual.getMatrixTransform().get(row, column)) <= EPS))
					return false;
		return true;
	}

	private static void assertPose(TransformNR expected, TransformNR actual) {
		for (int row = 0; row < 4; row++)
			for (int column = 0; column < 4; column++)
				assertEquals(expected.getMatrixTransform().get(row, column),
						actual.getMatrixTransform().get(row, column), EPS);
	}
}
