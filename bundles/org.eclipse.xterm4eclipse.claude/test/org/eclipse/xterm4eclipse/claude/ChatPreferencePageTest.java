package org.eclipse.xterm4eclipse.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.xterm4eclipse.TestWorkbench;
import org.eclipse.xterm4eclipse.harness.EclipseMcp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The variables of the MCP server of Eclipse in the preferences, to copy into Claude Desktop. */
class ChatPreferencePageTest {

	private static final Display DISPLAY = TestWorkbench.DISPLAY;
	private static final String TOKEN = "token-1234567890";
	private static final Map<String, String> RUNNING = Map.of(EclipseMcp.PORT_VARIABLE, "8642", EclipseMcp.TOKEN_VARIABLE, TOKEN);
	private static final String LINES = "ECLIPSE_MCP_PORT=8642\nECLIPSE_MCP_TOKEN=" + TOKEN;

	private Supplier<Map<String, String>> previousEnvironment;
	private int previousRefreshMillis;
	private Shell shell;

	@BeforeEach
	void setUp() {
		previousEnvironment = ChatPreferencePage.environment;
		previousRefreshMillis = ChatPreferencePage.refreshMillis;
		shell = new Shell(DISPLAY);
	}

	@AfterEach
	void tearDown() {
		shell.dispose();
		ChatPreferencePage.environment = previousEnvironment;
		ChatPreferencePage.refreshMillis = previousRefreshMillis;
	}

	private ChatPreferencePage open() {
		ChatPreferencePage page = new ChatPreferencePage();
		page.init(null);
		page.createControl(shell);
		shell.open();
		return page;
	}

	/** The text of the field, with the line ends of every system. */
	private static String text(ChatPreferencePage page) {
		return page.variables.getText().replace("\r\n", "\n");
	}

	private static void setClipboard(String text) {
		Clipboard clipboard = new Clipboard(DISPLAY);
		try {
			clipboard.setContents(new Object[] {text}, new Transfer[] {TextTransfer.getInstance()});
		} finally {
			clipboard.dispose();
		}
	}

	private static Object clipboard() {
		Clipboard clipboard = new Clipboard(DISPLAY);
		try {
			return clipboard.getContents(TextTransfer.getInstance());
		} finally {
			clipboard.dispose();
		}
	}

	@Test
	void showsAndCopiesTheVariablesAsADotEnvFile() {
		ChatPreferencePage.environment = () -> RUNNING;
		ChatPreferencePage page = open();
		TestWorkbench.await("the variables of the server", page.copy::isEnabled);
		assertEquals(LINES, text(page), "the port first, one KEY=value per line");
		assertTrue((page.variables.getStyle() & SWT.READ_ONLY) != 0);
		setClipboard("before");
		page.copy.notifyListeners(SWT.Selection, new Event());
		assertEquals(LINES, clipboard());
	}

	@Test
	void followsTheServer() {
		AtomicReference<Map<String, String>> server = new AtomicReference<>(Map.of());
		ChatPreferencePage.environment = server::get;
		ChatPreferencePage.refreshMillis = 50;
		ChatPreferencePage page = open();
		TestWorkbench.pump(200);
		assertEquals(ChatPreferencePage.NO_SERVER, text(page));
		assertFalse(page.copy.isEnabled(), "nothing to copy");
		setClipboard("before");
		page.copy.notifyListeners(SWT.Selection, new Event());
		assertEquals("before", clipboard(), "the clipboard is left alone");

		server.set(RUNNING);
		TestWorkbench.await("the server started", page.copy::isEnabled);
		assertEquals(LINES, text(page));

		server.set(Map.of(EclipseMcp.PORT_VARIABLE, "8643", EclipseMcp.TOKEN_VARIABLE, TOKEN));
		TestWorkbench.await("another port", () -> text(page).startsWith("ECLIPSE_MCP_PORT=8643\n"));

		// Hidden, then shown again: read at once.
		page.setVisible(false);
		server.set(RUNNING);
		page.setVisible(true);
		TestWorkbench.await("read again when shown", () -> text(page).equals(LINES));

		server.set(Map.of());
		TestWorkbench.await("the server stopped", () -> !page.copy.isEnabled());
		assertEquals(ChatPreferencePage.NO_SERVER, text(page));
	}

	@Test
	void showsNoServerWhenItsVariablesAreIncompleteOrUnreadable() {
		assertNull(ChatPreferencePage.lines(null));
		assertNull(ChatPreferencePage.lines(Map.of()));
		assertNull(ChatPreferencePage.lines(Map.of(EclipseMcp.PORT_VARIABLE, "8642")), "no token");
		assertNull(ChatPreferencePage.lines(Map.of(EclipseMcp.TOKEN_VARIABLE, TOKEN)), "no port");
		assertNull(ChatPreferencePage.lines(Map.of(EclipseMcp.PORT_VARIABLE, "", EclipseMcp.TOKEN_VARIABLE, TOKEN)));
		assertNull(ChatPreferencePage.lines(Map.of(EclipseMcp.PORT_VARIABLE, "8642", EclipseMcp.TOKEN_VARIABLE, "")));
		assertEquals(LINES, ChatPreferencePage.lines(RUNNING));

		ChatPreferencePage.environment = () -> RUNNING;
		ChatPreferencePage page = open();
		page.refreshNow();
		assertTrue(page.copy.isEnabled());
		ChatPreferencePage.environment = () -> {
			throw new IllegalStateException("no workspace");
		};
		page.refreshNow();
		assertEquals(ChatPreferencePage.NO_SERVER, text(page));
		assertFalse(page.copy.isEnabled());
	}
}
