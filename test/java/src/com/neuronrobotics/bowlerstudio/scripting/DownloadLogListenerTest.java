package com.neuronrobotics.bowlerstudio.scripting;

import static org.junit.Assert.*;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class DownloadLogListenerTest {
	@Test
	public void removalKeepsLoggingSafeAndPreservesReplacementOwner() throws Exception {
		Field field = DownloadManager.class.getDeclaredField("psudoSplash");
		field.setAccessible(true);
		GitLogProgressMonitor previous = (GitLogProgressMonitor) field.get(null);
		AtomicInteger received = new AtomicInteger();
		GitLogProgressMonitor first = (message, failure) -> fail("removed listener invoked");
		GitLogProgressMonitor second = (message, failure) -> received.incrementAndGet();
		try {
			DownloadManager.addLogListener(first);
			DownloadManager.addLogListener(second);
			DownloadManager.removeLogListener(first);
			((GitLogProgressMonitor) field.get(null)).onLogUpdate("download continues", null);
			assertEquals(1, received.get());
			DownloadManager.removeLogListener(second);
			((GitLogProgressMonitor) field.get(null)).onLogUpdate("download continues", null);
			assertEquals(1, received.get());
		} finally {
			DownloadManager.addLogListener(previous);
		}
	}
}
