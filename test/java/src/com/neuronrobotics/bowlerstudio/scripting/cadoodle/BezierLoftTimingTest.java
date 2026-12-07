package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.After;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

import com.neuronrobotics.sdk.common.Log;
import com.neuronrobotics.sdk.common.TickToc;
import eu.mihosoft.vrl.v3d.loft.LoftTiming;

public class BezierLoftTimingTest {
	private ByteArrayOutputStream output;
	private PrintStream originalOut;
	private int originalLevel;
	private boolean originalSystemPrint;

	@Before
	public void captureLogOutput() {
		output = new ByteArrayOutputStream();
		originalOut = Log.getOutStream();
		originalLevel = Log.getMinimumPrintLevel();
		originalSystemPrint = Log.isPrinting();
		Log.setOutStream(new PrintStream(output, true));
		Log.setMinimumPrintLevel(1);
		Log.enableSystemPrint(true);
	}

	@After
	public void restoreLogOutput() {
		Log.setOutStream(originalOut);
		Log.setMinimumPrintLevel(originalLevel);
		Log.enableSystemPrint(originalSystemPrint);
	}

	private static void busy(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

	@Test
	public void uiClearingGlobalTickTocCannotEraseOperationCapture() throws Exception {
		try (BezierLoftTiming capture = new BezierLoftTiming("test-operation", "operation.process")) {
			busy(120);
			try (LoftTiming.Scope stage = LoftTiming.section("contact.first")) {
				TickToc.setEnabled(false);
				TickToc.clear();
				busy(130);
			}
			busy(120);
		}
		int recordedBytes = output.size();
		try (LoftTiming.Scope ignored = LoftTiming.section("outside-capture")) {
		}
		assertEquals(recordedBytes, output.size());

		String report = new String(output.toByteArray(), StandardCharsets.UTF_8);
		assertTrue(report.contains("BEGIN contact.first"));
		assertTrue(report.contains("END contact.first"));
		assertTrue(report.contains("END operation.process operation=test-operation"));
		assertTrue(report.contains("from last event"));
	}

	@Test
	@Ignore
	public void eventsWithinTheMinimumGapOfThePreviousReportedEventAreOmitted() throws Exception {
		try (BezierLoftTiming capture = new BezierLoftTiming("filtered-operation", "operation.process")) {
			busy(20);
			try (LoftTiming.Scope longScope = LoftTiming.section("loft.index faces=580")) {
				busy(120);
			}
			try (LoftTiming.Scope dense = LoftTiming.section("assembly.segment index=3")) {
				busy(20);
			}
			busy(20);
		}
		String report = new String(output.toByteArray(), StandardCharsets.UTF_8);
		assertTrue("The end carries the whole elapsed time of the scope", report.contains("END loft.index faces=580"));
		assertFalse("Its begin came 20 ms after the previous event", report.contains("BEGIN loft.index"));
		assertFalse("Both edges of the dense scope are under 100 ms after the previous report",
				report.contains("assembly.segment"));
	}

	@Test
	public void exceptionsStillCloseStagesAndEmitTheReport() throws Exception {
		try (BezierLoftTiming capture = new BezierLoftTiming("failing-operation", "operation.process")) {
			try (LoftTiming.Scope stage = LoftTiming.section("assembly.build")) {
				busy(120);
				throw new IllegalArgumentException("expected");
			}
		} catch (IllegalArgumentException expected) {
			assertEquals("expected", expected.getMessage());
		}
		String report = new String(output.toByteArray(), StandardCharsets.UTF_8);
		assertTrue(report.contains("END assembly.build"));
		assertTrue(report.contains("[BEZIER_PROFILE] FINISH"));
	}
}
