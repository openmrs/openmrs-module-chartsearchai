/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.chartsearchai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.openmrs.module.drugsafety.DrugSafetyConstants;

/**
 * Captures what production code actually logs, so a test can assert the LEVEL an outcome is
 * reported at rather than only its return value.
 *
 * <p>Why this exists: a configured drug-reference source that resolves to zero entries used to be
 * reported exactly as a successful load — {@code log.info("Loaded {} ...", 0)} — which turned the
 * whole drug-safety feature off with nothing at default log levels to say so (issue #149). The
 * return value alone cannot pin that fix: an empty list is the correct fail-safe return in BOTH the
 * healthy-but-empty and the misconfigured case, so the only observable difference is the level. A
 * test that asserts on the WARN's message text instead would let a re-wording silently drop the
 * guard.
 *
 * <p>Attaches a collecting appender to the named logger and, because log4j2 appenders are inherited
 * by descendant loggers, sees everything logged under that name — pass a package name to capture a
 * whole package, or several names to capture a pass that logs from more than one tree
 * ({@link #on(List)}). The level is raised to {@code INFO} for the duration (via {@link Configurator}, so
 * the change lands on the shared logger CONFIG and therefore reaches descendant loggers —
 * {@code Logger.setLevel} would only affect the one instance) and undone on {@link #close()}, which
 * has to undo an INSTALLED config and not only a level — see there.
 * Capturing INFO as well as WARN matters for more than an INFO assertion: a capture that silently
 * received nothing at all would make "no WARN was logged" pass vacuously.
 *
 * <p><b>A negative asserted over a PACKAGE capture has to assert liveness for the LOGGER it is
 * about, not just for the package</b>, and below WARN where that is what it claims: one logger's
 * events can be filtered while the package's neighbours arrive, so "nothing was logged from there"
 * and "nothing is reaching us from there" look identical. Name a line that logger writes below
 * WARN and assert it first — {@code PairChipCapContextTest}'s screening case and
 * {@code ActiveOrderReconciliationTest}'s reconciliation case each do (issue #439). Where that
 * logger writes nothing at the captured level — a check that only WARNs, or any logger at TRACE,
 * which no production line in this module writes — there is no line to name, and the case writes
 * one through that logger itself and asserts it arrived, which asks the same question of the same
 * logger: {@link #receivesFrom}. The disclosure negatives at ADR Decision 102's three sites capture
 * at TRACE and each asks it (issue #443); the two cases named above keep their production-line
 * witness beside it, which shows the pass itself logged.
 *
 * <p>Use with try-with-resources; it is not thread-safe against a concurrent
 * {@link #close()} but the collected event list is.
 */
public final class LogCapture implements AutoCloseable {

	/**
	 * The ROOT logger names of the modules a pass of this module's writes from, for a disclosure negative
	 * whose claim is about every logger a pass writes from: a patient's medication name leaking from a
	 * neighbour's logger is the same disclosure as one leaking from the logger under test (ADR Decision
	 * 102). Two since the drug-safety screen moved to its own module: it runs inside this module's pass
	 * and logs under that module's names (ADR Decision 800). Each is derived from a class in its package
	 * rather than spelled, for the reason {@code DrugReferenceTestSupport.REFERENCE_LOGGERS} gives: a
	 * stale literal leaves a capture receiving nothing, and every negative over it passes vacuously
	 * (issue #443).
	 */
	public static final List<String> MODULE_LOGGERS = Collections.unmodifiableList(Arrays.asList(
			ChartSearchAiConstants.class.getPackage().getName(), DrugSafetyConstants.class.getPackage().getName()));

	private final List<LogEvent> events = Collections.synchronizedList(new ArrayList<LogEvent>());

	private final Appender appender;

	/** One per name captured, each undone on its own terms by {@link #close()}. */
	private final List<Target> targets = new ArrayList<Target>();

	private LogCapture(List<String> loggerNames, Level level) {
		if (loggerNames.isEmpty()) {
			throw new IllegalArgumentException("A capture over no logger name receives nothing");
		}
		for (int i = 0; i < loggerNames.size(); i++) {
			for (int j = 0; j < loggerNames.size(); j++) {
				if (i != j && isFrom(loggerNames.get(i), loggerNames.get(j))) {
					throw new IllegalArgumentException(loggerNames.get(i) + " is beneath " + loggerNames.get(j)
							+ ", so an event beneath both would be captured twice");
				}
			}
		}
		this.appender = new CollectingAppender(events);
		this.appender.start();
		try {
			for (String loggerName : loggerNames) {
				targets.add(new Target(loggerName, level, appender));
			}
		}
		catch (RuntimeException e) {
			close();
			throw e;
		}
	}

	/**
	 * @param loggerName a logger or package name; events from it and every logger beneath it are
	 *            captured
	 */
	public static LogCapture on(String loggerName) {
		return new LogCapture(Collections.singletonList(loggerName), Level.INFO);
	}

	/**
	 * {@link #on(String)} over several names at once, for a pass that logs from more than one tree: the
	 * drug-safety screen runs inside this module's pass but logs under its own module's names (ADR
	 * Decision 800). Each name is raised, captured and restored as {@link #on(String)} does it for one.
	 *
	 * @param loggerNames at least one logger or package name, none beneath another, since an event
	 *            beneath two of them would be captured twice
	 * @throws IllegalArgumentException where {@code loggerNames} is empty or one sits beneath another,
	 *             before any level is raised
	 */
	public static LogCapture on(List<String> loggerNames) {
		return new LogCapture(loggerNames, Level.INFO);
	}

	/**
	 * {@link #on(List)} at a level of the caller's choosing, as {@link #on(String, Level)} is
	 * {@link #on(String)}'s.
	 *
	 * @param loggerNames as {@link #on(List)}
	 * @param level as {@link #on(String, Level)}
	 */
	public static LogCapture on(List<String> loggerNames, Level level) {
		return new LogCapture(loggerNames, level);
	}

	/**
	 * {@link #on(String)} at a level of the caller's choosing, for the outputs whose only surface is a
	 * line logged BELOW info — issue #163's drug-reference ENTRY character total, which exists precisely
	 * because the REST response returns only CITED references and so cannot show what the injected
	 * entries cost, leaving a test no other way to observe it. Say "entry total" and not "the reference
	 * slice": since issue #229 that is a named type ({@code ChartSearchAiUtils.ReferenceSlice}) counting
	 * a strictly larger population — every reference-group record, findings included — and its size IS
	 * now readable from REST, on the audit row. The two are printed side by side on that DEBUG line for
	 * exactly this reason.
	 *
	 * <p>{@code INFO} stays the default rather than becoming a parameter everywhere, because the reason
	 * for it is specific to the assertions this class was built for: see the class javadoc — capturing
	 * INFO alongside WARN is what stops "no WARN was logged" passing vacuously. A caller lowering the
	 * level gets strictly more events, so that protection is not weakened, only widened.
	 *
	 * @param loggerName as {@link #on(String)}
	 * @param level the level to raise the logger CONFIG to for the duration; restored on {@link #close()}
	 */
	public static LogCapture on(String loggerName, Level level) {
		return new LogCapture(Collections.singletonList(loggerName), level);
	}

	/**
	 * Whether an event {@code source}'s own logger writes at {@code level} reaches this capture, asked by
	 * writing one through that logger and looking for it. For the liveness a negative over a package
	 * capture needs (see the class javadoc) at a level the logger's production lines do not reach: a
	 * production line at DEBUG proves nothing about TRACE, and a {@link LoggerConfig} pinning that one
	 * class at DEBUG would leave a negative "at every level" true of nothing below it.
	 *
	 * <p>The witness names the class and the level and carries no patient data, so it cannot redden a
	 * negative asserted over {@link #describeAll()} after it. It stays in the captured events.
	 *
	 * @param source the class whose logger the negative is about
	 * @param level the level to ask about — the level the capture was opened at, for a claim about every
	 *            level it receives
	 */
	public boolean receivesFrom(Class<?> source, Level level) {
		String witness = "liveness witness from " + source.getName() + " at " + level + ", no patient data";
		LogManager.getLogger(source).log(level, witness);
		return hasMessageAt(level, witness);
	}

	/** @return true when at least one captured event was logged at {@code level} or more severe. */
	public boolean hasEventAtOrAbove(Level level) {
		synchronized (events) {
			for (LogEvent event : events) {
				if (event.getLevel().isMoreSpecificThan(level)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * As {@link #hasEventAtOrAbove(Level)}, ignoring events logged by {@code excludedLogger} and the
	 * loggers beneath it.
	 *
	 * <p>It exists for the collision a PACKAGE-scoped capture invites. A case whose claim is that its
	 * own check said nothing captures the package rather than the class, so that the pipeline's own
	 * INFO line proves the capture is live ({@link #on(String)} and this class's javadoc) — and the
	 * cost of that is a negative which also fails when a DIFFERENT check in the package reports a
	 * different property of the same canned answer. Issue #337's third round added a fourth such
	 * check, which is where this first bit.
	 *
	 * <p>Naming the one logger to ignore is deliberately narrower than narrowing the capture to the
	 * caller's own class, which was the other way out: that would give up the assertion's reach over
	 * every OTHER logger in the package, and one of the things these negatives have caught is a WARN
	 * from a neighbour nobody expected. Excluding by name keeps that reach and gives up only the
	 * logger the caller says is another case's subject.
	 *
	 * @param level as {@link #hasEventAtOrAbove(Level)}
	 * @param excludedLogger a logger or package name whose events do not count
	 */
	public boolean hasEventAtOrAbove(Level level, String excludedLogger) {
		return hasEventAtOrAboveExcluding(level, new String[] { excludedLogger });
	}

	/**
	 * The shared walk behind both exclusion arities. A logger matching ANY of {@code excluded} does
	 * not count; a null element excludes nothing, which is what keeps
	 * {@code LogCaptureExclusionTest.aNullExclusionExcludesNothing} the same assertion under the
	 * varargs arity as it was under the single one.
	 */
	private boolean hasEventAtOrAboveExcluding(Level level, String[] excluded) {
		synchronized (events) {
			for (LogEvent event : events) {
				if (!event.getLevel().isMoreSpecificThan(level)) {
					continue;
				}
				boolean ignored = false;
				for (String name : excluded) {
					if (isFrom(event.getLoggerName(), name)) {
						ignored = true;
						break;
					}
				}
				if (!ignored) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * {@link #hasEventAtOrAbove(Level, String)} for a logger named after a class, which is what a
	 * check's logger is.
	 *
	 * <p><b>It exists to give the argument for excluding one logger a single home</b>, and that is
	 * the whole of the reason: two sibling test files had carried a byte-identical constant, a
	 * one-line wrapper and an eight-line justification of it, and ADR Decision 78 predicts a fifth
	 * check meeting the same collision. It is NOT that those callers spelled a class name the
	 * compiler could not check — they wrote {@code …Check.class.getName()} — and the one file that
	 * does pass string literals here ({@code LogCaptureExclusionTest}) names fixture loggers with no
	 * class behind them and could not take this arity. An earlier draft of this paragraph said the
	 * opposite of both.
	 *
	 * <p><b>It became varargs when the predicted fifth check arrived</b> (issue #395). The paragraph
	 * above forecast one more collision and got the arity wrong: two of the checks in that package now report
	 * different properties of one canned answer, so a case whose subject is a third has two loggers
	 * to name and not one. Widening the arity is what keeps each such negative the assertion it was
	 * — reach over every OTHER logger in the package, given up only for the ones the caller says are
	 * other cases' subjects — where the alternative was narrowing those captures to the caller's own
	 * class and giving that reach up wholesale. A sixth check needs no further change here.
	 *
	 * @param level as {@link #hasEventAtOrAbove(Level)}
	 * @param excludedLoggers the classes whose loggers' events do not count. Empty excludes nothing
	 *            and is the same question {@link #hasEventAtOrAbove(Level)} asks; a null element
	 *            excludes nothing, as the string arity's null does
	 */
	public boolean hasEventAtOrAbove(Level level, Class<?>... excludedLoggers) {
		String[] names = new String[excludedLoggers == null ? 0 : excludedLoggers.length];
		for (int i = 0; i < names.length; i++) {
			names[i] = excludedLoggers[i] == null ? null : excludedLoggers[i].getName();
		}
		return hasEventAtOrAboveExcluding(level, names);
	}

	/** @return whether {@code loggerName} IS {@code ancestor} or sits beneath it — the same
	 *          "and every logger beneath it" relation {@link #on(String)} captures by, so an
	 *          exclusion cannot cover more or less than a capture of the same name would. The dot
	 *          test is what stops {@code …FidelityChecker} being read as beneath
	 *          {@code …FidelityCheck}. */
	private static boolean isFrom(String loggerName, String ancestor) {
		return loggerName != null && ancestor != null
				&& (loggerName.equals(ancestor) || loggerName.startsWith(ancestor + "."));
	}

	/** @return the formatted messages captured at exactly {@code level}, in order. */
	public List<String> messagesAt(Level level) {
		List<String> out = new ArrayList<String>();
		synchronized (events) {
			for (LogEvent event : events) {
				if (level.equals(event.getLevel())) {
					out.add(event.getMessage().getFormattedMessage());
				}
			}
		}
		return out;
	}

	/**
	 * @return whether one captured message at {@code level} carries every one of {@code needles}.
	 *
	 *         <p>Here rather than copied per suite: every assertion the two fidelity checks make is a
	 *         {@code contains} over a log line, so a change to how {@link #messagesAt} renders a
	 *         message, or to the line a check emits, must be able to redden both files at once. Two
	 *         private copies of this loop is how it would instead leave one of them silently matching
	 *         nothing — a green test, not a red one.
	 */
	public boolean hasMessageAt(Level level, String... needles) {
		for (String message : messagesAt(level)) {
			boolean all = true;
			for (String needle : needles) {
				all = all && message.contains(needle);
			}
			if (all) {
				return true;
			}
		}
		return false;
	}

	/**
	 * @return whether any captured event at exactly {@code level} carries a throwable.
	 *
	 *         <p>For a rule about the stack TRACE rather than the message or the level — issue #247
	 *         drops the trace from the one cause that repeats forever (a role missing an
	 *         {@code @Authorized} privilege, whose message already names the privilege) and keeps it
	 *         for every other, where the trace is the diagnosis. The level assertions beside this
	 *         one cannot see that difference: both branches log at WARN.
	 */
	public boolean hasThrowableAt(Level level) {
		synchronized (events) {
			for (LogEvent event : events) {
				if (level.equals(event.getLevel()) && event.getThrown() != null) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * @return every captured event rendered as {@code LEVEL message [thrown TYPE: message …]}, for
	 *         assertion failure text — and, since issue #439's fourth review round, as the whole of
	 *         what a disclosure negative asserting "no captured line names X" actually sees.
	 *
	 *         <p>The throwable's TYPE is included because a rule about whether a trace is attached
	 *         (issue #247) is otherwise invisible in a failure message. Its MESSAGE is included
	 *         because log4j writes that to the log as well, so text attached to a diagnostic
	 *         exception is a channel this rendering used to hide: with the type alone, a probe
	 *         attaching each withheld chip's detail to the screening cap WARN put six of one
	 *         patient's medication names in the log and left that site's own negative green
	 *         (measured 2026-09-16 — the negatives for the other two sites never see that line, so
	 *         their staying green measured nothing). With the message rendered, a probe at each of
	 *         ADR Decision 102's three sites reddens the negative for the site it was added to.
	 *         Causes and suppressed throwables are rendered for the same reason, being that channel
	 *         one frame down. Stack FRAMES are not rendered, and no assertion anywhere reads this
	 *         for them.
	 *
	 *         <p>Widening what this renders can only make an existing {@code assertFalse(…contains)}
	 *         over it stricter, which is why the fix went here rather than into a second accessor the
	 *         three negatives would each have had to remember to call.
	 */
	public List<String> describeAll() {
		List<String> out = new ArrayList<String>();
		synchronized (events) {
			for (LogEvent event : events) {
				out.add(event.getLevel() + " " + event.getMessage().getFormattedMessage()
						+ describeThrown(event.getThrown()));
			}
		}
		return out;
	}

	/**
	 * @return {@code thrown} and everything reachable from it by cause and suppression, each as its
	 *         type and its message, or the empty string where there is no throwable. Identity-checked
	 *         against what has already been rendered, because {@code getCause()} is free to return a
	 *         throwable already on the walk.
	 */
	private static String describeThrown(Throwable thrown) {
		if (thrown == null) {
			return "";
		}
		StringBuilder rendered = new StringBuilder(" [thrown");
		List<Throwable> seen = new ArrayList<Throwable>();
		List<Throwable> pending = new ArrayList<Throwable>();
		pending.add(thrown);
		while (!pending.isEmpty()) {
			Throwable next = pending.remove(0);
			if (next == null || seen.contains(next)) {
				continue;
			}
			seen.add(next);
			rendered.append(' ').append(next.getClass().getName());
			if (next.getMessage() != null) {
				rendered.append(": ").append(next.getMessage());
			}
			pending.add(next.getCause());
			for (Throwable suppressed : next.getSuppressed()) {
				pending.add(suppressed);
			}
		}
		return rendered.append(']').toString();
	}

	/**
	 * @return whether {@code loggerName} has a {@link LoggerConfig} of its OWN, as opposed to
	 *         inheriting an ancestor's. {@code getLoggerConfig} answers with the nearest config at or
	 *         above the name, so the name test is the whole question.
	 */
	private static boolean hasOwnConfig(Configuration configuration, String loggerName) {
		LoggerConfig config = configuration.getLoggerConfig(loggerName);
		return config != null && loggerName.equals(config.getName());
	}

	/**
	 * Restores what the constructor changed, and that is two different things.
	 *
	 * <p><b>A level, where the named logger had a {@link LoggerConfig} of its own.</b> Something else
	 * owns that config — the log4j configuration, or an outer capture of the same name — and its level
	 * is not this capture's to drop.
	 *
	 * <p><b>The whole config, where it did not.</b> {@code Configurator.setLevel} INSTALLS a config for
	 * a name that has none, and setting a level back on it leaves it installed for the life of the JVM.
	 * A descendant's config wins over its package's, so one left behind makes a later capture of the
	 * PACKAGE blind to that one logger's events below the level it was left at — the appender is
	 * reached, the event is filtered before it. Every negative asserted over a package capture then
	 * passes vacuously, decided by nothing but which test file surefire ran first (issue #439's third
	 * review round; {@link LogCaptureRestorationTest} holds both directions).
	 *
	 * <p>Removing is what every caller already expected: {@link #restoreLevel} was read as the
	 * EFFECTIVE level, which for a name with no config of its own is the ancestor's, so pinning it
	 * back produced the same effective level that removal produces — and keeps producing it if that
	 * ancestor later changes. What removal drops is only the config's precedence over the package.
	 */
	@Override
	public void close() {
		for (Target target : targets) {
			target.close(appender);
		}
		appender.stop();
	}

	/** One captured name: the logger the appender is attached to, and what {@link LogCapture#close()}
	 *  needs to undo raising it. */
	private static final class Target {

		private final String loggerName;

		private final Logger logger;

		private final Level restoreLevel;

		/** Whether {@code loggerName} already had a {@link LoggerConfig} of its own before this capture
		 *  raised it — which is what decides whether {@link LogCapture#close()} restores a level or
		 *  removes the config this capture caused log4j to install. See there. */
		private final boolean ownConfigExisted;

		private Target(String loggerName, Level level, Appender appender) {
			this.loggerName = loggerName;
			Logger target = (Logger) LogManager.getLogger(loggerName);
			this.restoreLevel = target.getLevel();
			this.ownConfigExisted = hasOwnConfig(target.getContext().getConfiguration(), loggerName);
			Configurator.setLevel(loggerName, level);
			this.logger = (Logger) LogManager.getLogger(loggerName);
			this.logger.addAppender(appender);
		}

		private void close(Appender appender) {
			logger.removeAppender(appender);
			if (ownConfigExisted) {
				Configurator.setLevel(loggerName, restoreLevel);
			}
			else {
				LoggerContext context = logger.getContext();
				context.getConfiguration().removeLogger(loggerName);
				context.updateLoggers();
			}
		}
	}

	private static final class CollectingAppender extends AbstractAppender {

		private final List<LogEvent> sink;

		CollectingAppender(List<LogEvent> sink) {
			super("chartsearchai-log-capture", null, null, true, Property.EMPTY_ARRAY);
			this.sink = sink;
		}

		@Override
		public void append(LogEvent event) {
			sink.add(event.toImmutable());
		}
	}
}
