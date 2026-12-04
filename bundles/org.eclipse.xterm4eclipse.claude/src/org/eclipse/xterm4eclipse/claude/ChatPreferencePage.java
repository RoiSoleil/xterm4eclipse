package org.eclipse.xterm4eclipse.claude;

import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.ComboFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.FileFieldEditor;
import org.eclipse.jface.preference.StringFieldEditor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.eclipse.xterm4eclipse.harness.EclipseMcp;

/** The preferences of the chats with Claude Code, under those of the terminal. */
public class ChatPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

	/** Shown instead of the variables while the MCP server of Eclipse does not run. */
	static final String NO_SERVER = "The MCP server of Eclipse does not run: nothing to copy."; //$NON-NLS-1$
	/** The variables that every terminal gives while the server runs; a test may change it. */
	static Supplier<Map<String, String>> environment = EclipseMcp::environment;
	/** How often the page looks at the server again: it may start, stop, or listen on another port. */
	static int refreshMillis = 2000;

	/** The variables for Claude Desktop, or the reason why there are none. */
	Text variables;
	/** Puts the variables in the clipboard. */
	Button copy;
	/** The variables shown, one KEY=value per line, or {@code null} without a server. */
	private String lines;
	/** The text shown, to keep the selection of the user while nothing changes. */
	private String shown;
	/** Whether the server is being read: once at a time, out of the UI thread (a file and a socket). */
	private boolean reading;

	public ChatPreferencePage() {
		super(GRID);
		setPreferenceStore(ChatPlugin.preferences());
		setDescription("Claude Code in the chats (Window > Show View > Xterm > Claude Code Chat) and in the terminals " //$NON-NLS-1$
				+ "that run it. The permissions apply to both, the program also to Resume in a Terminal, the other " //$NON-NLS-1$
				+ "settings to the chats. The conversations are those of the CLI and of Claude Desktop."); //$NON-NLS-1$
	}

	@Override
	public void init(IWorkbench workbench) {
		// Nothing to prepare.
	}

	@Override
	protected void createFieldEditors() {
		FileFieldEditor program = new FileFieldEditor(ChatPlugin.PREF_PROGRAM, "&Program of Claude Code:", true, //$NON-NLS-1$
				getFieldEditorParent());
		program.setEmptyStringAllowed(true);
		addField(program);
		StringFieldEditor model = new StringFieldEditor(ChatPlugin.PREF_MODEL, "&Model (opus, sonnet, haiku or a full name):", //$NON-NLS-1$
				getFieldEditorParent()) {
			@Override
			protected boolean doCheckState() {
				String value = getStringValue().trim();
				return value.isEmpty() || ClaudeCommand.isModel(value);
			}
		};
		model.setErrorMessage("Not the name of a model"); //$NON-NLS-1$
		addField(model);
		String[][] modes = new String[ClaudeCommand.PERMISSION_MODES.size()][];
		int i = 0;
		for (Map.Entry<String, String> mode : ClaudeCommand.PERMISSION_MODES.entrySet()) {
			modes[i++] = new String[] {mode.getValue(), mode.getKey()};
		}
		addField(new ComboFieldEditor(ChatPlugin.PREF_PERMISSION_MODE, "P&ermissions:", modes, getFieldEditorParent())); //$NON-NLS-1$
		addField(new StringFieldEditor(ChatPlugin.PREF_ARGUMENTS, "More &arguments:", getFieldEditorParent())); //$NON-NLS-1$
		addField(new BooleanFieldEditor(ChatPlugin.PREF_CONTINUE_LAST,
				"A new chat &continues the last conversation of its project", getFieldEditorParent())); //$NON-NLS-1$
		addField(new BooleanFieldEditor(ChatPlugin.PREF_ECLIPSE_MCP,
				"Connect Claude Code to the MCP server of &Eclipse when it runs", getFieldEditorParent())); //$NON-NLS-1$
	}

	@Override
	protected Control createContents(Composite parent) {
		// The field editors lay out their own composite: the variables go under it.
		Composite contents = new Composite(parent, SWT.NONE);
		GridLayoutFactory.fillDefaults().applyTo(contents);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(contents);
		super.createContents(contents);
		createEnvironment(contents);
		return contents;
	}

	/** The variables of the MCP server of Eclipse to copy into Claude Desktop, which takes them as a .env file. */
	private void createEnvironment(Composite parent) {
		Label label = new Label(parent, SWT.WRAP);
		label.setText("Environment variables for Claude Desktop (KEY=value, .env format). The token stays the same, " //$NON-NLS-1$
				+ "the port may change when Eclipse restarts: copy them again then."); //$NON-NLS-1$
		GridDataFactory.fillDefaults().grab(true, false).hint(convertWidthInCharsToPixels(60), SWT.DEFAULT)
				.indent(0, convertVerticalDLUsToPixels(4)).applyTo(label);
		Composite row = new Composite(parent, SWT.NONE);
		GridLayoutFactory.fillDefaults().numColumns(2).applyTo(row);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(row);
		variables = new Text(row, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.WRAP);
		GridDataFactory.fillDefaults().grab(true, false)
				.hint(convertWidthInCharsToPixels(60), convertHeightInCharsToPixels(2)).applyTo(variables);
		copy = new Button(row, SWT.PUSH);
		copy.setText("C&opy"); //$NON-NLS-1$
		copy.setToolTipText("Copy the variables for Claude Desktop"); //$NON-NLS-1$
		GridDataFactory.fillDefaults().align(SWT.FILL, SWT.BEGINNING).applyTo(copy);
		copy.addListener(SWT.Selection, event -> copy());
		show(null);
		read();
		refreshLater();
	}

	@Override
	public void setVisible(boolean visible) {
		super.setVisible(visible);
		if (visible && variables != null) {
			read();
		}
	}

	/** Reads the server again, from now on and while the page is open. */
	private void refreshLater() {
		variables.getDisplay().timerExec(refreshMillis, () -> {
			if (!variables.isDisposed()) {
				if (variables.isVisible()) {
					read();
				}
				refreshLater();
			}
		});
	}

	/** Reads the server out of the UI thread, then shows its variables. */
	private void read() {
		if (reading || variables.isDisposed()) {
			return;
		}
		reading = true;
		Display display = variables.getDisplay();
		Job job = Job.create("Looking for the MCP server of Eclipse", (IProgressMonitor monitor) -> { //$NON-NLS-1$
			String read = readLines();
			if (!display.isDisposed()) {
				display.asyncExec(() -> {
					reading = false;
					if (!variables.isDisposed()) {
						show(read);
					}
				});
			}
			return Status.OK_STATUS;
		});
		job.setSystem(true);
		job.schedule();
	}

	/** Reads the server and shows its variables at once, in the UI thread. */
	void refreshNow() {
		show(readLines());
	}

	/** @return the variables of the server, or {@code null} if it does not run or cannot be read */
	private static String readLines() {
		try {
			return lines(environment.get());
		} catch (RuntimeException e) {
			// Not running, as far as the page can tell: never logged, the token could be in the message.
			return null;
		}
	}

	/**
	 * @return the port and the token of the server, one KEY=value per line as in a .env file, or
	 *         {@code null} if the server does not run
	 */
	static String lines(Map<String, String> environment) {
		String port = environment == null ? null : environment.get(EclipseMcp.PORT_VARIABLE);
		String token = environment == null ? null : environment.get(EclipseMcp.TOKEN_VARIABLE);
		if (port == null || port.isEmpty() || token == null || token.isEmpty()) {
			return null;
		}
		return EclipseMcp.PORT_VARIABLE + '=' + port + '\n' + EclipseMcp.TOKEN_VARIABLE + '=' + token;
	}

	private void show(String read) {
		lines = read;
		String text = read == null ? NO_SERVER : read;
		if (!text.equals(shown)) {
			shown = text;
			variables.setText(text);
		}
		copy.setEnabled(read != null);
	}

	private void copy() {
		if (lines == null) {
			return;
		}
		Clipboard clipboard = new Clipboard(copy.getDisplay());
		try {
			clipboard.setContents(new Object[] {lines}, new Transfer[] {TextTransfer.getInstance()});
		} finally {
			clipboard.dispose();
		}
	}
}
