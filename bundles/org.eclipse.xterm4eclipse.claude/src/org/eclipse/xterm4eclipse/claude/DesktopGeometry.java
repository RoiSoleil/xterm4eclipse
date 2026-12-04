package org.eclipse.xterm4eclipse.claude;

/**
 * Where the window of Claude Desktop goes, and with which styles: arithmetic only, tested without a
 * window. Positions are in pixels, in the view, as the window manager gives them to Eclipse.
 */
final class DesktopGeometry {

	/** A rectangle in pixels. */
	record Box(int x, int y, int width, int height) {

		boolean isEmpty() {
			return width <= 0 || height <= 0;
		}

		/** From left, top, right and bottom, as Windows gives them. */
		static Box of(int[] rect) {
			return rect == null ? null : new Box(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1]);
		}
	}

	/** The styles of a top-level window that a child cannot have: the view is its frame. */
	static final long TOP_LEVEL = Win32.WS_POPUP | Win32.WS_CAPTION | Win32.WS_THICKFRAME
			| Win32.WS_MINIMIZEBOX | Win32.WS_MAXIMIZEBOX | Win32.WS_SYSMENU;

	private DesktopGeometry() {
	}

	/** The styles of the window in the view: a visible child, and nothing of a top-level window. */
	static long childStyle(long style) {
		return style & ~TOP_LEVEL | Win32.WS_CHILD | Win32.WS_VISIBLE;
	}

	/**
	 * A rectangle of SWT in pixels. SWT measures in points, scaled by the zoom of the monitor (100 for
	 * 96 DPI, 150 for 144 DPI): the window manager, and the other process, in pixels. Only used when the
	 * native handle of the view is not known; otherwise Windows gives the pixels itself.
	 */
	static Box toPixels(Box points, int zoom) {
		return new Box(scale(points.x(), zoom), scale(points.y(), zoom), scale(points.width(), zoom), scale(points.height(), zoom));
	}

	private static int scale(int value, int zoom) {
		return Math.round(value * zoom / 100f);
	}

	/**
	 * Where the window must be, or {@code null} for nowhere: it is hidden while the view is not seen or
	 * has no room.
	 */
	static Box target(Box viewArea, boolean viewShown) {
		return viewShown && viewArea != null && !viewArea.isEmpty() ? viewArea : null;
	}

	/**
	 * Whether the window must be moved again: it is not where it was put, because a move was lost or
	 * because Claude Desktop moved it (a double click on its title bar maximizes it). Not when it is
	 * only larger: Electron keeps a window to its minimum size, which a small view does not reach.
	 */
	static boolean misplaced(Box actual, Box wanted) {
		return actual == null || actual.x() != wanted.x() || actual.y() != wanted.y() || actual.width() < wanted.width()
				|| actual.height() < wanted.height();
	}
}
