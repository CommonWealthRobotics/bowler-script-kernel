package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

import com.neuronrobotics.sdk.common.TickToc;
import eu.mihosoft.vrl.v3d.loft.LoftTiming;

public class BezierLoftTimingTest {
	@Test
	public void uiClearingGlobalTickTocCannotEraseOperationCapture() throws Exception {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		PrintStream original = System.out;
		try {
			System.setOut(new PrintStream(output, true, "UTF-8"));
			try (BezierLoftTiming capture = new BezierLoftTiming("test-operation", "operation.process")) {
				try (LoftTiming.Scope stage = LoftTiming.section("contact.first")) {
					TickToc.setEnabled(false);
					TickToc.clear();
				}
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
		assertTrue(report.contains("events=4"));
		assertTrue(report.contains("from last event"));
	}

	@Test
	public void exceptionsStillCloseStagesAndEmitTheReport() throws Exception {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		PrintStream original = System.out;
		try {
			System.setOut(new PrintStream(output, true, "UTF-8"));
			try (BezierLoftTiming capture = new BezierLoftTiming("failing-operation", "operation.process")) {
				try (LoftTiming.Scope stage = LoftTiming.section("assembly.build")) {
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
