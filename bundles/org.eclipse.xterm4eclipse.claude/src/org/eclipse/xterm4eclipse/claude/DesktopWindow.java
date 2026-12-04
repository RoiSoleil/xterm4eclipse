package org.eclipse.xterm4eclipse.claude;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A top-level window of Windows, and how to recognize the main window of Claude Desktop among them.
 * {@code claude.exe} is also the program of Claude Code, which runs in consoles and has no window of
 * its own, and Claude Desktop runs Claude Code itself: the window must be one of Electron, of the
 * process of Claude Desktop, recognized by the folder of its program.
 *
 * @param owned
 *            whether the window has an owner: dialogs and popups, not the main window
 * @param toolWindow
 *            a tooltip or a floating bar, not the main window
 * @param executable
 *            the program of the process, {@code null} when Windows does not tell
 */
record DesktopWindow(long hwnd, String className, String title, boolean visible, boolean owned, boolean toolWindow, long pid,
		String executable) {

	/** The class of the top-level windows of Chromium, hence of Electron. */
	static final String ELECTRON_CLASS = "Chrome_WidgetWin_1"; //$NON-NLS-1$
	static final String TITLE = "Claude"; //$NON-NLS-1$

	/**
	 * Whether a program is Claude Desktop: installed for the user by its installer
	 * ({@code %LOCALAPPDATA%\AnthropicClaude\app-<version>\claude.exe}) or from its MSIX package
	 * ({@code C:\Program Files\WindowsApps\Claude_<version>_x64__<publisher>\app\claude.exe}). Not the
	 * Claude Code that it downloads ({@code ...\Claude-Data\...\claude-code\<version>\claude.exe}), nor
	 * the one of the user ({@code ~\.local\bin\claude.exe}).
	 */
	static boolean isDesktopProgram(String executable) {
		if (executable == null) {
			return false;
		}
		String path = executable.replace('/', '\\').toLowerCase(Locale.ROOT);
		if (!path.endsWith("\\claude.exe") || path.contains("\\claude-code\\")) { //$NON-NLS-1$ //$NON-NLS-2$
			return false;
		}
		return path.contains("\\anthropicclaude\\") || path.contains("\\windowsapps\\claude_"); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * A window that may be the main one of Claude Desktop. It may be hidden: closing Claude Desktop only
	 * hides it, Claude Desktop goes on in the notification area.
	 */
	boolean isCandidate() {
		if (!visible && !TITLE.equals(title) || owned || toolWindow || !ELECTRON_CLASS.equals(className)) {
			return false;
		}
		// Windows may not tell the program of a process of another user, or elevated: then the title.
		return executable == null ? TITLE.equals(title) : isDesktopProgram(executable);
	}

	/**
	 * The main window of Claude Desktop among windows, if there is one: a visible one first, then the one
	 * titled "Claude", then the first in the order of Windows, which lists the top-level windows from the
	 * front.
	 */
	static Optional<DesktopWindow> choose(List<DesktopWindow> windows) {
		return windows.stream().filter(DesktopWindow::isCandidate)
				.min(Comparator.comparing((DesktopWindow window) -> !window.visible())
						.thenComparing(window -> !TITLE.equals(window.title())));
	}
}
