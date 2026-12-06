package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

import com.neuronrobotics.sdk.common.TickToc;
import eu.mihosoft.vrl.v3d.loft.LoftTiming;

public class BezierLoftTimingTest {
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
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		PrintStream original = System.out;
		try {
			System.setOut(new PrintStream(output, true, "UTF-8"));
			try (BezierLoftTiming capture = new BezierLoftTiming("test-operation", "operation.process")) {
				busy(2);
				try (LoftTiming.Scope stage = LoftTiming.section("contact.first")) {
					TickToc.setEnabled(false);
					TickToc.clear();
					busy(3);
				}
				busy(2);
			}
			int recordedBytes = output.size();
			try (LoftTiming.Scope ignored = LoftTiming.section("outside-capture")) {
			}
			assertEquals(recordedBytes, output.size());
		} finally {
			System.setOut(original);
		}
		String report = new String(output.toByteArray(), StandardCharsets.UTF_8);
		assertTrue(report.contains("BEGIN operation.process operation=test-operation"));
		assertTrue(report.contains("BEGIN contact.first"));
		assertTrue(report.contains("END contact.first"));
		assertTrue(report.contains("END operation.process operation=test-operation"));
		assertTrue(report.contains("scopes=2"));
		assertTrue(report.contains("from last event"));
	}

	@Test
	public void subMillisecondScopesAreOmittedFromTheReport() throws Exception {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		PrintStream original = System.out;
		try {
			System.setOut(new PrintStream(output, true, "UTF-8"));
			try (BezierLoftTiming capture = new BezierLoftTiming("filtered-operation", "operation.process")) {
				try (LoftTiming.Scope noisy = LoftTiming.section("loft.index faces=580")) {
				}
				try (LoftTiming.Scope meaningful = LoftTiming.section("assembly.segment index=3")) {
					busy(3);
				}
				busy(2);
			}
		} finally {
			System.setOut(original);
		}
		String report = new String(output.toByteArray(), StandardCharsets.UTF_8);
		assertFalse("Sub-millisecond stages must not clutter the report", report.contains("loft.index"));
		assertTrue(report.contains("assembly.segment index=3"));
	}

	@Test
	public void exceptionsStillCloseStagesAndEmitTheReport() throws Exception {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		PrintStream original = System.out;
		try {
			System.setOut(new PrintStream(output, true, "UTF-8"));
			try (BezierLoftTiming capture = new BezierLoftTiming("failing-operation", "operation.process")) {
				try (LoftTiming.Scope stage = LoftTiming.section("assembly.build")) {
					busy(2);
					throw new IllegalArgumentException("expected");
				}
			} catch (IllegalArgumentException expected) {
				assertEquals("expected", expected.getMessage());
			}
		} finally {
			System.setOut(original);
		}
		String report = new String(output.toByteArray(), StandardCharsets.UTF_8);
		assertTrue(report.contains("END assembly.build"));
		assertTrue(report.contains("END operation.process operation=failing-operation"));
		assertTrue(report.contains("[BEZIER_PROFILE] FINISH"));
	}
}
