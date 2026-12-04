package org.eclipse.xterm4eclipse.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.eclipse.xterm4eclipse.claude.DesktopGeometry.Box;
import org.junit.jupiter.api.Test;

/** How the main window of Claude Desktop is told from the other windows, and where it goes. */
class DesktopWindowTest {

	private static final String MSIX = "C:\\Program Files\\WindowsApps\\Claude_18.19841.1.0_x64__pzs8sxrjxfjjc\\app\\claude.exe";
	private static final String INSTALLED = "C:\\Users\\me\\AppData\\Local\\AnthropicClaude\\app-0.9.3\\claude.exe";
	private static final String CLI = "C:\\Users\\me\\.local\\bin\\claude.exe";
	private static final String BUNDLED_CLI = "C:\\Users\\me\\AppData\\Local\\Claude-Data\\claude_pzs8sxrjxfjjc\\claude-code\\2.1.334\\1e0f\\claude.exe";

	private static DesktopWindow window(long hwnd, String className, String title, String executable) {
		return new DesktopWindow(hwnd, className, title, true, false, false, hwnd * 10, executable);
	}

	@Test
	void recognizesTheProgramOfClaudeDesktop() {
		assertTrue(DesktopWindow.isDesktopProgram(MSIX));
		assertTrue(DesktopWindow.isDesktopProgram(INSTALLED));
		assertTrue(DesktopWindow.isDesktopProgram(INSTALLED.replace('\\', '/').toUpperCase()));
		assertFalse(DesktopWindow.isDesktopProgram(CLI), "Claude Code of the user");
		assertFalse(DesktopWindow.isDesktopProgram(BUNDLED_CLI), "Claude Code that Claude Desktop runs");
		assertFalse(DesktopWindow.isDesktopProgram(
				"C:\\Program Files\\WindowsApps\\Claude_18.19841.1.0_x64__pzs8sxrjxfjjc\\app\\resources\\claude-ssh-proxy.exe"));
		assertFalse(DesktopWindow.isDesktopProgram("C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe"));
		assertFalse(DesktopWindow.isDesktopProgram(null));
	}

	@Test
	void choosesTheMainWindowAmongTheOthers() {
		DesktopWindow main = window(7, DesktopWindow.ELECTRON_CLASS, "Claude", MSIX);
		List<DesktopWindow> windows = List.of(
				// Claude Code in a console: claude.exe, but no window of Electron.
				window(1, "CASCADIA_HOSTING_WINDOW_CLASS", "claude", "C:\\Windows\\WindowsTerminal.exe"),
				window(2, "ConsoleWindowClass", "Claude", CLI),
				// Other Chromium windows that speak of Claude.
				window(3, DesktopWindow.ELECTRON_CLASS, "Claude - Microsoft Edge", "C:\\Edge\\msedge.exe"),
				window(4, DesktopWindow.ELECTRON_CLASS, "Claude", BUNDLED_CLI),
				// Windows of Claude Desktop that are not the main one.
				new DesktopWindow(5, DesktopWindow.ELECTRON_CLASS, "", true, false, true, 70, MSIX),
				new DesktopWindow(6, DesktopWindow.ELECTRON_CLASS, "Settings", true, true, false, 70, MSIX),
				new DesktopWindow(8, DesktopWindow.ELECTRON_CLASS, "", false, false, false, 70, MSIX),
				window(9, "Chrome_WidgetWin_0", "Claude", MSIX), main);
		assertEquals(Optional.of(main), DesktopWindow.choose(windows));
		assertEquals(Optional.empty(), DesktopWindow.choose(windows.subList(0, windows.size() - 1)));
		// Closed to the notification area: hidden, but still the one.
		DesktopWindow hidden = new DesktopWindow(10, DesktopWindow.ELECTRON_CLASS, "Claude", false, false, false, 70, MSIX);
		assertEquals(Optional.of(hidden), DesktopWindow.choose(List.of(windows.get(7), hidden)));
		assertEquals(Optional.of(main), DesktopWindow.choose(List.of(hidden, main)), "a visible one first");
	}

	@Test
	void prefersTheWindowTitledClaude() {
		DesktopWindow quick = window(1, DesktopWindow.ELECTRON_CLASS, "Quick entry", INSTALLED);
		DesktopWindow main = window(2, DesktopWindow.ELECTRON_CLASS, "Claude", INSTALLED);
		assertEquals(Optional.of(main), DesktopWindow.choose(List.of(quick, main)));
		assertEquals(Optional.of(quick), DesktopWindow.choose(List.of(quick)), "a renamed window still is one");
	}

	@Test
	void readsTheTitleWhenTheProgramIsUnknown() {
		DesktopWindow main = window(1, DesktopWindow.ELECTRON_CLASS, "Claude", null);
		assertEquals(Optional.of(main), DesktopWindow.choose(List.of(window(2, DesktopWindow.ELECTRON_CLASS, "Other", null), main)));
	}

	@Test
	void givesTheStylesOfAChild() {
		long topLevel = Win32.WS_POPUP | Win32.WS_CAPTION | Win32.WS_THICKFRAME | Win32.WS_SYSMENU | Win32.WS_MINIMIZEBOX
				| Win32.WS_MAXIMIZEBOX | 0x02000000L; // WS_CLIPCHILDREN, kept
		assertEquals(Win32.WS_CHILD | Win32.WS_VISIBLE | 0x02000000L, DesktopGeometry.childStyle(topLevel));
		assertEquals(Win32.WS_CHILD | Win32.WS_VISIBLE, DesktopGeometry.childStyle(Win32.WS_VISIBLE));
	}

	@Test
	void convertsThePointsOfSwtToPixels() {
		Box points = new Box(10, 20, 801, 600);
		assertEquals(points, DesktopGeometry.toPixels(points, 100));
		assertEquals(new Box(13, 25, 1001, 750), DesktopGeometry.toPixels(points, 125));
		assertEquals(new Box(15, 30, 1202, 900), DesktopGeometry.toPixels(points, 150));
		assertEquals(new Box(20, 40, 1602, 1200), DesktopGeometry.toPixels(points, 200));
		assertEquals(new Box(-15, 0, 0, 0), DesktopGeometry.toPixels(new Box(-10, 0, 0, 0), 150), "on a screen on the left");
	}

	@Test
	void hidesTheWindowWhenTheViewIsNotSeen() {
		Box area = new Box(0, 0, 1200, 800);
		assertEquals(area, DesktopGeometry.target(area, true));
		assertEquals(null, DesktopGeometry.target(area, false));
		assertEquals(null, DesktopGeometry.target(new Box(0, 0, 0, 800), true), "no room");
		assertEquals(null, DesktopGeometry.target(null, true));
		assertEquals(new Box(1, 2, 3, 4), Box.of(new int[] {1, 2, 4, 6}));
		assertEquals(null, Box.of(null));
	}

	@Test
	void movesTheWindowAgainOnlyWhenItIsMisplaced() {
		Box wanted = new Box(0, 0, 300, 200);
		assertFalse(DesktopGeometry.misplaced(wanted, wanted));
		assertFalse(DesktopGeometry.misplaced(new Box(0, 0, 400, 300), wanted), "kept to the minimum size of Electron");
		assertTrue(DesktopGeometry.misplaced(new Box(0, 0, 200, 200), wanted));
		assertTrue(DesktopGeometry.misplaced(new Box(0, 0, 300, 100), wanted));
		assertTrue(DesktopGeometry.misplaced(new Box(5, 0, 300, 200), wanted));
		assertTrue(DesktopGeometry.misplaced(new Box(0, 5, 300, 200), wanted));
		assertTrue(DesktopGeometry.misplaced(null, wanted));
	}
}
