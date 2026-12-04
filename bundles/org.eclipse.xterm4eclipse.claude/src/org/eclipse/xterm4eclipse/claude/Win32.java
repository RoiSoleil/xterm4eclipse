package org.eclipse.xterm4eclipse.claude;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.ptr.IntByReference;

/**
 * The functions of Windows that embed the window of another program, through JNA, which Eclipse
 * ships with CDT on Windows. Not through {@code org.eclipse.swt.internal.win32.OS}: it only exists
 * in the SWT of Windows, and the plug-in is built and tested on every system. Window handles are
 * {@code long}: Eclipse runs on 64-bit Windows only.
 * <p>
 * The functions that read a window of another process ({@code IsWindow}, {@code GetWindowRect},
 * {@code GetWindowLongPtr}, {@code InternalGetWindowText}...) read the window manager and never wait
 * for that process. Those that change it may send it messages and wait for its answer:
 * {@link DesktopEmbedding} calls them on its own thread, never on the UI thread.
 */
final class Win32 {

	static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

	static final int GWL_STYLE = -16;
	static final int GWL_EXSTYLE = -20;
	/** For a top-level window: its owner, despite the name. */
	static final int GWLP_HWNDPARENT = -8;
	static final int GW_OWNER = 4;
	static final int GA_PARENT = 1;

	static final long WS_CHILD = 0x40000000L;
	static final long WS_POPUP = 0x80000000L;
	static final long WS_CAPTION = 0x00C00000L;
	static final long WS_THICKFRAME = 0x00040000L;
	static final long WS_MINIMIZEBOX = 0x00020000L;
	static final long WS_MAXIMIZEBOX = 0x00010000L;
	static final long WS_SYSMENU = 0x00080000L;
	static final long WS_VISIBLE = 0x10000000L;
	static final long WS_EX_TOOLWINDOW = 0x00000080L;

	static final int SWP_NOSIZE = 0x0001;
	static final int SWP_NOMOVE = 0x0002;
	static final int SWP_NOZORDER = 0x0004;
	static final int SWP_NOACTIVATE = 0x0010;
	static final int SWP_FRAMECHANGED = 0x0020;
	static final int SWP_SHOWWINDOW = 0x0040;
	/** The window manager posts the change to the thread of the window instead of waiting for it. */
	static final int SWP_ASYNCWINDOWPOS = 0x4000;

	static final int SW_HIDE = 0;
	static final int SW_SHOWNOACTIVATE = 4;

	static final int PM_NOREMOVE = 0x0000;
	/** Only the messages that other threads send, and wait for. */
	static final int PM_QS_SENDMESSAGE = 0x0040 << 16;

	/** The size of WINDOWPLACEMENT: length, flags, showCmd, ptMinPosition, ptMaxPosition, rcNormalPosition. */
	static final int PLACEMENT_INTS = 11;

	interface EnumWindowsProc extends Callback {
		boolean callback(long hwnd, long data);
	}

	interface User32 extends Library {
		boolean EnumWindows(EnumWindowsProc proc, long data);

		boolean IsWindow(long hwnd);

		boolean IsWindowVisible(long hwnd);

		boolean IsIconic(long hwnd);

		boolean IsZoomed(long hwnd);

		boolean IsHungAppWindow(long hwnd);

		int GetClassNameW(long hwnd, char[] name, int size);

		/** Unlike GetWindowText, never sends WM_GETTEXT: it cannot wait for a frozen window. */
		int InternalGetWindowText(long hwnd, char[] text, int size);

		int GetWindowThreadProcessId(long hwnd, IntByReference processId);

		long GetWindow(long hwnd, int command);

		long GetAncestor(long hwnd, int flags);

		long GetWindowLongPtrW(long hwnd, int index);

		long SetWindowLongPtrW(long hwnd, int index, long value);

		long SetParent(long hwnd, long parent);

		boolean GetWindowRect(long hwnd, int[] rect);

		boolean GetClientRect(long hwnd, int[] rect);

		int MapWindowPoints(long from, long to, int[] points, int count);

		boolean GetWindowPlacement(long hwnd, int[] placement);

		boolean SetWindowPlacement(long hwnd, int[] placement);

		boolean SetWindowPos(long hwnd, long insertAfter, int x, int y, int width, int height, int flags);

		boolean ShowWindowAsync(long hwnd, int command);

		boolean SetForegroundWindow(long hwnd);

		long SetFocus(long hwnd);

		boolean PeekMessageW(Memory message, long hwnd, int min, int max, int remove);
	}

	private static User32 user32;

	private Win32() {
	}

	static synchronized User32 user32() {
		if (user32 == null) {
			if (!WINDOWS) {
				throw new UnsupportedOperationException("Windows only"); //$NON-NLS-1$
			}
			user32 = Native.load("user32", User32.class); //$NON-NLS-1$
		}
		return user32;
	}

	/**
	 * The top-level windows of Electron, hidden ones too, with what tells which program they belong to.
	 * Read only, and without a message to any of them.
	 */
	static List<DesktopWindow> topWindows() {
		User32 user = user32();
		List<Long> handles = new ArrayList<>();
		user.EnumWindows((hwnd, data) -> {
			handles.add(hwnd);
			return true;
		}, 0);
		List<DesktopWindow> windows = new ArrayList<>();
		Map<Integer, Optional<String>> executables = new HashMap<>();
		for (long hwnd : handles) {
			String className = text(hwnd, true);
			if (!DesktopWindow.ELECTRON_CLASS.equals(className)) {
				continue;
			}
			IntByReference pid = new IntByReference();
			user.GetWindowThreadProcessId(hwnd, pid);
			long exStyle = user.GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
			String executable = executables.computeIfAbsent(pid.getValue(), id -> Optional.ofNullable(executable(id))).orElse(null);
			windows.add(new DesktopWindow(hwnd, className, text(hwnd, false), user.IsWindowVisible(hwnd),
					user.GetWindow(hwnd, GW_OWNER) != 0, (exStyle & WS_EX_TOOLWINDOW) != 0, pid.getValue(), executable));
		}
		return windows;
	}

	private static String text(long hwnd, boolean className) {
		char[] buffer = new char[256];
		int length = className ? user32().GetClassNameW(hwnd, buffer, buffer.length)
				: user32().InternalGetWindowText(hwnd, buffer, buffer.length);
		return new String(buffer, 0, Math.max(0, length));
	}

	/** The program of a process, or {@code null} when Windows does not tell. */
	static String executable(long pid) {
		return ProcessHandle.of(pid).flatMap(process -> process.info().command()).orElse(null);
	}

	static long processOf(long hwnd) {
		IntByReference pid = new IntByReference();
		return user32().GetWindowThreadProcessId(hwnd, pid) == 0 ? 0 : pid.getValue();
	}

	/** Whether the window still exists and still belongs to the process: handles are reused. */
	static boolean exists(long hwnd, long pid) {
		return user32().IsWindow(hwnd) && processOf(hwnd) == pid;
	}

	/** Left, top, right and bottom of the window on the screen, in the DPI awareness of the thread. */
	static int[] windowRect(long hwnd) {
		int[] rect = new int[4];
		return user32().GetWindowRect(hwnd, rect) ? rect : null;
	}

	/** The client area of a window of Eclipse: on the screen, or in the window itself. */
	static DesktopGeometry.Box clientArea(long hwnd, boolean onScreen) {
		int[] rect = new int[4];
		if (!user32().GetClientRect(hwnd, rect)) {
			return null;
		}
		if (onScreen) {
			user32().MapWindowPoints(hwnd, 0, rect, 2);
		}
		return new DesktopGeometry.Box(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1]);
	}

	/**
	 * Lets the window manager deliver the messages that other threads send to this one, and only those:
	 * a thread that waits for the UI thread then gets its answer, without running the events of SWT.
	 */
	static void deliverSentMessages() {
		try (Memory message = new Memory(64)) {
			user32().PeekMessageW(message, 0, 0, 0, PM_NOREMOVE | PM_QS_SENDMESSAGE);
		}
	}
}
