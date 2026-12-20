package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Test;
import org.mockito.InOrder;
import com.neuronrobotics.sdk.addons.kinematics.IDriveEngine;
import com.neuronrobotics.sdk.addons.kinematics.MobileBase;

public class DriveLifecycleTest {
	private CaDoodleFile file(MobileBase base) {
		return new CaDoodleFile() {
			@Override
			public ArrayList<MobileBase> getMobileBases() {
				return new ArrayList<>(Arrays.asList(base));
			}
		};
	}

	@Test
	public void engineReplacementAndDisconnectStopOwnedEngine() {
		MobileBase base = new MobileBase();
		IDriveEngine first = mock(IDriveEngine.class), second = mock(IDriveEngine.class);
		base.setWalkingDriveEngine(first);
		base.setWalkingDriveEngine(first);
		verify(first, never()).close();
		base.setWalkingDriveEngine(second);
		verify(first).close();
		base.stopDrive();
		verify(second).close();
		base.disconnectDevice();
		verify(second, times(2)).close();
	}

	@Test
	public void appendStopsSendersThenEngineBeforeProcessing() throws Exception {
		MobileBase base = mock(MobileBase.class);
		CaDoodleFile file = file(base);
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		file.addListener(listener);
		CaDoodleOperation operation = mock(CaDoodleOperation.class);
		when(operation.process(anyList())).thenThrow(new IllegalStateException("Test operation"));
		Thread worker = file.addOperation(operation);
		worker.join(5000);
		assertFalse(worker.isAlive());
		InOrder order = inOrder(listener, base, operation);
		order.verify(listener).onOperationStart(operation);
		order.verify(base).stopDrive();
		order.verify(operation).process(anyList());
	}

	@Test
	public void stopFailurePreventsAppendAndHistoryMutation() throws Exception {
		MobileBase base = mock(MobileBase.class);
		CaDoodleFile file = file(base);
		RuntimeException failure = new IllegalStateException("worker failed to stop");
		doThrow(failure).when(base).stopDrive();
		CaDoodleOperation operation = mock(CaDoodleOperation.class);
		try {
			file.addOperation(operation);
			fail("Shutdown failure must propagate");
		} catch (RuntimeException expected) {
			assertSame(failure, expected);
		}
		assertTrue(file.getOperations().isEmpty());
		verify(operation, never()).process(anyList());
		file.getOperations().addAll(Arrays.asList(operation, operation));
		file.setCurrentIndex(2);
		try {
			file.back();
			fail("Shutdown failure must propagate");
		} catch (RuntimeException expected) {
			assertSame(failure, expected);
		}
		assertEquals(2, file.getCurrentIndex());
	}

	@Test
	public void historyStopsBeforeUndoAndRedo() {
		MobileBase base = mock(MobileBase.class);
		CaDoodleFile file = file(base);
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		file.addListener(listener);
		CaDoodleOperation first = mock(CaDoodleOperation.class);
		CaDoodleOperation second = mock(CaDoodleOperation.class,
				withSettings().extraInterfaces(ICadoodleOperationUndo.class));
		file.getOperations().addAll(Arrays.asList(first, second));
		file.setCurrentIndex(2);
		file.back();
		file.forward();
		InOrder order = inOrder(listener, base, second);
		order.verify(listener).onOperationStart(second);
		order.verify(base).stopDrive();
		order.verify((ICadoodleOperationUndo) second).undo();
		order.verify(listener).onOperationStart(second);
		order.verify(base).stopDrive();
		order.verify((ICadoodleOperationUndo) second).redo();
	}

	@Test
	public void closeStopsBeforeDiscardingListeners() {
		MobileBase base = mock(MobileBase.class);
		CaDoodleFile file = file(base);
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		file.addListener(listener);
		file.close();
		InOrder order = inOrder(listener, base);
		order.verify(listener).onOperationStart(null);
		order.verify(base).stopDrive();
		verify(base, never()).disconnect();
	}

	@Test
	public void initializationAndRegenerationFailBeforeReplayWhenStopFails() throws Exception {
		MobileBase base = mock(MobileBase.class);
		CaDoodleFile file = file(base);
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		file.addListener(listener);
		CaDoodleOperation operation = mock(CaDoodleOperation.class);
		file.getOperations().add(operation);
		file.setCurrentIndex(1);
		RuntimeException failure = new IllegalStateException("stop failed");
		doThrow(failure).when(base).stopDrive();
		try {
			file.initialize();
			fail("Initialization must stop before replay");
		} catch (RuntimeException expected) {
			assertSame(failure, expected);
		}
		try {
			file.regenerateFrom(operation);
			fail("Regeneration must stop before replay");
		} catch (RuntimeException expected) {
			assertSame(failure, expected);
		}
		verify(listener, times(2)).onOperationStart(operation);
		verify(operation, never()).process(anyList());
		assertFalse(file.isOperationRunning());
	}

	@Test
	public void timelineJumpStopsBeforeCrossingHistory() {
		MobileBase base = mock(MobileBase.class);
		CaDoodleFile file = file(base);
		ICaDoodleStateUpdate listener = mock(ICaDoodleStateUpdate.class);
		file.addListener(listener);
		CaDoodleOperation first = mock(CaDoodleOperation.class);
		CaDoodleOperation second = mock(CaDoodleOperation.class,
				withSettings().extraInterfaces(ICadoodleOperationUndo.class));
		file.getOperations().addAll(Arrays.asList(first, second));
		file.setCurrentIndex(2);
		file.moveToOpIndex(0);
		file.moveToOpIndex(1);
		InOrder order = inOrder(listener, base, second);
		order.verify(listener).onOperationStart(second);
		order.verify(base).stopDrive();
		order.verify((ICadoodleOperationUndo) second).undo();
		order.verify(listener).onOperationStart(first);
		order.verify(base).stopDrive();
		order.verify((ICadoodleOperationUndo) second).redo();
	}

}
