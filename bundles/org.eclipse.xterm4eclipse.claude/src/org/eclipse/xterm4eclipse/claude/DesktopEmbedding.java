package org.eclipse.xterm4eclipse.claude;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.xterm4eclipse.claude.DesktopGeometry.Box;

/**
 * The window of Claude Desktop made a child of a view of Eclipse ({@code SetParent}, {@code WS_CHILD}),
 * and given back as it was found.
 * <p>
 * Risk: a child window of another process attaches the input queue of its thread to the one of the UI
 * thread of Eclipse. They share the focus, the activation and the state of the keyboard, and a
 * synchronous call between them waits for the other: a Claude Desktop that freezes can freeze Eclipse.
 * <p>
 * So the UI thread does not wait for Claude Desktop where it can be avoided: it only reads the window
 * manager, and moves the window with {@code SetWindowPos(SWP_ASYNCWINDOWPOS)} and
 * {@code ShowWindowAsync}, which post the change to the thread of the window. What may wait for it (the
 * styles, the parent) runs on a thread of its own; {@link #restore(long)} waits for that thread a
 * bounded time, and {@link #activate()} is the one synchronous call left.
 */
final class DesktopEmbedding {

	/** What Claude Desktop had before: given back when it is released. */
	private record Saved(long style, long owner, int[] placement, boolean visible) {
	}

	/** How long a window that stays misplaced waits before it is moved again. */
	private static final long RETRY_MILLIS = 1000;

	final long hwnd;
	final long pid;
	private final ExecutorService thread = Executors.newSingleThreadExecutor(runnable -> {
		Thread worker = new Thread(runnable, "Claude Desktop window"); //$NON-NLS-1$
		worker.setDaemon(true);
		return worker;
	});
	/** Gives the window back if Eclipse ends without closing the view. */
	private final Thread shutdownHook = new Thread(this::release, "Claude Desktop window release"); //$NON-NLS-1$
	private volatile Saved saved;
	/** Whether the window is a child of the view: it can be placed. */
	private volatile boolean attached;
	private volatile boolean released;
	private long host;
	private Box placed;
	private boolean shown;
	private long placedAt;
	/** The first placement redraws the frame of the new styles. */
	private boolean framed;

	DesktopEmbedding(long hwnd, long pid) {
		this.hwnd = hwnd;
		this.pid = pid;
	}

	/**
	 * Makes the window a child of the view, on the thread of the embedding.
	 *
	 * @param host
	 *            the window of the view
	 * @param failed
	 *            called on the thread of the embedding if the window could not be taken, once it is
	 *            given back
	 */
	void attach(long host, Runnable failed) {
		this.host = host;
		Runtime.getRuntime().addShutdownHook(shutdownHook);
		thread.execute(() -> {
			try {
				Win32.User32 user = Win32.user32();
				if (user.IsHungAppWindow(hwnd)) {
					throw new IllegalStateException("Claude Desktop does not respond"); //$NON-NLS-1$
				}
				int[] placement = new int[Win32.PLACEMENT_INTS];
				placement[0] = placement.length * Integer.BYTES;
				user.GetWindowPlacement(hwnd, placement);
				long style = user.GetWindowLongPtrW(hwnd, Win32.GWL_STYLE);
				saved = new Saved(style, user.GetWindowLongPtrW(hwnd, Win32.GWLP_HWNDPARENT), placement, user.IsWindowVisible(hwnd));
				if (user.IsIconic(hwnd) || user.IsZoomed(hwnd)) {
					user.ShowWindowAsync(hwnd, Win32.SW_SHOWNOACTIVATE);
				}
				// The styles of a child before the parent, as SetParent asks.
				user.SetWindowLongPtrW(hwnd, Win32.GWL_STYLE, DesktopGeometry.childStyle(style));
				if (user.SetParent(hwnd, host) == 0) {
					throw new IllegalStateException("SetParent failed"); //$NON-NLS-1$
				}
				attached = !released;
			} catch (RuntimeException | LinkageError e) {
				ChatPlugin.log("Could not embed the window of Claude Desktop", e); //$NON-NLS-1$
				release();
				failed.run();
			}
		});
	}

	boolean isAttached() {
		return attached;
	}

	/** Whether the window still exists, in the view: it is gone when Claude Desktop closes or restarts. */
	boolean isAlive() {
		return !released && Win32.exists(hwnd, pid)
				&& (!attached || Win32.user32().GetAncestor(hwnd, Win32.GA_PARENT) == host && !closedToTray());
	}

	/** Whether Claude Desktop hid its window, shown in the view: its close button only hides it. */
	private boolean closedToTray() {
		return shown && System.currentTimeMillis() - placedAt > RETRY_MILLIS && !Win32.user32().IsWindowVisible(hwnd);
	}

	/**
	 * Puts the window where the view is, or hides it. Called on the UI thread whenever the view may have
	 * changed, and regularly: never waits for Claude Desktop.
	 *
	 * @param target
	 *            in the view, in pixels; {@code null} to hide the window
	 */
	void follow(Box target) {
		if (!attached) {
			return;
		}
		Win32.User32 user = Win32.user32();
		if (target == null) {
			if (shown) {
				user.ShowWindowAsync(hwnd, Win32.SW_HIDE);
				shown = false;
				placed = null;
			}
			return;
		}
		long now = System.currentTimeMillis();
		if (target.equals(placed) && (now - placedAt < RETRY_MILLIS || !DesktopGeometry.misplaced(actual(), target))) {
			return;
		}
		int flags = Win32.SWP_NOZORDER | Win32.SWP_NOACTIVATE | Win32.SWP_ASYNCWINDOWPOS | Win32.SWP_SHOWWINDOW
				| (framed ? 0 : Win32.SWP_FRAMECHANGED);
		user.SetWindowPos(hwnd, 0, target.x(), target.y(), target.width(), target.height(), flags);
		framed = true;
		shown = true;
		placed = target;
		placedAt = now;
	}

	/** Where the window is in the view. */
	private Box actual() {
		int[] rect = Win32.windowRect(hwnd);
		if (rect != null) {
			Win32.user32().MapWindowPoints(0, host, rect, 2);
		}
		return Box.of(rect);
	}

	/**
	 * Gives the keyboard to Claude Desktop, when the user activates the view. Only the UI thread, which
	 * shares its input queue, can, and it waits for Claude Desktop to take the focus: not when Windows
	 * already knows that Claude Desktop does not respond.
	 */
	void activate() {
		if (attached && !Win32.user32().IsHungAppWindow(hwnd)) {
			Win32.user32().SetFocus(hwnd);
		}
	}

	/**
	 * Gives the window back as it was found, and waits for it at most the given time: called when the
	 * view closes, before its window is destroyed with its children. The UI thread delivers meanwhile the
	 * messages that Windows sends it for Claude Desktop, without running the events of SWT.
	 *
	 * @return whether the window was given back in time
	 */
	boolean restore(long timeoutMillis) {
		attached = false;
		Future<?> done = thread.submit(this::release);
		thread.shutdown();
		long deadline = System.currentTimeMillis() + timeoutMillis;
		while (true) {
			try {
				done.get(10, TimeUnit.MILLISECONDS);
				return true;
			} catch (TimeoutException e) {
				if (System.currentTimeMillis() > deadline) {
					ChatPlugin.log("Claude Desktop did not take back its window in time", null); //$NON-NLS-1$
					return false;
				}
				Win32.deliverSentMessages();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			} catch (Exception e) {
				ChatPlugin.log("Could not give back the window of Claude Desktop", e); //$NON-NLS-1$
				return false;
			}
		}
	}

	/** Gives the window back, once: on the thread of the embedding, or at the end of Eclipse. */
	private synchronized void release() {
		if (released) {
			return;
		}
		released = true;
		attached = false;
		try {
			Runtime.getRuntime().removeShutdownHook(shutdownHook);
		} catch (IllegalStateException e) {
			// Eclipse is ending: this is the hook.
		}
		Saved before = saved;
		if (before == null || !Win32.exists(hwnd, pid)) {
			return;
		}
		Win32.User32 user = Win32.user32();
		user.SetParent(hwnd, 0);
		// Its styles, but not its visibility, which a style does not change: the placement shows it.
		long visibility = user.GetWindowLongPtrW(hwnd, Win32.GWL_STYLE) & Win32.WS_VISIBLE;
		user.SetWindowLongPtrW(hwnd, Win32.GWL_STYLE, before.style() & ~Win32.WS_VISIBLE | visibility);
		user.SetWindowLongPtrW(hwnd, Win32.GWLP_HWNDPARENT, before.owner());
		int[] placement = before.placement().clone();
		// Shown as it was, without taking the activation from Eclipse; or hidden, when Claude Desktop was
		// only in the notification area.
		placement[2] = !before.visible() ? Win32.SW_HIDE : switch (placement[2]) {
		case 2, 6, 7 -> 7; // SW_SHOWMINNOACTIVE
		case 3 -> 3; // SW_SHOWMAXIMIZED
		default -> Win32.SW_SHOWNOACTIVATE;
		};
		user.SetWindowPlacement(hwnd, placement);
		user.SetWindowPos(hwnd, 0, 0, 0, 0, 0, Win32.SWP_NOMOVE | Win32.SWP_NOSIZE | Win32.SWP_NOZORDER | Win32.SWP_NOACTIVATE
				| Win32.SWP_FRAMECHANGED);
	}
}
