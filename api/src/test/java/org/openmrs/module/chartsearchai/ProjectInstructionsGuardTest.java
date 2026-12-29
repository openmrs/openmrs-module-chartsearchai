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

import static org.junit.jupiter.api.Assertions.fail;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.ListBlock;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.junit.jupiter.api.Test;

/**
 * Build-time guard on the project instructions — the root {@code CLAUDE.md} every session
 * reads, and every nested one named in {@link #SIZE_BUDGETS}.
 *
 * <p>It exists because that file rotted once, measurably. It grew from 5 KB to 159 KB in
 * twenty-six days by accreting rejected alternatives, measured ratios and review-round
 * narrative, until 94% of it was one subsystem and a single bullet ran to 39,603 characters
 * — while {@code docs/adr.md} and the javadoc already held the same reasoning. Nothing
 * noticed, because prose has no compiler. The 2026-08-31 trim cut it to 70 KB and added a
 * "Documenting a decision" section saying where a rule goes and where its evidence goes;
 * this test is what stops that section from being the only thing standing against a repeat.
 * It had regrown to its cap within six days of that trim, which is what prompted the
 * 2026-09-06 split: the drug-safety rules were 77% of it and now sit beside their own code.
 *
 * <p>Every check here corresponds to a defect actually found during that trim's review
 * rounds, and each one is a defect that no human reading catches reliably: a pointer that
 * no longer resolves, an identifier elided into ungreppable form, a suite total that went
 * stale the next time someone added a test. The checks are deliberately mechanical. What
 * they cannot see is whether the prose is TRUE — only that its pointers land and its
 * figures are not of the kind that rot.
 *
 * <p>None of these is a style preference. If one fires, the fix is to correct the file, not
 * to relax the rule — except the two that guard a quantity,
 * {@link #theProjectInstructionsStayWithinTheirSizeBudget} and
 * {@link #noBulletCarriesMoreProseThanItsBudget}, whose budgets are tripwires that may be
 * moved deliberately, in this file, with a reason.
 */
public class ProjectInstructionsGuardTest {

	private static final Path REPO_ROOT = ModuleSourceRoot.repoRoot();

	private static final Path ROOT_INSTRUCTIONS = REPO_ROOT.resolve("CLAUDE.md");

	/**
	 * The rules of {@code api/impl}: the local-LLM subprocess's, and since 2026-12-22 (ADR Decision
	 * 851) chartsearchai's rules for asking the drug-safety side and stating what it found.
	 */
	private static final Path IMPL_INSTRUCTIONS = REPO_ROOT
			.resolve("api/src/main/java/org/openmrs/module/chartsearchai/api/impl/CLAUDE.md");

	private static final Path ADR = REPO_ROOT.resolve("docs/adr.md");

	/**
	 * Every instruction file this guard binds, with its own size budget in bytes.
	 *
	 * <p>Trip points for unexplained growth, not targets. Before the 2026-09-06 split there was
	 * one file and one budget, and the budget had been raised twice to keep up with a file that
	 * had regrown to its cap within six days of a trim. Splitting it changed which number matters:
	 * the ROOT budget is the one paid by every session, and it is the one to defend. The reference
	 * budget is paid only by sessions that open that package.
	 *
	 * <p>So do not read the two together as a raise on the old 86,000. The per-session cost of the
	 * instructions fell by roughly three quarters at the split; what these two numbers do is keep
	 * each file from growing back independently.
	 *
	 * <p>Raising either is legitimate and expected eventually. Doing it in the same commit as the
	 * prose that overflowed it is not — that is the accretion, with the tripwire moved out of its
	 * way. Measure with {@code wc -c} on the file itself rather than differencing a figure quoted
	 * in a previous commit; every such figure written here has gone stale.
	 *
	 * <p>These are BYTES; the cost they stand in for is TOKENS, and the ratio here is not the
	 * usual one. Measured on the pre-split file through the harness's own context accounting,
	 * 85,984 bytes were 31.6k tokens — about 2.7 bytes per token, where ordinary prose runs
	 * nearer 4. Backticked identifiers, camelCase method names and em-dashes are why. So price a
	 * kilobyte here at roughly 370 tokens rather than 250 before deciding a budget is generous.
	 *
	 * <p><b>The reference budget was raised from 72,000 to 75,000 on 2026-09-07, and the raise is
	 * recorded rather than quietly taken.</b> The paragraph above calls a raise in the same commit as
	 * the prose that overflowed it illegitimate, and this is the state it did not cover: two branches
	 * each added one rule, and the first to merge (#379) left the file 19 bytes under the cap, so the
	 * second (#280) could not record a rule of any size. Trimming came first and is what makes the
	 * number honest — #280 folded its own new sub-bullet into the one above it, which framed the same
	 * decision twice, and cut its amendment to the chart-read bullet — and the residue that would not
	 * fit was a directive, not evidence. What 75,000 buys is the couple of ordinary rules the
	 * principle below asks for; it is a ratchet still, and the direction to move it is down.
	 *
	 * <p><b>Raised again, from 75,000 to 76,000, on 2026-09-09 — and it is the same state, which is
	 * the useful part.</b> #388's contraindication-lead sub-bullet and #395's finding-extent bullet
	 * were each written to fit, on branches that did not see each other; merging them left the file
	 * 300 bytes over, having added no prose in the merge at all. Trimming came first here too, and
	 * only on the newer of the two: #395's bullet gave up the gloss on what its two numbers assert
	 * (its own decision already names {@code ChartSearchService.FindingCitationExtent} as canonical
	 * for that) and the "three populations" reason for its never-derive rule, which ADR Decision 83
	 * carries. That recovered 155 bytes and left 145 of residue that is two directives, which is
	 * what the raise buys. It does not buy the couple of ordinary rules the principle below asks
	 * for — #397's own directive went in behind it and the file sits close to the cap again — and
	 * that is stated rather than left to be discovered by the next ticket to trip this.
	 * <b>Twice in three days is the signal, and it is not that the number is too small</b> — it is
	 * that two branches adding one rule each cannot both land, and the answer stays trimming rather
	 * than a bigger number, because the direction is still down.
	 *
	 * <p><b>The ROOT budget was raised from 23,000 to 24,000 on 2026-09-13, and it is the first raise
	 * this file has taken — the two above are the reference file's.</b> Issue #294's remedy adds one
	 * rule spanning three packages, so it has no nested file to sit in, and the root file was 10 bytes
	 * under the cap. Trimming came first and recovered 222 bytes, all of it evidence with a home the
	 * bullet already cited: two defeated sweeps in the prose-fidelity bullet (ADR Decision 61 says how
	 * each was defeated), the throw mechanism in the order-currency bullet (Decisions 46/47), and the
	 * #178 anecdote on the search-mode bullet. The residue is a directive — which stamp is read, that
	 * it is UNVERIFIABLE rather than demote-only, and the two ways to blank the named record's verdict
	 * — so it belongs here rather than in the decision it points at.
	 *
	 * <p><b>What 24,000 buys is about 300 bytes, which is NOT the tenth the principle below asks for,
	 * and that is stated rather than left to be found.</b> It is the same state the reference file has
	 * been in twice: the next branch to add an ordinary rule here trips this again, and the answer
	 * stays trimming, because the direction for the root file — the only one every session pays for —
	 * is still down.
	 *
	 * <p><b>The ROOT budget was raised again, from 24,000 to 25,000, on 2026-09-14 — and it is the
	 * state the paragraph above predicted, one ticket later.</b> Issue #315's remedy adds one rule
	 * spanning four packages, so it has no nested file to sit in, and the root file was 23,992 bytes
	 * against the 24,000-byte cap when that was measured, at base {@code 53498c02} — named because the
	 * figure tracks a file two branches append to, and a merge from {@code main} moved it by 20 bytes
	 * while this branch was in review. Trimming came first and recovered 401 bytes: the rationale for the {@code isEmpty()}
	 * directive (which {@code QueryStoreChartBuilder.OrderCurrency}'s class javadoc carries — an
	 * earlier form of this sentence credited Decisions 46/47 for it, and review measured that neither
	 * decision says anything about the active-order set being empty), the WHY of the
	 * {@code describesEndedOrder} AND-ing (Decision 46, which the order-currency bullet already
	 * cites), what {@code injectRecords} does to the chart on the search-mode bullet, and two
	 * sub-bullets of the order-currency group folded into the ones above them, which framed one thing
	 * twice — the #280 move. The residue is 400 bytes and it is a
	 * directive: which accessor supplies the date, that its asymmetry with the currency mark is
	 * enumerated in one named javadoc rather than here, the published key and its producer, and that
	 * {@code []} is not a certificate.
	 *
	 * <p><b>Four raises now, three of them in eight days, and the pattern is worth naming rather
	 * than repeated.</b> Every one followed real trimming and every one was spent by the next
	 * ordinary ticket. That is not a number problem: the root file is the union of every rule that
	 * binds more than one package, and this module adds such rules faster than it retires them. This
	 * paragraph advised the next reader to trip this to consider whether the chart-assembly rules have become a
	 * package's worth of their own — {@code serializer/} is where both order stamps and the mapping
	 * ladder live — before trimming a fifth time, because a split is the move that made the
	 * drug-safety budget tractable and no amount of trimming has made this one so.
	 * <b>That split was then considered, on 2026-09-24, and rejected (issue #432), so do not re-propose it on
	 * the same grounds:</b> the chart-assembly rules bind {@code api/impl} — their writer
	 * {@code QueryStoreChartBuilder}, and {@code ChartBuildingStrategy} — as well as the carriers in
	 * {@code serializer/}, and a rule binding two packages belongs in the root file by that file's own
	 * placement criterion.
	 *
	 * <p><b>The reference budget was raised from 76,000 to 76,500 on 2026-09-23</b> (issues #391 Part B
	 * and #473), in the state the 2026-09-07 paragraph above describes: the file sat 2 bytes under the
	 * cap at base {@code 997099a6}, so no rule of any size could land. Trimming came first — the
	 * synthetic-chip bullet gave up its parenthetical reason, which ADR Decision 60's rejected
	 * alternatives already carry — and the new rule was cut to its directive (which method, one chip per
	 * condition naming every partner, a caution, never in the pair extent), its evidence going to ADR
	 * Decision 111 and the method's javadoc. The residue that would not fit is that directive.
	 *
	 * <p><b>The reference budget was raised from 76,500 to 77,000 on 2026-09-29</b> (issue #548), in the
	 * same state: the file measured 76,494 bytes at base {@code c718bc65}, 6 under the cap, so no pointer
	 * of any size could land. Raised in a commit of its own, while the file still fit the number being
	 * replaced, and the rule that followed it was cut to its directive — one clause on an existing
	 * bullet — its evidence going to ADR Decision 129 and the javadoc of
	 * {@code DrugSafetyValidator.alreadyInSeveralOrders}.
	 *
	 * <p><b>The reference budget was raised from 77,000 to 77,500 on 2026-12-04</b> (ADR Decision 826), in
	 * the same state: the file measured 76,988 bytes at base {@code 24cc98fdc}, 12 under the cap, so no
	 * pointer of any size could land. Raised in a commit of its own, while the file still fit the number
	 * being replaced, and the rule that followed it is its directive and two pointers, its evidence going to
	 * that decision and the class javadoc of {@code SafetyCheckRequest}.
	 *
	 * <p><b>The reference budget was raised from 77,500 to 78,000 on 2026-12-16</b> (ADR Decision 843), in the
	 * same state: the file measured 77,498 bytes at base {@code 43543c5d3}, 2 under the cap, and the split of
	 * the package's test classes that held both sides' tests moves tests the file cites into new classes.
	 * Re-pointing those citations, and naming a chart half beside the side half where both pin a rule, costs
	 * 178 bytes. Raised in a commit of its own, while the file still fit the number being replaced. Nothing was
	 * trimmed for it: the growth is the same pointers re-addressed, not a rule, and trimming unrelated prose in a
	 * change that moves tests would mix two reviews in one.
	 * <b>What 78,000 leaves is 324 bytes, which is NOT the tenth the principle below asks for, and that is
	 * stated rather than left to be found:</b> the next rule added to that file trips the cap.
	 *
	 * <p><b>The reference budget was raised from 78,000 to 79,000 on 2026-12-18</b> (ADR Decision 847), in the same
	 * state: the file measured 77,996 bytes at base {@code 5b137daac}, 4 under the cap, so no pointer of any size could
	 * land. Raised in a commit of its own, while the file still fit the number being replaced, and the rule that
	 * followed it is its directive and the four tests that pin it, 704 bytes, its evidence going to that decision.
	 * <b>What 79,000 leaves is 300 bytes, again NOT the tenth the principle below asks for:</b> the next rule added to
	 * that file trips the cap.
	 *
	 * <p><b>The reference budget was raised from 79,000 to 80,500 on 2026-12-18</b> (ADR Decision 849), in the same
	 * state: the file measured 78,852 bytes at base {@code 09c5393f0}, 148 under the cap, and the move adds 1,448 bytes,
	 * the header's naming of the classes it takes to {@code api/impl} and the rule naming the guards that keep what the
	 * package kept from them. Raised in a commit of its own, while the file still fit the number being replaced.
	 * <b>What 80,500 leaves is 200 bytes, still NOT the tenth the principle below asks for.</b> ADR Decision 850's
	 * extension of the rule on what the side may bind to, to its tests, took 116 of them on 2026-12-22, leaving 84:
	 * the next rule added to that file trips the cap.
	 *
	 * <p><b>The reference budget was lowered from 80,500 to 64,200 on 2026-12-22</b> (ADR Decision 851): the split of
	 * that file took chartsearchai's rules for asking the drug-safety side to {@code api/impl}'s, and it measured
	 * 58,315 bytes after it, so the number is its size and a tenth, rounded up to the next hundred.
	 *
	 * <p>One principle sets both: headroom of roughly a tenth — a couple of ordinary rules, not a
	 * section. Both were set at the split, a little under a tenth above what each file measured once
	 * {@link #noBulletCarriesMoreProseThanItsBudget} had been satisfied — room for a few rules, not
	 * for a section. Deliberately not tighter, and the first draft of this split got that wrong: the
	 * drug-safety file is where this module's active work adds rules, so a budget tripping on an
	 * ordinary ticket would be raised in the same commit as the prose that overflowed it, which is
	 * the one move the paragraph above calls illegitimate. A tripwire nobody respects catches
	 * nothing. They are ratchets even so: the direction to move them is down, and the root one —
	 * the only one every session pays for — is where that is worth the effort.
	 */
	private static final Map<Path, Integer> SIZE_BUDGETS = budgets();

	private static Map<Path, Integer> budgets() {
		Map<Path, Integer> m = new LinkedHashMap<>();
		m.put(ROOT_INSTRUCTIONS, 25_000);
		// The local-LLM subprocess rules (#445). The principle above asks for headroom of roughly a
		// tenth; the first two drafts of this entry said it had that and did not — the second
		// announced the correction while repeating the arithmetic of the first, which a review
		// round caught (#461) — so the number is what the stated derivation gives rather than what
		// it was thought to give: read the file's size and add a tenth, rounded up to the next
		// hundred. Raised while the file still fits the number being replaced, which is what keeps
		// the correction from being the move the paragraph above forbids. Raised again to 5,300 on
		// 2026-12-18 (ADR Decision 849) by the same derivation, in a commit of its own while the file
		// still fit 4,300 (4,287 bytes at base 09c5393f0): the move brought nine classes of
		// chartsearchai's beside this file, which now names them and points at the drug-safety rules
		// that bind them, and the file measured 4,805 bytes with that pointer. Raised again to 39,700 on
		// 2026-12-22 (ADR Decision 851) by the same derivation, in a commit of its own while the file still
		// fit 5,300 (4,805 bytes at base 865bb5bcd): the split of the drug-safety instruction file brings
		// chartsearchai's rules for asking the drug-safety side and stating what it found beside the code
		// they bind, here, and the file measured 36,031 bytes with them.
		m.put(IMPL_INSTRUCTIONS, 39_700);
		return m;
	}

	/**
	 * The most prose one bullet may carry, in bytes, excluding its trailing pointer run.
	 *
	 * <p>A ratchet, meant to come down. It is set where it bites without forcing the deletion of
	 * DIRECTIVES: the bullets it reddens carry measured figures, refuted alternatives and
	 * review-round history that {@code docs/adr.md} and the cited javadoc already hold, which is
	 * exactly what the "Documenting a decision" section says must live there instead.
	 *
	 * <p>Two things this cap deliberately does not measure, both learned by measuring before
	 * choosing the number. It excludes the pointer tail after the last {@code →}, because those
	 * ADR and test-name citations are the pointers the rest of this guard exists to keep resolving
	 * — capping a bullet's total length prices its pointers as if they were prose and pressures
	 * their removal. And it is per BULLET, so it can be satisfied by splitting one bullet into two
	 * rather than by cutting anything; that is a real limitation, and the file-level budgets above
	 * are what stands behind it.
	 *
	 * <p>It sits close to the largest bullets, and that is not the oversight it looks like beside
	 * the file budgets above, which carry about a tenth of headroom. The two differ in what a
	 * maintainer DOES when they fire. A file over budget is answered by raising a number, so slack
	 * is what keeps that number honest. A bullet over budget is answered by moving its evidence to
	 * the decision it already cites, or by giving each of its rules a sub-bullet — the shape the
	 * instructions prescribe anyway. That remedy improves the file, so tripping this is productive
	 * where tripping the other is friction. Do not buy quiet here by raising the cap.
	 */
	private static final int MAX_BULLET_PROSE_BYTES = 1_600;

	/**
	 * Where a cited symbol may be found. {@code eval/} is not decoration — the safety-probe
	 * scorer is Python, and the instructions name its functions and case lists
	 * ({@code CAUTION_LEAD_CASES}, {@code caution_led}); scoping this to the Java modules
	 * alone reported five false violations when this guard was first prototyped.
	 */
	private static final List<String> SOURCE_ROOTS = List.of("api/src", "omod/src", "eval",
			"api/target/drugsafety/sources", "api/target/drugsafety/test-sources");

	/**
	 * The {@link #SOURCE_ROOTS} that are the drugsafety module's sources and test sources, which the build unpacks from
	 * the jars this module compiles and tests against (ADR Decision 858), so a symbol of the drug-safety checks resolves
	 * where it resolved while the checks were this module's: read whole, the build's folder they sit in notwithstanding.
	 * Missing, they resolve nothing, and a citation of the checks fails rather than passes.
	 */
	private static final List<String> DRUGSAFETY_SOURCE_ROOTS = List.of("api/target/drugsafety/sources",
			"api/target/drugsafety/test-sources");

	/**
	 * The drugsafety module's copy of this guard, in its test sources, which spells the miscites {@link #MISCITES}
	 * shows the check and imports what this guard imports: left out of the corpus and of the sources read, as this
	 * class's own source is, or a miscite would resolve against its spelling there.
	 */
	private static final Path DRUGSAFETY_GUARD = REPO_ROOT.resolve(
			"api/target/drugsafety/test-sources/org/openmrs/module/drugsafety/ProjectInstructionsGuardTest.java")
			.normalize();

	/**
	 * Whether {@code path}, found under the source root {@code root}, is the module's: no file under a build's
	 * {@code target}, a directory whose name starts with a dot, or a Python environment, which holds
	 * {@code pyvenv.cfg} under whatever name {@code python3 -m venv} gave it, is. Read, a virtual environment under
	 * {@code eval} made pip's {@code String} and {@code Link} classes of {@code eval}'s Python, so {@code String.value}
	 * passed, and so did a member pip's {@code Link} has and the module's lacks.
	 */
	private static boolean isTheModulesSource(Path root, Path path) {
		if (path.toString().contains("/target/")) {
			return false;
		}
		for (Path dir = path.getParent(); dir != null && dir.startsWith(root) && !dir.equals(root);
				dir = dir.getParent()) {
			if (dir.getFileName().toString().startsWith(".") || Files.exists(dir.resolve("pyvenv.cfg"))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * A backticked span may carry an ellipsis only where the ellipsis is part of a literal
	 * the module really prints. {@code [ATC …]} is the stand-in rendered for an order the
	 * dataset cannot name; it is a value, not an abbreviation of one.
	 */
	private static final Pattern LEGITIMATE_ELISION = Pattern.compile("\\[ATC\\s*[.…]");

	// --- Rules ---

	/**
	 * Every instruction file this guard binds is reachable from the root one. The split put the
	 * drug-safety rules beside their code, on the hope that a tool reading that code picks them up
	 * too. Nothing guarantees it: that behaviour varies by tool, and a session that greps and edits
	 * through shell commands may never open the directory. So the root file must NAME the nested
	 * one; that pointer is the only thing that makes these rules mandatory rather than merely
	 * available, and it is one search-and-replace away from being lost.
	 */
	@Test
	public void everyNestedInstructionFileIsPointedAtFromTheRootFile() throws IOException {
		String root = Files.readString(ROOT_INSTRUCTIONS, StandardCharsets.UTF_8);
		List<String> violations = new ArrayList<>();
		for (Path file : SIZE_BUDGETS.keySet()) {
			if (file.equals(ROOT_INSTRUCTIONS)) {
				continue;
			}
			if (!Files.exists(file)) {
				violations.add("instruction file " + rel(file) + " does not exist");
				continue;
			}
			if (!root.contains(rel(file))) {
				violations.add("CLAUDE.md does not name " + rel(file)
						+ " — an unreferenced instruction file is one no session is told to read");
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * No bullet carries more prose than {@link #MAX_BULLET_PROSE_BYTES}, excluding its pointer
	 * tail. This is the check aimed at the shape the growth actually took: not many new rules, but
	 * existing ones swelling as each review round appended what it had just learned, until a single
	 * bullet ran to 39,603 characters and nobody could tell the directive from the argument for it.
	 *
	 * <p>What a firing bullet needs is not compression. It is the split the "Documenting a decision"
	 * section already prescribes — the imperative stays, the measurement and the refuted alternative
	 * move to the ADR decision or the javadoc the bullet already points at. If the pointer does not
	 * exist yet, write it first; deleting evidence that has no other home is how a rule becomes
	 * unfollowable.
	 */
	@Test
	public void noBulletCarriesMoreProseThanItsBudget() throws IOException {
		List<String> violations = new ArrayList<>();
		for (Map.Entry<Path, String> file : eachInstructionFile().entrySet()) {
			for (Bullet b : bullets(file.getValue())) {
				int size = b.prose.getBytes(StandardCharsets.UTF_8).length;
				if (size > MAX_BULLET_PROSE_BYTES) {
					violations.add(rel(file.getKey()) + " line " + b.line + ": bullet carries " + size
							+ " bytes of prose, over the " + MAX_BULLET_PROSE_BYTES + "-byte budget by "
							+ (size - MAX_BULLET_PROSE_BYTES) + " — \"" + b.title()
							+ "\". Move its evidence to docs/adr.md or to the javadoc it cites; keep the directive.");
				}
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * No test-suite total, in any of the shapes this file has used. Six of them — 1058,
	 * 1171, 1173, 1192, 1347/1350 and 1585 — were quoted as denominators and every one had
	 * gone stale by the time the trim read them, against a suite that then held about 1596
	 * {@code @Test} methods. A stale denominator is worse than no denominator: it tells a
	 * maintainer a measurement still holds when it does not.
	 *
	 * <p>Scoped to counts of TESTS and cases, deliberately. A figure that does not move with
	 * the code — "939 level-4 names in the WHO index", in the nested instructions — is allowed
	 * by the file's own rule and must not fire here. The Bash-output run's "33 of 329 Bash
	 * calls" was the other example and no longer sits in a guarded file: the #305 trim needed
	 * the room, and docs/adr.md Appendix A carries the figure with its date.
	 */
	@Test
	public void theProjectInstructionsQuoteNoTestSuiteTotal() throws IOException {
		Pattern p = Pattern.compile("\\b(?:all\\s+)?\\d{3,5}(?:\\s*/\\s*\\d{3,5})?\\s+(?:api\\s+|unit\\s+)?"
				+ "(?:tests?|test\\s+methods|cases)\\b|\\b\\d{3,5}\\s+of\\s+\\d{3,5}\\s+tests?\\b",
				Pattern.CASE_INSENSITIVE);
		List<String> violations = new ArrayList<>();
		for (Map.Entry<Path, String> file : eachInstructionFile().entrySet()) {
			Matcher m = p.matcher(file.getValue());
			while (m.find()) {
				violations.add(rel(file.getKey()) + ": suite total \"" + m.group().trim()
						+ "\" — counts of tests go stale; state the named test instead, or put the figure in docs/adr.md with its date");
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * No identifier abbreviated into a form nobody can grep. Two shipped in the trim's own
	 * first draft and survived several review rounds because a verification regex silently
	 * skipped what it could not parse: a test cited as {@code .aFoldedClassSentenceAbout…}
	 * and a constant as {@code ..._CROSS_REACTIVITY_FILE_PATH}, whose real name is
	 * {@code DEFAULT_DRUG_REFERENCE_CROSS_REACTIVITY_FILE_PATH}. Both looked like pointers
	 * and neither led anywhere.
	 */
	@Test
	public void everyBacktickedIdentifierIsSpelledInFull() throws IOException {
		List<String> violations = new ArrayList<>();
		for (Map.Entry<Path, String> file : eachInstructionFile().entrySet()) {
			Matcher m = Pattern.compile("`[^`\\n]*`").matcher(file.getValue());
			while (m.find()) {
				String span = m.group();
				boolean elided = span.contains("...") || span.contains("…");
				if (elided && !LEGITIMATE_ELISION.matcher(span).find()) {
					violations.add(rel(file.getKey()) + ": elided identifier " + span
							+ " — spell it in full so it can be grepped, or it is not a pointer");
				}
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * Every backticked code symbol resolves in the source, and one naming a class the guard reads resolves in
	 * THAT class, up to a field or an enum constant it runs through, whose value is not read. This is what makes
	 * the file pointers rather than prose: a cited method that no longer exists is a rule nobody can follow to its
	 * implementation, and one that exists only in another class sends the reader to the wrong one. A span is a
	 * name, as {@code Foo.bar}, or a call, as {@code Foo.bar()} or {@code Foo.bar(text, citations)}, whose
	 * arguments are not read.
	 *
	 * <p><b>Where a citation names a type the guard finds</b> — by its first segment, or by the qualified name its
	 * segments spell through the first that starts with a capital, as {@code java.text.Normalizer} — each
	 * further segment must be what a type of that name has: a member type to descend into or, last, a
	 * method, field or enum constant, or {@code class}. A field, an enum constant or {@code class} may have
	 * more segments after it, as {@code Locale.ROOT.toString} does: they name what its value has, which the
	 * guard does not read, so they keep the check any other symbol has. The module's own types are read as javac parses
	 * {@link #SOURCE_ROOTS} in the language of the release the build compiles the module for ({@link #parsedSources}),
	 * so they have what they declare, an enum its
	 * {@code values} and {@code valueOf} too, which the language declares in every enum, and a member a
	 * type only inherits does not resolve, an enum's {@code name} among them, {@code Object}'s methods
	 * apart: cite the class that declares it. A public type from outside the module, or a public or
	 * protected member type of one — by its simple name one the sources import, one in a package they import
	 * a type from where this module's test classpath holds it, as core's {@code OrderService} is, or one in
	 * {@code java.lang}, this class's own imports apart, as they serve its reading of the files, and by its
	 * qualified name any other, the JDK's among
	 * them — has its public and protected members, inherited ones too, an
	 * interface's static methods apart: the JDK's as javac declares them for the release the build compiles
	 * the module for ({@link #compiledRelease}), in the packages it exports, and any other's as reflection
	 * reads them, but for what it inherits from one of the JDK's, which is what the release declares, so JDKs 17
	 * and 21 read them alike, off the release's API data; JDK 11, compiling for its own release, reads its own
	 * image, which holds too what an update of it added, as {@code com.sun.jndi.ldap.spi}. Where the production
	 * code declares a type that decides the
	 * name — a top-level type, or a public or protected member type of one that decides, as
	 * {@code ChartSearchService.ChartAnswer} — those are the ones read, and a type of the name declared
	 * elsewhere, the module's or from outside it, is cited through the type that declares it, or by its
	 * qualified name, as an outside type of the name is. Else, where several types share the name, as a test's
	 * own {@code Order} would core's, or a test's {@code EvalCase} another test's member type, any one that has
	 * the rest resolves it: a class {@code eval}'s Python declares, or a name it imports that is spelled as a
	 * type is, as {@code HTTPServer}, among them, which has each name {@code eval}'s Python spells as a word,
	 * what follows that name being its value's. A type the guard knows by its name alone — one the sources
	 * import that this module's test classpath cannot load, as omod's {@code RestConstants} is — stands beside
	 * them unread: where none has the rest, the symbol is checked as any other symbol is. So a type a source
	 * comes to import, or a test to declare, adds to those of its name and takes none away.
	 *
	 * <p><b>Where a symbol's first segment is spelled as a type is</b> — a capital first, a lower-case
	 * letter in it, no underscore, and none of Python's keywords so spelled, as {@code None} — and names no
	 * such type, it is reported: a class cited by a name it no longer has, or never had, would have its member
	 * found in whatever class declares it now, and itself wherever a comment kept its name. So is a qualified
	 * name that no type has, where it is in a package whose every type the guard finds — one of the production
	 * code's or one under one of them, or one the JDK's release exports — or where its simple name is that of a
	 * type that decides it, under a package that type is not in. A span naming a file from the repository root
	 * or in {@link #SOURCE_ROOTS}, with the dot it starts with where it starts with one, as {@code .gitignore},
	 * by its name as its directory spells it, is a path: on a disk that ignores case, {@code Readme.md} names
	 * no file.
	 *
	 * <p>A span that starts with a dot continues the class the last span before it in its block names
	 * ({@link Blocks}, as CommonMark reads them with GitHub's tables: a heading, a paragraph, a table's row,
	 * an item of a list at the top level with all it holds but its tables' rows, or any other block at the
	 * top level), counting only a span that does not start with a dot, is no path or a {@code .java} file's
	 * name, and names a type, or is spelled as one, by its first segment or by its qualified name. A type cited
	 * alone sets it, as in "{@code SomeTest} ({@code .a}, {@code .b})", and so do the class of a cited
	 * member, as in "{@code SomeTest.a}, {@code .b}", the type that declares a field a citation runs
	 * through, as {@code ChartSearchAiUtils.INLINE_CITATION.matcher(text)} does, a class cited by its
	 * qualified name or in a call, the class a {@code .java} file's name spells, as
	 * {@code LlmAnswerExtractor.java} does, and a class cited by a name no type has, whose list is then reported
	 * with it rather than read under the class cited before it. A global property's name, a constant's, a
	 * word in capitals that names no type, such as {@code TRUE}, one of Python's keywords spelled with a
	 * capital, as {@code None}, and any other path do not, and nor does a span that
	 * starts with a dot: in "{@code Outer} ({@code .Inner}, {@code .method})" both are {@code Outer}'s. One
	 * with no such span before it is reported. Matched by name anywhere in the source, as everything once
	 * was, a cited test that moved to another class went on resolving, and so did a member cited under a
	 * class that never declared it.
	 *
	 * <p><b>Any other symbol</b> — a global property's name, a constant cited alone, one of Python's keywords
	 * spelled with a capital, a member of a type the guard cannot read or of a field's value, a qualified name
	 * it cannot place, as one under a package nobody declares, a citation whose first segment is in capitals and
	 * names no type — is matched on the LAST segment
	 * and on the whole dotted name, and only for names long enough to be distinctive — a short one
	 * collides with ordinary English and would make this guard noise.
	 * Resolution is anywhere in {@link #SOURCE_ROOTS}, deliberately not "in a test": several cited
	 * names are production methods that merely read like test names
	 * ({@code addPartnersForUnmappedOrders}, {@code extractCitedReferences}), and a stricter check
	 * reported all three as violations when it was tried.
	 */
	@Test
	public void everyCitedSymbolResolvesInTheSource() throws IOException {
		assertNoViolations(symbolViolations(eachInstructionFile()));
	}

	/**
	 * Each miscite {@link #everyCitedSymbolResolvesInTheSource} was built to catch, written as an instruction
	 * file would write it, is reported once for each reason given, in order, and for nothing else. The instruction
	 * files cite nothing wrongly,
	 * so they pin only what the check passes: a change that let every citation through, as the check on the
	 * whole source once did, would leave that test green. Each text is read as a file of its own. A miscite
	 * that needs a source changed to show it — a class renamed, a test's type added, a Python class or import
	 * added to {@code eval}, a source javac cannot parse — is not among them.
	 */
	@Test
	public void everyMisciteShownToTheSymbolCheckIsReported() throws IOException {
		List<String> wrong = new ArrayList<>();
		for (List<String> miscite : MISCITES) {
			List<String> reported = symbolViolations(Map.of(ROOT_INSTRUCTIONS, miscite.get(0)));
			List<String> reasons = miscite.subList(1, miscite.size());
			boolean right = reported.size() == reasons.size();
			for (int i = 0; right && i < reasons.size(); i++) {
				right = reported.get(i).contains(reasons.get(i));
			}
			if (!right) {
				wrong.add(miscite.get(0) + "\n    should be reported as " + String.join(", then as ", reasons)
						+ ", and is reported as " + reported);
			}
		}
		if (!wrong.isEmpty()) {
			fail(String.join("\n", wrong));
		}
	}

	/**
	 * Each citation {@link #everyCitedSymbolResolvesInTheSource} must pass that the instruction files do not
	 * write, written as one would write it, passes. Each text is read as a file of its own.
	 */
	@Test
	public void everyCitationShownToTheSymbolCheckPasses() throws IOException {
		List<String> wrong = new ArrayList<>();
		for (String citation : CITATIONS) {
			List<String> reported = symbolViolations(Map.of(ROOT_INSTRUCTIONS, citation));
			if (!reported.isEmpty()) {
				wrong.add(citation + "\n    is reported as " + reported);
			}
		}
		if (!wrong.isEmpty()) {
			fail(String.join("\n", wrong));
		}
	}

	/**
	 * The miscites {@link #everyMisciteShownToTheSymbolCheckIsReported} shows the check, each with what each
	 * violation it is reported as says, in the order they are reported, as Decision 842 measured them.
	 */
	private static final List<List<String>> MISCITES = List.of(
			// a test cited under a class that does not declare it, alone and in a list
			List.of("- `ArchitectureGuardTest.everyCitedSymbolResolvesInTheSource`.",
					"`ArchitectureGuardTest.everyCitedSymbolResolvesInTheSource` is not declared"),
			List.of("- `ArchitectureGuardTest` (`.everyCitedSymbolResolvesInTheSource`,"
					+ " `.everyCitedAdrDecisionExists`).",
					"`ArchitectureGuardTest.everyCitedSymbolResolvesInTheSource` is not declared by any type named"
							+ " `ArchitectureGuardTest`",
					"`ArchitectureGuardTest.everyCitedAdrDecisionExists` is not declared by any type named"
							+ " `ArchitectureGuardTest`"),
			// a list after a .java file's name, which sets the class the name spells, not the one cited before it
			List.of("- `LlmAnswerExtractor` is cited; `ChartSearchAiUtils.java` (`.normalizeSlashCitations`).",
					"`ChartSearchAiUtils.normalizeSlashCitations` is not declared"),
			// a list whose wrong member comes after a right one
			List.of("- `ChartSearchAiUtils` (`.cosineSimilarity`, `.cosineSimilarityz`).",
					"`ChartSearchAiUtils.cosineSimilarityz` is not declared"),
			List.of("- `org.openmrs.module.chartsearchai.api.impl.ArchitectureGuardTest"
					+ ".everyCitedSymbolResolvesInTheSource`.", "is not declared by any type named"
							+ " `org.openmrs.module.chartsearchai.api.impl.ArchitectureGuardTest`"),
			// a span that starts with a dot with no class before it in its block
			List.of("- `.everyCitedSymbolResolvesInTheSource` pins it.",
					"line 1: `.everyCitedSymbolResolvesInTheSource` continues no class"),
			List.of("- set `chartsearchai.chartMode`, then `.everyCitedSymbolResolvesInTheSource`.",
					"line 1: `.everyCitedSymbolResolvesInTheSource` continues no class"),
			List.of("- `FALSE` (`.everyCitedSymbolResolvesInTheSource`).",
					"line 1: `.everyCitedSymbolResolvesInTheSource` continues no class"),
			List.of("- `ProjectInstructionsGuardTest` pins it.\n- `.everyCitedSymbolResolvesInTheSource` too.",
					"line 2: `.everyCitedSymbolResolvesInTheSource` continues no class"),
			List.of("1. `ChartSearchAiUtils` is cited.\n2. `.cosineSimilarity` follows it.",
					"line 2: `.cosineSimilarity` continues no class"),
			List.of("- `ChartSearchAiUtils` is cited.\r\n- `.cosineSimilarity` follows it.\r\n",
					"line 2: `.cosineSimilarity` continues no class"),
			List.of("- `ChartSearchAiUtils` is cited.\n# Helpers\n`.cosineSimilarity` follows.",
					"line 3: `.cosineSimilarity` continues no class"),
			List.of("- `ChartSearchAiUtils` is cited, as\n1. `.cosineSimilarity` says.",
					"line 2: `.cosineSimilarity` continues no class"),
			List.of("- `ProjectInstructionsGuardTest` pins it, as one of the\n"
					+ "95. tests (`.everyCitedSymbolResolvesInTheSource`).",
					"line 2: `.everyCitedSymbolResolvesInTheSource` continues no class"),
			List.of("### `PatientChartSerializer`\n`.startedOn` is a member.",
					"line 2: `.startedOn` continues no class"),
			List.of("### `PatientChartSerializer`\n\n    `.startedOn` is a member.",
					"line 3: `.startedOn` continues no class"),
			List.of("`PatientChartSerializer` is cited.\n\n  `.startedOn` is a member.",
					"line 3: `.startedOn` continues no class"),
			List.of("| `ChartSearchAiUtils` | cited |\n|---|---|\n| `.cosineSimilarity` | follows |",
					"line 3: `.cosineSimilarity` continues no class"),
			// as CommonMark reads them with GitHub's tables: a paragraph indented less than its item's content, one
			// after an item that starts with a blank line, a table in an item, and a table whose rows start with no |
			List.of("- `ChartSearchAiUtils` summary:\n\n `.cosineSimilarity` is a member.",
					"line 3: `.cosineSimilarity` continues no class"),
			List.of("1. \n\n  `LlmAnswerExtractor` first.\n\n  `.normalizeSlashCitations` is a member.",
					"line 5: `.normalizeSlashCitations` continues no class"),
			List.of("- `ChartSearchAiUtils` rules:\n\n  | rule | method |\n  |---|---|\n"
					+ "  | one | `.cosineSimilarity` |", "line 5: `.cosineSimilarity` continues no class"),
			List.of("`ChartSearchAiUtils` | cited\n--- | ---\n`.cosineSimilarity` | follows",
					"line 3: `.cosineSimilarity` continues no class"),
			// a block quote's blocks, read as the top level's are
			List.of("> - `ChartSearchAiUtils` is cited.\n> - `.cosineSimilarity` follows it.",
					"line 2: `.cosineSimilarity` continues no class"),
			List.of("> `ChartSearchAiUtils` is cited.\n>\n> `.cosineSimilarity` follows it.",
					"line 3: `.cosineSimilarity` continues no class"),
			// what sets no class between a class and the span that continues it
			List.of("- `ArchitectureGuardTest` pins it, set by `chartsearchai.chartMode`:"
					+ " `.everyCitedSymbolResolvesInTheSource`.",
					"`ArchitectureGuardTest.everyCitedSymbolResolvesInTheSource` is not declared"),
			List.of("- `ArchitectureGuardTest`, which is `TRUE` (`.everyCitedSymbolResolvesInTheSource`).",
					"`ArchitectureGuardTest.everyCitedSymbolResolvesInTheSource` is not declared"),
			List.of("- `ArchitectureGuardTest`, see `README.md` (`.everyCitedSymbolResolvesInTheSource`).",
					"`ArchitectureGuardTest.everyCitedSymbolResolvesInTheSource` is not declared"),
			List.of("- `ChartAnswer`, `YESNO_TOPICS` (`.startedOn`).", "`ChartAnswer.startedOn` is not declared"),
			List.of("- `ChartAnswer`, `INLINE_CITATION` (`.startedOn`).", "`ChartAnswer.startedOn` is not declared"),
			// a citation that runs through a field sets the class that declares the field, not the field
			List.of("- `ChartSearchAiUtils.INLINE_CITATION.matcher(text)` (`.normalizeSlashCitations`).",
					"`ChartSearchAiUtils.normalizeSlashCitations` is not declared"),
			// a member, or a class, misspelled
			List.of("- `PatientChartSerializer.RecordMapping.getOrderActiv()`.",
					"`PatientChartSerializer.RecordMapping.getOrderActiv` is not declared"),
			List.of("- `LlmAnswerExtractor.normalizeSlashCitationz(text, citations)`.",
					"`LlmAnswerExtractor.normalizeSlashCitationz` is not declared"),
			List.of("- `ChartSearchAIUtils.cosineSimilarity()`.", "names `ChartSearchAIUtils`"),
			// a class cited alone by a name no type has, which a test's javadoc spells
			List.of("- `ProposalSaysHerConditionsWereNotCheckedTest` pins it.",
					"names `ProposalSaysHerConditionsWereNotCheckedTest`"),
			List.of("- `org.openmrs.module.chartsearchai.ProjectInstructionsGuardTst"
					+ ".everyCitedSymbolResolvesInTheSource`.",
					"names `org.openmrs.module.chartsearchai.ProjectInstructionsGuardTst`"),
			List.of("- `org.openmrs.module.chartsearchai.serialiser.PatientChartSerializer.startedOn`.",
					"names `org.openmrs.module.chartsearchai.serialiser.PatientChartSerializer`"),
			List.of("- `org.openmrs.module.chartsearchai.serialiser.ChartSerialiser.startedOn`.",
					"names `org.openmrs.module.chartsearchai.serialiser.ChartSerialiser`"),
			List.of("- `org.openmrs.module.chartsearch.ChartSearchAiUtils.cosineSimilarity`.",
					"names `org.openmrs.module.chartsearch.ChartSearchAiUtils`"),
			List.of("- `org.openmrs.modul.chartsearchai.ChartSearchAiUtils.buildPrefixedText`.",
					"names `org.openmrs.modul.chartsearchai.ChartSearchAiUtils`"),
			List.of("- see `RecordMapping.java`.", "`RecordMapping.java` is not declared"),
			List.of("- see `Readme.md`.", "names `Readme`"),
			List.of("- `ChartAnswer` (`.Gitignore`).", "`ChartAnswer.Gitignore` is not declared"),
			List.of("- `ChartAnsver.class`.\n- `ChartAnsver.class` again.",
					"CLAUDE.md lines 1, 2: cited symbol `ChartAnsver.class` names `ChartAnsver`"),
			List.of("- `ChartSearchAiUtils.INLINE_CITATON.matcher(text)`.",
					"`ChartSearchAiUtils.INLINE_CITATON.matcher` is not declared"),
			// a member a type of the module's lacks and one from outside it of that name has
			List.of("- `ModelFileResolver.extractCitedReferences`.",
					"`ModelFileResolver.extractCitedReferences` is not declared"),
			// a member of a type only this guard's own imports reach, under the name of a module type lacking it
			List.of("- `Link.getDestination`.", "`Link.getDestination` is not declared"),
			List.of("- `ConceptNameUtil.getMappingCodes`.", "`ConceptNameUtil.getMappingCodes` is not declared"),
			List.of("- `DateFormatUtil` (`.formatDateTime`, `.toLocalDate`).",
					"`DateFormatUtil.formatDateTime` is not declared by any type named `DateFormatUtil`",
					"`DateFormatUtil.toLocalDate` is not declared by any type named `DateFormatUtil`"),
			List.of("- `Result.getSystemId`.", "`Result.getSystemId` is not declared"),
			// a member another member type declares, under the name of a type of the module's that decides it and lacks
			// it, a public member type of the production code's
			List.of("- `Finding.relatesDrugs`.", "`Finding.relatesDrugs` is not declared"),
			// a member, or a type, from outside the module that is not there
			List.of("- `Order.getEffectiveStopDateOf()`.", "`Order.getEffectiveStopDateOf` is not declared"),
			List.of("- `Order.orderId`.", "`Order.orderId` is not declared"),
			List.of("- `PatientChartSerializer.RecordMapping` and core's `org.openmrs.Order` (`.getOrderActive`).",
					"`org.openmrs.Order.getOrderActive` is not declared"),
			List.of("- `LuceneSchemaManager.close`.", "names `LuceneSchemaManager`"),
			List.of("- `Allergies.of`.", "`Allergies.of` is not declared"),
			List.of("- `org.springframework.transaction.support.DefaultTransactionDefinition.withDefaults`.",
					"`org.springframework.transaction.support.DefaultTransactionDefinition.withDefaults`"
							+ " is not declared"),
			List.of("- `Locale.ROOOT.toString`.", "`Locale.ROOOT.toString` is not declared"),
			List.of("- `RestConstants.NOSUCHCONSTANTXYZ`.", "`RestConstants.NOSUCHCONSTANTXYZ` resolves nowhere"),
			// a name eval's Python does not spell, under a class it declares or imports, and what follows one it spells
			List.of("- `Handler.noSuchMethodXyz`.", "`Handler.noSuchMethodXyz` is not declared"),
			List.of("- `HTTPServer.cosineSimilarity`.", "`HTTPServer.cosineSimilarity` is not declared"),
			List.of("- `Handler.do_POST.noSuchAttributeXyz`.",
					"`Handler.do_POST.noSuchAttributeXyz` resolves nowhere"),
			// what the release the module compiles for lacks, or keeps to itself, on every JDK the build runs on,
			// a type from outside the module inheriting from one of the JDK's what the release declares it to have
			List.of("- `java.util.HexFormat`.", "names `java.util.HexFormat`"),
			List.of("- `javax.crypto.Ciphr.getInstance`.", "names `javax.crypto.Ciphr`"),
			List.of("- `Stream.toList`.", "`Stream.toList` is not declared"),
			List.of("- `com.sun.source.tree.ClassTree.getPermitsClause`.",
					"`com.sun.source.tree.ClassTree.getPermitsClause` is not declared"),
			List.of("- `String.value`.", "`String.value` is not declared"),
			List.of("- `java.util.stream.Sink.begin`.", "names `java.util.stream.Sink`"),
			List.of("- `jdk.internal.misc.Unsafe.getUnsafe`.",
					"`jdk.internal.misc.Unsafe.getUnsafe` resolves nowhere"),
			List.of("- `org.springframework.util.AutoPopulatingList.getFirst`.",
					"`org.springframework.util.AutoPopulatingList.getFirst` is not declared"),
			// a type of the JDK's that no source imports, cited by its simple name rather than its qualified one
			List.of("- `Cipher.getInstance`.", "names `Cipher`"));

	/**
	 * The citations {@link #everyCitationShownToTheSymbolCheckPasses} shows the check, as Decision 842 measured
	 * them.
	 */
	private static final List<String> CITATIONS = List.of(
			"- `Disposition.valueOf`.",
			"- `Disposition.values`.",
			"- `EvalCase.expectWarningTypes`.",
			"- see `Dockerfile.backend`, `.gitignore` and `ProjectInstructionsGuardTest.java`.",
			"- `ChartSearchAiUtils` is cited; `LlmAnswerExtractor.java` (`.normalizeSlashCitations`).",
			// a file in a source root, by its name, whatever its extension
			"- the probe's stray `.d.json`.",
			// a resource in a source root, by its name: a path, which the path check finds from the root or not
			"- the dataset `ChartSearchAiTestData.xml`.",
			// a method of Object's on an interface, which reflection reads none of
			"- `org.springframework.core.Ordered.equals`.",
			"- a field that is `None` or `True`.",
			"- a chip rated `\"Major\"` outranks one rated `\"Unknown\"`.",
			"- `ProjectInstructionsGuardTest`, whose flag is `False`"
					+ " (`.everyCitedSymbolResolvesInTheSource`).",
			"> `ChartSearchAiUtils` is cited, and\n> `.cosineSimilarity` follows it.",
			"- `ProjectInstructionsGuardTest` pins it:\n  - `.everyCitedSymbolResolvesInTheSource`",
			"- `ProjectInstructionsGuardTest` pins it.\n\n  So does `.everyCitedSymbolResolvesInTheSource`.",
			"- `ProjectInstructionsGuardTest` pins it:\n\n  | rule | test |\n  |---|---|\n  | one | two |\n\n"
					+ "  So does `.everyCitedSymbolResolvesInTheSource`.",
			"- `ProjectInstructionsGuardTest` pins it, as\n#305 asked (`.everyCitedSymbolResolvesInTheSource`).",
			"### Pins\n95. `ProjectInstructionsGuardTest` pins it, as\n"
					+ "  one of the tests (`.everyCitedSymbolResolvesInTheSource`).",
			"- `PatientChartSerializer` (`.PatientChart`, `.startedOn`).",
			"- `PatientChartSerializer.RecordMapping` (`.getOrderActive`, `.getOrderStopDate`).",
			"- `ChartSearchAiUtils.citedIndexes`, then `java.text.Normalizer` (`.normalize`).",
			"- `ChartSearchAiUtils.citedIndexes`; then"
					+ " `LlmAnswerExtractor.normalizeSlashCitations(text, citations)` and `.splitGroupsOfOneRecord`.",
			"- `org.openmrs.Order` (`.isActive`, `.getEffectiveStopDate`).",
			"- `org.openmrs.scheduler.tasks.ProcessHL7InQueueTask.taskDefinition`.",
			// a member of a type reflection cannot read, Spring's codec without Reactor, which keeps the old check
			"- `org.springframework.core.codec.AbstractDecoder.decode`.",
			"- `org.openmrs.module.querystore.util.ConceptNameUtil.getMappingCodes`.",
			"- `org.openmrs.module.querystore.util.DateFormatUtil.formatDateTime`.",
			"- `RestConstants.VERSION_1` and `HtmlUtils.htmlUnescape`.",
			"- `Handler.do_POST` and `HTTPServer.serve_forever`.",
			"- `javax.crypto.Cipher.getInstance`, `Enum.name`, `javax.lang.model.type.DeclaredType.getTypeArguments`"
					+ " and `com.sun.source.tree.ClassTree.getSimpleName`.",
			"- `ChartSearchAiUtils.INLINE_CITATION.matcher(text)`, `System.out.println` and `Locale.ROOT.toString`.",
			"- `ChartAnswer.class`, `PatientChartSerializer.RecordMapping.class` and `Order.class`.",
			"- `InteractionClaimPairFidelityCheck.Finding.relatesDrugs` and `Finding.getRule`.");

	/** {@link #sourceCorpus} and {@link #parsedSources}, read once for every test that checks citations. */
	private static String corpusRead;

	private static ParsedSources sourcesRead;

	/** What {@link #everyCitedSymbolResolvesInTheSource} reports of {@code files}, each a path and its text. */
	private static List<String> symbolViolations(Map<Path, String> files) throws IOException {
		if (sourcesRead == null) {
			corpusRead = sourceCorpus();
			sourcesRead = parsedSources();
		}
		String corpus = corpusRead;
		ParsedSources sources = sourcesRead;
		Pattern span = Pattern.compile(
				"`(\\.?)([A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*)(?:\\([^`]*|\\))?`");
		List<String> violations = new ArrayList<>();
		for (Map.Entry<Path, String> file : files.entrySet()) {
			Map<String, List<Integer>> cited = new LinkedHashMap<>();
			String[] lines = file.getValue().split("\r\n|\r|\n", -1);
			Blocks blocks = new Blocks(file.getValue(), lines.length);
			Map<Integer, String> classes = new LinkedHashMap<>();
			for (int i = 0; i < lines.length; i++) {
				int block = blocks.of(i);
				Matcher m = span.matcher(lines[i]);
				while (m.find()) {
					String symbol = m.group(2);
					if (!m.group(1).isEmpty()) {
						if (sources.isAPath("." + symbol)) {
							continue;
						}
						String continued = classes.get(block);
						if (continued == null) {
							violations.add(rel(file.getKey()) + " line " + (i + 1) + ": `." + symbol + "` continues no"
									+ " class cited before it in its block — name the class, or place it after the"
									+ " citation it continues");
							continue;
						}
						symbol = continued + "." + symbol;
					}
					else if (sources.mayNameAClass(symbol)) {
						classes.put(block, sources.classOf(symbol));
					}
					List<Integer> at = cited.computeIfAbsent(symbol, s -> new ArrayList<>());
					if (!at.contains(i + 1)) {
						at.add(i + 1);
					}
				}
			}
			for (Map.Entry<String, List<Integer>> citation : cited.entrySet()) {
				String symbol = citation.getKey();
				List<Integer> at = citation.getValue();
				String where = rel(file.getKey()) + (at.size() == 1 ? " line " : " lines ")
						+ at.stream().map(String::valueOf).collect(Collectors.joining(", "));
				if (sources.isAPath(symbol)) {
					continue;
				}
				Boolean resolves = sources.resolves(symbol);
				if (Boolean.TRUE.equals(resolves)) {
					continue;
				}
				if (Boolean.FALSE.equals(resolves)) {
					violations.add(where + ": cited symbol `" + symbol + "` is not declared by any type named `"
							+ sources.classOf(symbol) + "` that the guard finds — cite the class"
							+ " that declares it, by its qualified name where the module has a type of its name");
					continue;
				}
				String missing = sources.missingType(symbol);
				if (missing != null) {
					violations.add(where + ": cited symbol `" + symbol + "` names `" + missing + "`, which is no type"
							+ " the guard finds: by a simple name it finds this module's types, java.lang's, those"
							+ " the sources import, this guard's own imports apart, and those of the packages they"
							+ " import from that this module's test classpath holds — cite the class by the name it"
							+ " has, one from anywhere else, the JDK's"
							+ " among them, by its qualified name, and write a word that names no class without"
							+ " backticks, or a value as the string it is, in quotes");
					continue;
				}
				String last = symbol.substring(symbol.lastIndexOf('.') + 1);
				if (last.length() <= 6) {
					continue;
				}
				if (!corpus.contains(last) && !corpus.contains(symbol)) {
					violations.add(where + ": cited symbol `" + symbol + "` resolves nowhere in " + SOURCE_ROOTS
							+ " — a pointer that does not land is worse than none");
				}
			}
		}
		return violations;
	}

	/**
	 * Every cited file path resolves from the repository root. Two did not after the trim —
	 * {@code config.xml} (really {@code omod/src/main/resources/config.xml}) and a fixture
	 * directory written relative to the eval harness rather than the repo. A reader greps
	 * from the root, so a path that only resolves from somewhere else is a dead pointer.
	 *
	 * <p>This binds the nested instruction file exactly as it binds the root one, and that is
	 * load-bearing rather than incidental: a rule sitting in a package is the one most likely to
	 * be written with a path relative to its own directory.
	 */
	@Test
	public void everyCitedPathResolvesFromTheRepositoryRoot() throws IOException {
		List<String> violations = new ArrayList<>();
		for (Map.Entry<Path, String> file : eachInstructionFile().entrySet()) {
			Matcher m = Pattern.compile("`([A-Za-z0-9_][A-Za-z0-9_./-]*(?:\\.(?:py|md|xml|json)|/))`")
					.matcher(file.getValue());
			while (m.find()) {
				String path = m.group(1);
				if (!Files.exists(REPO_ROOT.resolve(path))) {
					violations.add(rel(file.getKey()) + ": cited path `" + path
							+ "` does not exist — write it relative to the repository root");
				}
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * Every "ADR Decision N" the instructions defer to exists in {@code docs/adr.md}. The
	 * trim moved the evidence into those decisions and left the citations behind as the only
	 * route to it, so a citation naming a decision that was renumbered or never written
	 * silently strands the reasoning it was standing in for.
	 *
	 * <p>The "none cited at all" arm is asked of the files TOGETHER. After the split the root file
	 * cites no decision of its own, and per-file that arm would fire on it forever.
	 */
	@Test
	public void everyCitedAdrDecisionExists() throws IOException {
		String adr = Files.readString(ADR, StandardCharsets.UTF_8);
		List<String> violations = new ArrayList<>();
		Set<Integer> all = new LinkedHashSet<>();
		for (Map.Entry<Path, String> file : eachInstructionFile().entrySet()) {
			Set<Integer> cited = new LinkedHashSet<>();
			Matcher block = Pattern.compile("ADR Decisions?\\s+([0-9][0-9,\\s]*(?:and\\s+\\d+)?)")
					.matcher(file.getValue());
			while (block.find()) {
				Matcher num = Pattern.compile("\\d+").matcher(block.group(1));
				while (num.find()) {
					cited.add(Integer.parseInt(num.group()));
				}
			}
			all.addAll(cited);
			for (Integer n : cited) {
				if (!adr.contains("\n## Decision " + n + ":")) {
					violations.add(rel(file.getKey()) + ": cited ADR Decision " + n
							+ " has no heading in docs/adr.md");
				}
			}
		}
		if (all.isEmpty()) {
			violations.add("no ADR decision is cited at all — the evidence pointers have been removed");
		}
		assertNoViolations(violations);
	}

	/**
	 * Code spans and bold runs close on the line that opens them. Unbalanced markers do not
	 * fail anything at read time; they silently swallow the rest of a rule into a code span,
	 * which is how a prohibition stops being legible without anyone editing it away.
	 */
	@Test
	public void everyCodeSpanAndBoldRunIsClosed() throws IOException {
		List<String> violations = new ArrayList<>();
		for (Map.Entry<Path, String> file : eachInstructionFile().entrySet()) {
			String[] lines = file.getValue().split("\n", -1);
			for (int i = 0; i < lines.length; i++) {
				if (count(lines[i], "`") % 2 != 0) {
					violations.add(rel(file.getKey()) + " line " + (i + 1)
							+ ": unbalanced ` — a code span runs past its rule");
				}
				if (count(lines[i], "**") % 2 != 0) {
					violations.add(rel(file.getKey()) + " line " + (i + 1)
							+ ": unbalanced ** — a bold run runs past its rule");
				}
			}
		}
		assertNoViolations(violations);
	}

	/**
	 * Each instruction file stays within its own size budget. This is the only check here that
	 * guards a quantity rather than a broken pointer, and it is the one aimed squarely at
	 * what actually happened: 30-fold growth in under a month, none of it reviewed as growth
	 * because each commit added only a paragraph.
	 *
	 * <p>Raising a budget in {@link #SIZE_BUDGETS} is legitimate and expected eventually. Doing
	 * it in the same commit as the prose that overflowed it is not — that is the accretion,
	 * with the tripwire moved out of its way.
	 */
	@Test
	public void theProjectInstructionsStayWithinTheirSizeBudget() throws IOException {
		List<String> violations = new ArrayList<>();
		for (Map.Entry<Path, Integer> budget : SIZE_BUDGETS.entrySet()) {
			int size = Files.readAllBytes(budget.getKey()).length;
			if (size > budget.getValue()) {
				violations.add(rel(budget.getKey()) + " is " + size + " bytes, over its "
						+ budget.getValue() + "-byte budget by " + (size - budget.getValue())
						+ " — check whether what was added is a RULE (which belongs there) or the EVIDENCE"
						+ " for one (which belongs in docs/adr.md or in the javadoc of the method it"
						+ " constrains). See the 'Documenting a decision' section of CLAUDE.md.");
			}
		}
		assertNoViolations(violations);
	}

	// --- Helpers ---

	/**
	 * One bullet: where it starts, and its text split at the last {@code →} into the prose the
	 * budget measures and the pointer run it does not.
	 */
	private static final class Bullet {

		private final int line;

		private final String prose;

		private Bullet(int line, String prose) {
			this.line = line;
			this.prose = prose;
		}

		private String title() {
			String t = prose.replaceAll("^\\s*- ", "").replace("*", "");
			return t.length() <= 60 ? t : t.substring(0, 60) + "…";
		}
	}

	/**
	 * Every bullet in one file. A bullet runs from its own marker to the next marker at any
	 * depth or to the next heading, so a parent is measured on its own text and each sub-bullet
	 * on its own — nesting is how a rule is broken into parts, not a way to pool a budget.
	 *
	 * <p>A trailing paragraph is charged to the bullet it FOLLOWS, which is the markdown reading
	 * of it. So a parent's closing paragraph written after its sub-bullets lands on the last
	 * sub-bullet rather than on the parent. Two of those existed when this check was written and
	 * both became sub-bullets of their own, which is what they read as anyway; write the next one
	 * that way rather than teaching this method to guess at indentation.
	 */
	private static List<Bullet> bullets(String text) {
		List<Bullet> found = new ArrayList<>();
		String[] lines = text.split("\n", -1);
		int start = -1;
		StringBuilder buf = new StringBuilder();
		for (int i = 0; i <= lines.length; i++) {
			String line = i < lines.length ? lines[i] : "#";
			boolean marker = line.matches("^\\s*- .*");
			boolean heading = line.startsWith("#");
			if ((marker || heading) && start >= 0) {
				found.add(bullet(start, buf.toString()));
				start = -1;
			}
			if (marker) {
				start = i + 1;
				buf = new StringBuilder(line);
			}
			else if (start >= 0) {
				buf.append('\n').append(line);
			}
		}
		return found;
	}

	/**
	 * One bullet, split at its pointer tail.
	 *
	 * <p>The tail is the last {@code ". \u2192 "} — a sentence ending, then the arrow. Matching a
	 * bare arrow is wrong: this file uses one mid-sentence too, for a pipeline ({@code normalize
	 * \u2192 transform \u2192 embed}) and for a call chain ({@code buildChart() \u2192 build()}),
	 * and taking either as a tail measured two bullets as a fraction of their real length. Every
	 * one of the pointer runs is preceded by a sentence ending and none of the prose arrows is.
	 *
	 * <p>A tail written some other way is simply not found, so the whole bullet counts as prose.
	 * That direction is deliberate: an undetected tail makes the budget STRICTER, never looser.
	 */
	private static Bullet bullet(int line, String body) {
		int tail = body.lastIndexOf(". \u2192 ");
		return new Bullet(line, tail >= 0 ? body.substring(0, tail + 1) : body);
	}

	private static Map<Path, String> eachInstructionFile() throws IOException {
		Map<Path, String> m = new LinkedHashMap<>();
		for (Path p : SIZE_BUDGETS.keySet()) {
			m.put(p, Files.readString(p, StandardCharsets.UTF_8));
		}
		return m;
	}

	private static String rel(Path p) {
		return REPO_ROOT.relativize(p).toString();
	}

	/**
	 * The source every cited symbol must resolve in: the module's, as {@link #isTheModulesSource} says.
	 *
	 * <p>The instruction files are excluded, and that is not tidiness. Since the 2026-09-06 split
	 * one of them lives UNDER {@code api/src}, so without this filter a symbol cited in it would
	 * resolve against its own citation and {@link #everyCitedSymbolResolvesInTheSource} would
	 * silently pass for every name in that file — the check answering itself. It is excluded by
	 * identity rather than by extension, because the {@code eval/} corpus is deliberately included
	 * and a future instruction file might sit anywhere. This class's own source is excluded for the
	 * same reason: it spells the miscites {@link #MISCITES} shows the check, and names in its javadoc
	 * what the instructions cite.
	 */
	private static String sourceCorpus() throws IOException {
		Path guard = ownSource();
		StringBuilder sb = new StringBuilder();
		for (String root : SOURCE_ROOTS) {
			Path dir = REPO_ROOT.resolve(root);
			if (!Files.isDirectory(dir)) {
				continue;
			}
			try (Stream<Path> files = Files.walk(dir)) {
				files.filter(Files::isRegularFile)
						.filter(p -> DRUGSAFETY_SOURCE_ROOTS.contains(root) || isTheModulesSource(dir, p))
						.filter(p -> !SIZE_BUDGETS.containsKey(p.toAbsolutePath().normalize()))
						.filter(p -> !p.toAbsolutePath().normalize().equals(guard))
						.filter(p -> !p.toAbsolutePath().normalize().equals(DRUGSAFETY_GUARD))
						.forEach(p -> {
							try {
								sb.append(new String(Files.readAllBytes(p), StandardCharsets.UTF_8)).append('\n');
							}
							catch (IOException e) {
								throw new UncheckedIOException(e);
							}
						});
			}
		}
		return sb.toString();
	}

	/**
	 * This class's own source, which {@link #sourceCorpus} leaves out of the corpus and {@link #parsedSources}
	 * reads no import of.
	 */
	private static Path ownSource() {
		Path guard = REPO_ROOT.resolve("api/src/test/java/"
				+ ProjectInstructionsGuardTest.class.getName().replace('.', '/') + ".java").normalize();
		if (!Files.isRegularFile(guard)) {
			fail("the guard leaves its own source out of the corpus, and its imports out of those it reads, and"
					+ " finds none at " + guard);
		}
		return guard;
	}

	/**
	 * The methods every class has from {@code Object}, which a citation may name on any type whether
	 * or not it declares one: the reference rules cite {@code SafetyWarning.equals} because it
	 * deliberately declares none.
	 */
	private static final Set<String> OBJECT_METHODS = Stream.of(Object.class.getMethods()).map(Method::getName)
			.collect(Collectors.toCollection(LinkedHashSet::new));

	/**
	 * Whether the types {@code current} hold what {@code segments} name from {@code from} on: a member type
	 * for each further segment and, last, a member type or one of its methods, fields or enum constants, or
	 * {@code class}. Where several types share a name, any one that declares the rest resolves it. {@code null}
	 * where none does but one has a field or enum constant, or {@code class}, with more segments after it: those
	 * name what its value has, which is not read.
	 */
	private static Boolean resolvesIn(List<ParsedType> current, String[] segments, int from) {
		boolean throughAValue = false;
		for (int i = from; i < segments.length; i++) {
			boolean last = i == segments.length - 1;
			List<ParsedType> nested = new ArrayList<>();
			for (ParsedType type : current) {
				if (last && (type.members.contains(segments[i]) || OBJECT_METHODS.contains(segments[i])
						|| "class".equals(segments[i]))) {
					return true;
				}
				if (type.nested.containsKey(segments[i])) {
					nested.add(type.nested.get(segments[i]));
				}
				throughAValue |= !last && (type.fields.contains(segments[i]) || "class".equals(segments[i]));
			}
			if (nested.isEmpty()) {
				return throughAValue ? null : Boolean.FALSE;
			}
			current = nested;
		}
		return true;
	}

	/** Whether each segment of {@code segments} from {@code from} on names a member type of one of {@code current}. */
	private static boolean namesMemberTypes(List<ParsedType> current, String[] segments, int from) {
		for (int i = from; i < segments.length && !current.isEmpty(); i++) {
			List<ParsedType> nested = new ArrayList<>();
			for (ParsedType type : current) {
				if (type.nested.containsKey(segments[i])) {
					nested.add(type.nested.get(segments[i]));
				}
			}
			current = nested;
		}
		return !current.isEmpty();
	}

	/** Python's keywords spelled as a type is, which name no type, though {@code eval}'s Python spells them. */
	private static final Set<String> PYTHON_KEYWORDS = Set.of("False", "None", "True");

	/**
	 * Whether {@code name} is spelled as a type is: a capital first, a lower-case letter in it and no underscore,
	 * and none of {@link #PYTHON_KEYWORDS}.
	 */
	private static boolean isSpelledAsAType(String name) {
		return name.matches("[A-Z][A-Za-z0-9]*[a-z][A-Za-z0-9]*") && !PYTHON_KEYWORDS.contains(name);
	}

	/**
	 * The blocks of one instruction file that no span starting with a dot continues out of, as CommonMark reads
	 * them, with GitHub's tables: commonmark-java's parse of the file, with its tables extension. Each is a heading,
	 * a paragraph, a table's row, any other block at the file's top level, or an item of a list at the top level
	 * with all it holds but its tables' rows, as the files list a class's tests in its item's sub-items, or in a
	 * paragraph indented under it. A block quote's blocks are read as those at the top level are.
	 */
	private static final class Blocks {

		private static final Parser MARKDOWN = Parser.builder().extensions(List.of(TablesExtension.create()))
				.includeSourceSpans(IncludeSourceSpans.BLOCKS).build();

		/** The block each line is in, by the line's index, or -1 where it is in none, as a blank line is. */
		private final int[] blockOfLine;

		private int blocks;

		/** The blocks of {@code text}, whose lines, split where CommonMark splits them, number {@code lines}. */
		Blocks(String text, int lines) {
			blockOfLine = new int[lines];
			Arrays.fill(blockOfLine, -1);
			Node document = MARKDOWN.parse(text);
			markBlocks(document);
			markRows(document);
		}

		/** The block the line at index {@code line} is in, or -1 where it is in none. */
		int of(int line) {
			return blockOfLine[line];
		}

		/** Puts the lines of {@code node} in {@code block}: commonmark-java gives a block the lines of all it holds. */
		private void mark(Node node, int block) {
			for (SourceSpan span : node.getSourceSpans()) {
				blockOfLine[span.getLineIndex()] = block;
			}
		}

		/**
		 * Puts each block {@code container} holds in a block of its own, each item of a list among them, and reads
		 * a block quote's blocks so.
		 */
		private void markBlocks(Node container) {
			for (Node block = container.getFirstChild(); block != null; block = block.getNext()) {
				if (block instanceof ListBlock) {
					for (Node item = block.getFirstChild(); item != null; item = item.getNext()) {
						mark(item, blocks++);
					}
				}
				else if (block instanceof BlockQuote) {
					markBlocks(block);
				}
				else {
					mark(block, blocks++);
				}
			}
		}

		/** Puts each row of each table {@code node} holds in a block of its own. */
		private void markRows(Node node) {
			if (node instanceof TableRow) {
				mark(node, blocks++);
				return;
			}
			for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
				markRows(child);
			}
		}
	}

	/**
	 * The release the build compiles this module for, read off this class's own class file, whose major
	 * version 55 is Java 11. The JDK's types are those of that release, and the sources are parsed in its
	 * language, so a source parses alike on every JDK the build runs on, and a citation of one of the JDK's types
	 * resolves alike but for what an update of JDK 11 added ({@link JdkRelease}).
	 */
	private static String compiledRelease() throws IOException {
		try (DataInputStream in = new DataInputStream(ProjectInstructionsGuardTest.class
				.getResourceAsStream(ProjectInstructionsGuardTest.class.getSimpleName() + ".class"))) {
			in.readInt();
			in.readUnsignedShort();
			return String.valueOf(in.readUnsignedShort() - 44);
		}
	}

	/**
	 * Every type declared in {@link #SOURCE_ROOTS}, top-level and member types alike, and each type from
	 * outside the module that those sources import, with the packages they import from, this class's own
	 * imports apart: they serve its reading of the instruction files, not the module. Parsed by javac
	 * in the language of the release the build compiles the module for, whichever JDK runs the guard, so a call of a
	 * method named {@code yield} parses on each ({@link GuardSourceLevelProbe}), and nothing more: no symbol is
	 * attributed, so this reads what each type declares, never what it inherits. A class {@code eval}'s Python
	 * declares, and a name it imports that is spelled as a type is, is read to have each name {@code eval}'s Python
	 * spells as a word; a type the sources import that this module's test classpath cannot load is known by its
	 * name alone: omod's imports are not on it. What the source roots hold that is not the module's, as
	 * {@link #isTheModulesSource} says, is not read.
	 */
	private static ParsedSources parsedSources() throws IOException {
		JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		if (javac == null) {
			fail("the guard parses the sources with the JDK's compiler, and this runtime has none: run it on a JDK");
		}
		String release = compiledRelease();
		ParsedSources sources = new ParsedSources(new JdkRelease(javac, release));
		try (Stream<Path> root = Files.list(REPO_ROOT)) {
			root.forEach(path -> sources.rootFiles.add(path.getFileName().toString()));
		}
		List<File> files = new ArrayList<>();
		Pattern pythonName = Pattern.compile("(?m)^[ \t]*(?:class[ \t]+([A-Za-z_][A-Za-z0-9_]*)[ \t]*[(:]"
				+ "|from[ \t]+[A-Za-z0-9_.]+[ \t]+import[ \t]+(\\([^)]*\\)|[^\n#]*))");
		Pattern pythonWord = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
		for (String root : SOURCE_ROOTS) {
			Path dir = REPO_ROOT.resolve(root);
			if (!Files.isDirectory(dir)) {
				continue;
			}
			try (Stream<Path> walk = Files.walk(dir)) {
				for (Path p : (Iterable<Path>) walk.filter(path -> DRUGSAFETY_SOURCE_ROOTS.contains(root)
						|| isTheModulesSource(dir, path)).filter(path -> !path.toAbsolutePath().normalize()
								.equals(DRUGSAFETY_GUARD))::iterator) {
					if (Files.isRegularFile(p)) {
						sources.sourceFiles.add(p.getFileName().toString());
					}
					if (p.toString().endsWith(".java")) {
						files.add(p.toFile());
					}
					else if (p.toString().endsWith(".py")) {
						String python = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
						Matcher word = pythonWord.matcher(python);
						while (word.find()) {
							sources.pythonWords.add(word.group());
						}
						Matcher m = pythonName.matcher(python);
						while (m.find()) {
							if (m.group(1) != null) {
								sources.pythonTypes.add(m.group(1));
								continue;
							}
							for (String imported : m.group(2).replaceAll("[()]", "").split(",")) {
								for (String name : imported.trim().split("\\s+as\\s+")) {
									if (isSpelledAsAType(name.trim())) {
										sources.pythonTypes.add(name.trim());
									}
								}
							}
						}
					}
				}
			}
		}
		List<ImportTree> imports = new ArrayList<>();
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
		try (StandardJavaFileManager manager = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
			JavacTask task = (JavacTask) javac.getTask(null, manager, diagnostics,
					List.of("--release", release, "-proc:none"), null, manager.getJavaFileObjectsFromFiles(files));
			Iterable<? extends CompilationUnitTree> units = task.parse();
			List<String> errors = diagnostics.getDiagnostics().stream()
					.filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR).map(Object::toString)
					.collect(Collectors.toList());
			if (!errors.isEmpty()) {
				fail("the guard cannot read every type the sources declare, javac failing to parse them:\n"
						+ String.join("\n", errors));
			}
			Path own = ownSource();
			for (CompilationUnitTree unit : units) {
				String pkg = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
				Path file = Path.of(unit.getSourceFile().toUri());
				if (!file.startsWith(REPO_ROOT)) {
					fail("the guard reads " + file + " as a source, which is not under " + REPO_ROOT);
				}
				Path relative = REPO_ROOT.relativize(file);
				boolean production = relative.getNameCount() > 3 && "src".equals(relative.getName(1).toString())
						&& "main".equals(relative.getName(2).toString())
						|| relative.startsWith(DRUGSAFETY_SOURCE_ROOTS.get(0));
				if (production) {
					sources.packages.add(pkg);
				}
				for (Tree declaration : unit.getTypeDecls()) {
					if (declaration instanceof ClassTree) {
						declare((ClassTree) declaration, pkg, sources, production);
					}
				}
				if (!file.normalize().equals(own)) {
					imports.addAll(unit.getImports());
				}
			}
		}
		for (ImportTree declaration : imports) {
			String name = declaration.getQualifiedIdentifier().toString();
			if (declaration.isStatic()) {
				name = name.substring(0, name.lastIndexOf('.'));
			}
			else if (name.endsWith(".*")) {
				sources.importedPackages.add(name.substring(0, name.length() - 2));
				continue;
			}
			if (!sources.qualifiedTypes.containsKey(name)) {
				String simpleName = name.substring(name.lastIndexOf('.') + 1);
				String pkg = name.substring(0, Math.max(name.lastIndexOf('.'), 0));
				sources.importedTypes.computeIfAbsent(simpleName, n -> new LinkedHashSet<>()).add(name);
				if (sources.outsideType(name, true) == null) {
					sources.unreadableTypes.add(simpleName);
					sources.unreadableQualifiedTypes.add(name);
				}
				sources.importedPackages.add(pkg);
			}
		}
		return sources;
	}

	/**
	 * Reads {@code tree}, declared under {@code qualifier}, into {@code sources}, with its member types: it decides
	 * its simple name where {@code decides}, as a top-level type of the production code's does, and so does a
	 * public or protected member type of a type that decides, a member of an interface being public.
	 */
	private static ParsedType declare(ClassTree tree, String qualifier, ParsedSources sources, boolean decides) {
		String name = tree.getSimpleName().toString();
		String qualified = qualifier.isEmpty() ? name : qualifier + "." + name;
		ParsedType type = new ParsedType();
		type.decides = decides;
		if (decides) {
			sources.decidingTypes.add(name);
		}
		sources.qualifiedTypes.put(qualified, type);
		if (tree.getKind() == Tree.Kind.ENUM) {
			type.members.add("values");
			type.members.add("valueOf");
		}
		for (Tree member : tree.getMembers()) {
			if (member instanceof MethodTree) {
				type.members.add(((MethodTree) member).getName().toString());
			}
			else if (member instanceof VariableTree) {
				type.members.add(((VariableTree) member).getName().toString());
				type.fields.add(((VariableTree) member).getName().toString());
			}
			else if (member instanceof ClassTree) {
				ClassTree memberType = (ClassTree) member;
				Set<Modifier> flags = memberType.getModifiers().getFlags();
				boolean memberDecides = decides && (flags.contains(Modifier.PUBLIC)
						|| flags.contains(Modifier.PROTECTED) || tree.getKind() == Tree.Kind.INTERFACE
						|| tree.getKind() == Tree.Kind.ANNOTATION_TYPE);
				type.nested.put(memberType.getSimpleName().toString(),
						declare(memberType, qualified, sources, memberDecides));
			}
		}
		sources.types.computeIfAbsent(name, n -> new ArrayList<>()).add(type);
		return type;
	}

	/** One type as {@link #parsedSources} reads it: its methods, fields and enum constants, and its member types. */
	private static final class ParsedType {

		final Set<String> members = new LinkedHashSet<>();

		/** Its fields and enum constants, which are among its members too. */
		final Set<String> fields = new LinkedHashSet<>();

		final Map<String, ParsedType> nested = new LinkedHashMap<>();

		/**
		 * Whether it decides its simple name, as {@link ParsedSources#typesNamed} reads one: a top-level type of the
		 * production code's, or a public or protected member type of one that decides, a member of an interface being
		 * public, as {@code ChartSearchService.ChartAnswer} is. A test's types do not, nor do the production code's
		 * other member types.
		 */
		boolean decides;
	}

	/** The sources as {@link #parsedSources} reads them, and the types from outside the module they reach. */
	private static final class ParsedSources {

		/** Each type the module declares, by its simple name. */
		final Map<String, List<ParsedType>> types = new LinkedHashMap<>();

		/** Each type the module declares, by its qualified name. */
		final Map<String, ParsedType> qualifiedTypes = new LinkedHashMap<>();

		/** The simple name of each type of the module's that decides its name ({@link ParsedType#decides}). */
		final Set<String> decidingTypes = new LinkedHashSet<>();

		/** Each package the production code declares a type in. */
		final Set<String> packages = new LinkedHashSet<>();

		/**
		 * Each type from outside the module that a source but this class imports, or imports a member of, by simple
		 * name.
		 */
		final Map<String, Set<String>> importedTypes = new LinkedHashMap<>();

		/**
		 * Each package a source but this class imports whole, or from which it imports a type from outside the
		 * module.
		 */
		final Set<String> importedPackages = new LinkedHashSet<>();

		/** The name of each file in the source roots, a {@code .java} file's and any other's alike. */
		final Set<String> sourceFiles = new LinkedHashSet<>();

		/** The name of each file and directory at the repository root, as the root spells it. */
		final Set<String> rootFiles = new LinkedHashSet<>();

		/** Each type the sources import that this module's test classpath cannot load, known by its name alone. */
		final Set<String> unreadableTypes = new LinkedHashSet<>();

		/** Each type the sources import that this module's test classpath cannot load, by its qualified name. */
		final Set<String> unreadableQualifiedTypes = new LinkedHashSet<>();

		/** Each class {@code eval}'s Python declares, and each name it imports that is spelled as a type is. */
		final Set<String> pythonTypes = new LinkedHashSet<>();

		/**
		 * Each name {@code eval}'s Python spells as a word, in a comment or a string too, which a type of
		 * {@link #pythonTypes} is read to have.
		 */
		final Set<String> pythonWords = new LinkedHashSet<>();

		/** The JDK's types, as the release the build compiles the module for declares them. */
		final JdkRelease jdk;

		private final Map<String, List<OutsideType>> outsideTypes = new LinkedHashMap<>();

		ParsedSources(JdkRelease jdk) {
			this.jdk = jdk;
		}

		/**
		 * Whether {@code symbol} names a file from the repository root, or a file in a source root, as its directory
		 * spells its name: a span holds no slash, so names no file below the root but these.
		 */
		boolean isAPath(String symbol) {
			return rootFiles.contains(symbol) || sourceFiles.contains(symbol);
		}

		/**
		 * The index of the segment of {@code segments} that names the type a citation starts from: the first that
		 * starts with a capital, where every segment before it is in lower case, a package's; else none, -1.
		 */
		int typeSegment(String[] segments) {
			for (int i = 0; i < segments.length; i++) {
				if (Character.isUpperCase(segments[i].charAt(0))) {
					return i;
				}
				if (!segments[i].matches("[a-z][a-z0-9_]*")) {
					return -1;
				}
			}
			return -1;
		}

		/**
		 * Whether a span that does not start with a dot sets the class a span that does continues: it is no
		 * path, or is a {@code .java} file's name, and the segment that names its type names a type the guard
		 * finds or is spelled as one.
		 */
		boolean mayNameAClass(String symbol) {
			String[] segments = symbol.split("\\.");
			int k = typeSegment(segments);
			if (k < 0 || (isAPath(symbol) && !symbol.endsWith(".java"))) {
				return false;
			}
			return isSpelledAsAType(segments[k]) || (k == 0 ? hasATypeNamed(segments[0]) : knowsTheType(segments, k));
		}

		/**
		 * The class a span that may name one sets: the longest run of its segments, from its first on, that
		 * names a type, as {@link #namesAType} says; else the segments that name its type. So a cited member
		 * sets the type that declares it, a {@code .java} file's name the class it spells, and a citation that
		 * runs through a field the type that declares the field, never the field.
		 */
		String classOf(String symbol) {
			String[] segments = symbol.split("\\.");
			int k = typeSegment(segments);
			for (int end = segments.length; end > k + 1; end--) {
				String run = String.join(".", Arrays.asList(segments).subList(0, end));
				if (namesAType(run)) {
					return run;
				}
			}
			return qualifiedName(segments, k);
		}

		/**
		 * Whether a type of the module's, one {@code eval}'s Python declares or imports, one the guard knows by its
		 * name alone, or one from outside the module that it finds, is named {@code name}: the last looked for, as
		 * {@link #resolves} looks, only under a name with a capital first and no underscore.
		 */
		boolean hasATypeNamed(String name) {
			return types.containsKey(name) || pythonTypes.contains(name) || unreadableTypes.contains(name)
					|| name.matches("[A-Z][A-Za-z0-9]*") && !outsideTypes(name).isEmpty();
		}

		/** The qualified name {@code segments} spell through their type's segment, {@code k}. */
		private static String qualifiedName(String[] segments, int k) {
			return String.join(".", Arrays.asList(segments).subList(0, k + 1));
		}

		/**
		 * Whether a type of the module's, one known by its name alone, or one from outside the module, has the
		 * qualified name {@code segments} spell through {@code k}.
		 */
		private boolean knowsTheType(String[] segments, int k) {
			String qualifiedName = qualifiedName(segments, k);
			return qualifiedTypes.containsKey(qualifiedName) || unreadableQualifiedTypes.contains(qualifiedName)
					|| outsideType(qualifiedName, false) != null;
		}

		/**
		 * The module's types a citation's first segment, {@code name}, names: its types of that name that decide it
		 * ({@link ParsedType#decides}), where the production code declares one; else every type of that name, a
		 * test's and member types of several types alike. None where it declares no type of that name.
		 */
		List<ParsedType> typesNamed(String name) {
			List<ParsedType> named = types.get(name);
			return named == null || !decidingTypes.contains(name) ? named
					: named.stream().filter(type -> type.decides).collect(Collectors.toList());
		}

		/** Whether each segment of {@code symbol} from its type's on names a type: that type, then its member types. */
		boolean namesAType(String symbol) {
			String[] segments = symbol.split("\\.");
			int k = typeSegment(segments);
			if (k < 0) {
				return false;
			}
			if (k == 0) {
				if (types.containsKey(segments[0]) && namesMemberTypes(typesNamed(segments[0]), segments, 1)) {
					return true;
				}
				if (decidingTypes.contains(segments[0])) {
					return false;
				}
				for (OutsideType type : outsideTypes(segments[0])) {
					if (namesMemberTypes(type, segments, 1)) {
						return true;
					}
				}
				return false;
			}
			String qualifiedName = qualifiedName(segments, k);
			ParsedType declared = qualifiedTypes.get(qualifiedName);
			if (declared != null) {
				return namesMemberTypes(List.of(declared), segments, k + 1);
			}
			OutsideType outside = outsideType(qualifiedName, false);
			return outside != null && namesMemberTypes(outside, segments, k + 1);
		}

		/**
		 * Whether the type a citation starts from has the rest: {@code TRUE} where one has, {@code FALSE}
		 * where types of that name are found and none has it, {@code null} where none is found, or where none
		 * has it and one cannot be read, being known by its name alone or beyond reflection, or one has a field,
		 * {@code class} or a word {@code eval}'s Python spells that more segments follow, naming what its value has.
		 * Where the production code declares a type that decides the name, the types that decide it are the ones
		 * found, as {@link #typesNamed} says;
		 * else the module's types of the name, a test's among them, those from outside it, one {@code eval}'s Python
		 * declares or imports, as {@link #inPython} reads it, and one known by its name alone stand side by side, so
		 * a type a source comes to import, or a test to declare, adds to those of its name and takes none away. A
		 * type named by its qualified name is the one of that name.
		 */
		Boolean resolves(String symbol) {
			String[] segments = symbol.split("\\.");
			int k = typeSegment(segments);
			if (k < 0) {
				return null;
			}
			if (k > 0) {
				String qualifiedName = qualifiedName(segments, k);
				ParsedType declared = qualifiedTypes.get(qualifiedName);
				if (declared != null) {
					return resolvesIn(List.of(declared), segments, k + 1);
				}
				OutsideType outside = unreadableQualifiedTypes.contains(qualifiedName) ? null
						: outsideType(qualifiedName, false);
				return outside == null ? null : has(outside, segments, k + 1);
			}
			List<ParsedType> declared = typesNamed(segments[0]);
			Boolean inTheModule = declared == null ? null : resolvesIn(declared, segments, 1);
			if (Boolean.TRUE.equals(inTheModule) || decidingTypes.contains(segments[0])
					|| !segments[0].matches("[A-Z][A-Za-z0-9]*")) {
				return inTheModule;
			}
			boolean found = declared != null;
			boolean unread = found && inTheModule == null || unreadableTypes.contains(segments[0]);
			for (OutsideType type : outsideTypes(segments[0])) {
				Boolean has = has(type, segments, 1);
				if (Boolean.TRUE.equals(has)) {
					return true;
				}
				unread |= has == null;
				found = true;
			}
			if (pythonTypes.contains(segments[0])) {
				Boolean has = inPython(segments);
				if (Boolean.TRUE.equals(has)) {
					return true;
				}
				unread |= has == null;
				found = true;
			}
			return unread || !found ? null : Boolean.FALSE;
		}

		/**
		 * Whether a class {@code eval}'s Python declares or imports, named by the first of {@code segments}, has
		 * the rest, as the guard reads one: the name after it, where {@code eval}'s Python spells that name as a
		 * word, and {@code null} where more segments follow that name, which name what its value has, not read.
		 */
		private Boolean inPython(String[] segments) {
			if (segments.length == 1) {
				return true;
			}
			if (!pythonWords.contains(segments[1])) {
				return Boolean.FALSE;
			}
			return segments.length == 2 ? Boolean.TRUE : null;
		}

		/**
		 * The type {@code symbol} names that the guard knows is not there, or none: the first segment of a
		 * citation, spelled as a type, where it names no type the guard finds, a class cited alone among them; or
		 * a qualified name that no type has, where it is in a package whose every type the guard finds, as
		 * {@link #holdsEveryTypeOf} says, or where its simple name is that of a type that decides it, under a
		 * package that type is not in.
		 */
		String missingType(String symbol) {
			String[] segments = symbol.split("\\.");
			int k = typeSegment(segments);
			if (k == 0) {
				return isSpelledAsAType(segments[0]) && !hasATypeNamed(segments[0]) ? segments[0] : null;
			}
			if (k < 0) {
				return null;
			}
			return (holdsEveryTypeOf(String.join(".", Arrays.asList(segments).subList(0, k)))
					|| decidingTypes.contains(segments[k])) && !knowsTheType(segments, k)
							? qualifiedName(segments, k) : null;
		}

		/**
		 * Whether the guard finds every type {@code pkg} has: a package of the production code's, or one under one
		 * of them, which no other code declares types in, or one of the JDK's. A library's package is none, though
		 * this module's test classpath loads each type the sources import from it: another jar may add to the
		 * package, as omod's {@code openmrs-web} adds {@code OpenmrsCharacterEscapes} to core's {@code org.openmrs}.
		 */
		private boolean holdsEveryTypeOf(String pkg) {
			return packages.contains(pkg) || packages.stream().anyMatch(declared -> pkg.startsWith(declared + "."))
					|| jdk.packages.contains(pkg);
		}

		/**
		 * The types from outside the module named {@code name}, as the guard finds them: one the sources
		 * import, one in a package they import a type from that this module's test classpath holds, this class's
		 * own imports apart, and one in {@code java.lang}, which every source has without importing it. None
		 * other, the JDK's included: one
		 * the sources do not reach so is cited by its qualified name. A type the module declares is none of
		 * them, in whatever package.
		 */
		List<OutsideType> outsideTypes(String name) {
			return outsideTypes.computeIfAbsent(name, simpleName -> {
				List<OutsideType> found = new ArrayList<>();
				for (String imported : importedTypes.getOrDefault(simpleName, Set.of())) {
					add(found, outsideType(imported, true));
				}
				for (String pkg : importedPackages) {
					if (!qualifiedTypes.containsKey(pkg + "." + simpleName)) {
						add(found, outsideType(pkg + "." + simpleName, false));
					}
				}
				add(found, jdk.type("java.lang." + simpleName));
				return found;
			});
		}

		/**
		 * The public or protected type from outside the module named {@code qualifiedName}, or none: one of the
		 * JDK's as the release the module compiles for declares it, in a package the release exports, any
		 * other read by reflection off this module's test classpath, where {@code nested} its member types
		 * joined by dots too. A type reflection loads from one of the modules of the JDK that runs the guard
		 * is none, so a JDK type in a package the release does not export, or one it lacks, is none on each.
		 */
		OutsideType outsideType(String qualifiedName, boolean nested) {
			if (jdk.holds(qualifiedName)) {
				return jdk.type(qualifiedName);
			}
			Class<?> type = load(qualifiedName, nested);
			if (type == null || JdkRelease.isTheJdks(type)) {
				return null;
			}
			try {
				for (Class<?> enclosing = type; enclosing != null; enclosing = enclosing.getEnclosingClass()) {
					int modifiers = enclosing.getModifiers();
					if (!java.lang.reflect.Modifier.isPublic(modifiers) && (enclosing.getEnclosingClass() == null
							|| !java.lang.reflect.Modifier.isProtected(modifiers))) {
						return null;
					}
				}
			}
			catch (LinkageError e) {
				return null;
			}
			return new ReflectedType(type, jdk);
		}

		private static void add(List<OutsideType> found, OutsideType type) {
			if (type != null && !found.contains(type)) {
				found.add(type);
			}
		}

		/** The class {@code dotted} names, or none; where {@code nested}, its member types may be joined by dots. */
		private static Class<?> load(String dotted, boolean nested) {
			String name = dotted;
			while (true) {
				try {
					return Class.forName(name, false, ProjectInstructionsGuardTest.class.getClassLoader());
				}
				catch (ClassNotFoundException | LinkageError e) {
					int dot = name.lastIndexOf('.');
					if (!nested || dot < 0) {
						return null;
					}
					name = name.substring(0, dot) + "$" + name.substring(dot + 1);
				}
			}
		}
	}

	/**
	 * The JDK's packages as javac declares them for one release: the packages the release's modules export to
	 * every module, {@code com.sun.source}'s among them, and their public and protected types and members. Only
	 * those: a JDK running its own release shows javac the rest too, where a later JDK reads the release's API
	 * data, which leaves them out. A JDK running its own release reads its own image, so JDK 11 shows an export
	 * an update of it added, as {@code com.sun.jndi.ldap.spi}, which JDKs 17 and 21 do not show for release 11.
	 * The guard reads the JDK's types here
	 * alone: reflection finds none of them ({@link ParsedSources#outsideType}), and what a type it does find
	 * inherits from one is read here too ({@link #declarationOf}).
	 */
	private static final class JdkRelease {

		private final Elements elements;

		/** Each package the release's modules export to every module. */
		final Set<String> packages = new LinkedHashSet<>();

		JdkRelease(JavaCompiler javac, String release) {
			JavacTask task = (JavacTask) javac.getTask(null, null, null, List.of("--release", release, "-proc:none"),
					null, List.of());
			elements = task.getElements();
			// javac lists its modules only once it has looked a type up
			elements.getTypeElement("java.lang.Object");
			for (ModuleElement module : elements.getAllModuleElements()) {
				for (ModuleElement.ExportsDirective export : ElementFilter.exportsIn(module.getDirectives())) {
					if (export.getTargetModules() == null) {
						packages.add(export.getPackage().getQualifiedName().toString());
					}
				}
			}
		}

		/**
		 * Whether {@code qualifiedName} names a type in one of {@link #packages}, a member type included: its
		 * package is its segments before the first that starts with a capital, as every type of the JDK's does.
		 */
		boolean holds(String qualifiedName) {
			String[] segments = qualifiedName.split("\\.");
			int type = 0;
			while (type < segments.length && !Character.isUpperCase(segments[type].charAt(0))) {
				type++;
			}
			return type > 0 && type < segments.length
					&& packages.contains(String.join(".", Arrays.asList(segments).subList(0, type)));
		}

		/** The public or protected type the release declares under {@code canonicalName}, or none. */
		ReleasedType type(String canonicalName) {
			TypeElement type = elements.getTypeElement(canonicalName);
			for (Element enclosing = type; enclosing instanceof TypeElement;
					enclosing = enclosing.getEnclosingElement()) {
				if (!isPublicOrProtected(enclosing)) {
					return null;
				}
			}
			return type == null ? null : new ReleasedType(type, elements);
		}

		/**
		 * The release's declaration of {@code type}, one of the JDK's that a type read by reflection extends
		 * or implements, or none, where the release lacks it or exports no package that holds it.
		 */
		ReleasedType declarationOf(Class<?> type) {
			String name = type.getCanonicalName();
			return name == null || !holds(name) ? null : type(name);
		}

		/** Whether {@code type} is the JDK's: loaded from one of the modules of the JDK that runs the guard. */
		static boolean isTheJdks(Class<?> type) {
			return type.getModule().isNamed();
		}
	}

	private static boolean isPublicOrProtected(Element element) {
		return element.getModifiers().contains(Modifier.PUBLIC) || element.getModifiers().contains(Modifier.PROTECTED);
	}

	/** A type from outside the module, as {@link ParsedSources} reads it. */
	private abstract static class OutsideType {

		/** Its member type named {@code name}, an inherited one included, or none. */
		abstract OutsideType memberType(String name);

		/** Whether a method, field or member type of it is named {@code name}, inherited ones included. */
		abstract boolean hasMember(String name);

		/** Whether a field or enum constant of it is named {@code name}, inherited ones included. */
		abstract boolean hasField(String name);
	}

	/**
	 * A type read by reflection off this module's test classpath, with its public and protected members, the
	 * ones it inherits from its superclasses and interfaces included, as the JDK's are read: an interface's
	 * static methods are not inherited, by a class or by an interface that extends it. What it inherits from
	 * a type of the JDK's is what the release declares that type to have ({@link JdkRelease#declarationOf}),
	 * not what reflection reads off the JDK that runs the guard, so it is read alike on each. Reflection
	 * throws a {@link LinkageError} where it cannot read one of those types.
	 */
	private static final class ReflectedType extends OutsideType {

		private final Class<?> type;

		private final JdkRelease jdk;

		ReflectedType(Class<?> type, JdkRelease jdk) {
			this.type = type;
			this.jdk = jdk;
		}

		@Override
		OutsideType memberType(String name) {
			for (Class<?> supertype : supertypes()) {
				if (JdkRelease.isTheJdks(supertype)) {
					ReleasedType declared = jdk.declarationOf(supertype);
					OutsideType member = declared == null ? null : declared.memberType(name);
					if (member != null) {
						return member;
					}
					continue;
				}
				for (Class<?> member : supertype.getDeclaredClasses()) {
					if (member.getSimpleName().equals(name) && isPublicOrProtected(member.getModifiers())) {
						return new ReflectedType(member, jdk);
					}
				}
			}
			return null;
		}

		@Override
		boolean hasMember(String name) {
			for (Class<?> supertype : supertypes()) {
				if (JdkRelease.isTheJdks(supertype)) {
					ReleasedType declared = jdk.declarationOf(supertype);
					if (declared != null && declared.hasInheritedMember(name)) {
						return true;
					}
					continue;
				}
				for (Method method : supertype.getDeclaredMethods()) {
					if (method.getName().equals(name) && isPublicOrProtected(method.getModifiers())
							&& (supertype == type || !supertype.isInterface()
									|| !java.lang.reflect.Modifier.isStatic(method.getModifiers()))) {
						return true;
					}
				}
			}
			return hasField(name) || memberType(name) != null;
		}

		@Override
		boolean hasField(String name) {
			for (Class<?> supertype : supertypes()) {
				if (JdkRelease.isTheJdks(supertype)) {
					ReleasedType declared = jdk.declarationOf(supertype);
					if (declared != null && declared.hasField(name)) {
						return true;
					}
					continue;
				}
				for (Field field : supertype.getDeclaredFields()) {
					if (field.getName().equals(name) && isPublicOrProtected(field.getModifiers())) {
						return true;
					}
				}
			}
			return false;
		}

		/**
		 * This type, its superclasses, and every interface one of them extends or implements, short of those
		 * of a type of the JDK's, whose own the release's declaration of it holds.
		 */
		private List<Class<?>> supertypes() {
			List<Class<?>> found = new ArrayList<>(List.of(type));
			for (int i = 0; i < found.size(); i++) {
				if (JdkRelease.isTheJdks(found.get(i))) {
					continue;
				}
				List<Class<?>> parents = new ArrayList<>(Arrays.asList(found.get(i).getInterfaces()));
				if (found.get(i).getSuperclass() != null) {
					parents.add(found.get(i).getSuperclass());
				}
				for (Class<?> parent : parents) {
					if (!found.contains(parent)) {
						found.add(parent);
					}
				}
			}
			return found;
		}

		private static boolean isPublicOrProtected(int modifiers) {
			return java.lang.reflect.Modifier.isPublic(modifiers) || java.lang.reflect.Modifier.isProtected(modifiers);
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof ReflectedType && type.equals(((ReflectedType) other).type);
		}

		@Override
		public int hashCode() {
			return type.hashCode();
		}
	}

	/** A public or protected type of the JDK's, as javac declares it for the release the module compiles for. */
	private static final class ReleasedType extends OutsideType {

		private final TypeElement type;

		private final Elements elements;

		ReleasedType(TypeElement type, Elements elements) {
			this.type = type;
			this.elements = elements;
		}

		@Override
		OutsideType memberType(String name) {
			for (TypeElement member : ElementFilter.typesIn(elements.getAllMembers(type))) {
				if (member.getSimpleName().contentEquals(name) && isPublicOrProtected(member)) {
					return new ReleasedType(member, elements);
				}
			}
			return null;
		}

		@Override
		boolean hasMember(String name) {
			return elements.getAllMembers(type).stream()
					.anyMatch(member -> member.getSimpleName().contentEquals(name) && isPublicOrProtected(member));
		}

		/**
		 * Whether a type that extends or implements this one inherits a method, field or member type of it
		 * named {@code name}: one it has, but for its own static methods where it is an interface.
		 */
		boolean hasInheritedMember(String name) {
			boolean anInterface = type.getKind().isInterface();
			return elements.getAllMembers(type).stream()
					.anyMatch(member -> member.getSimpleName().contentEquals(name) && isPublicOrProtected(member)
							&& !(anInterface && member.getKind() == ElementKind.METHOD
									&& member.getModifiers().contains(Modifier.STATIC)));
		}

		@Override
		boolean hasField(String name) {
			return ElementFilter.fieldsIn(elements.getAllMembers(type)).stream()
					.anyMatch(field -> field.getSimpleName().contentEquals(name) && isPublicOrProtected(field));
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof ReleasedType && type.equals(((ReleasedType) other).type);
		}

		@Override
		public int hashCode() {
			return type.hashCode();
		}
	}

	/**
	 * Whether {@code type} has what {@code segments} name from {@code from} on: a member type for each but
	 * the last and, last, a method, field or member type, inherited ones included, or {@code class}.
	 * {@code null} where reflection cannot read it, or where a field or enum constant, or {@code class}, has
	 * more segments after it: those name what its value has, which is not read.
	 */
	private static Boolean has(OutsideType type, String[] segments, int from) {
		try {
			OutsideType current = type;
			for (int i = from; i < segments.length; i++) {
				boolean last = i == segments.length - 1;
				if (last && (OBJECT_METHODS.contains(segments[i]) || "class".equals(segments[i])
						|| current.hasMember(segments[i]))) {
					return true;
				}
				OutsideType member = current.memberType(segments[i]);
				if (member == null) {
					return !last && ("class".equals(segments[i]) || current.hasField(segments[i])) ? null
							: Boolean.FALSE;
				}
				current = member;
			}
			return true;
		}
		catch (LinkageError e) {
			return null;
		}
	}

	/** Whether each segment of {@code segments} from {@code from} on names a member type, in turn, of {@code type}. */
	private static boolean namesMemberTypes(OutsideType type, String[] segments, int from) {
		try {
			OutsideType current = type;
			for (int i = from; i < segments.length && current != null; i++) {
				current = current.memberType(segments[i]);
			}
			return current != null;
		}
		catch (LinkageError e) {
			return false;
		}
	}

	private static int count(String line, String token) {
		int n = 0;
		int i = line.indexOf(token);
		while (i >= 0) {
			n++;
			i = line.indexOf(token, i + token.length());
		}
		return n;
	}

	private static void assertNoViolations(List<String> violations) {
		if (!violations.isEmpty()) {
			StringBuilder sb = new StringBuilder();
			sb.append(violations.size()).append(" project-instruction violation(s) found:\n\n");
			for (String v : violations) {
				sb.append("  - ").append(v).append("\n");
			}
			sb.append("\nSee the 'Documenting a decision' section of CLAUDE.md: a rule belongs there, ")
					.append("its evidence belongs in docs/adr.md or in javadoc.");
			fail(sb.toString());
		}
	}
}
