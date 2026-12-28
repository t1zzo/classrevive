package dev.classrevive.pipeline;

import dev.classrevive.engine.WorkerConcurrency;
import dev.classrevive.model.ClassInfo;
import dev.classrevive.selection.NestingForms;
import dev.classrevive.selection.SelectionResult;
import dev.classrevive.verification.ClassRoundTrip;
import dev.classrevive.verification.CompilerVerifier;
import dev.classrevive.verification.MethodRoundTrip;
import dev.classrevive.verification.PartialRoundTrip;
import dev.classrevive.verification.VerificationResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Phase 2DR: when the selected sources do not compile as a whole, what they deliver is measured file by file (Phase 2BP):
 * classes that compile on their own against the original classes, and their bodies that round-trip. The selection grows
 * from the engine tree with the fewest javac errors and replaces only files that fail or are missing, so it never compares
 * two versions of a file by that measure. a large obfuscated jar with JD-Core: 694 of the 715 selected files were JD-Core's, and 90 of them
 * did not compile on their own where another engine's version did.
 *
 * <p>This stage compiles, against the original classes, every other engine's version of each family (an outer file and its
 * {@code $} files) that the selected sources hold short of perfect, one per-file round trip per engine. A family is taken
 * from another engine only as a whole, only when that engine holds it as the same files, and only when its version is at
 * least as good on both measures (classes compiling on their own, bodies identical or equivalent) and better on one. The
 * swapped sources are then verified as a whole and file by file, and kept only by the never-worse rule of Phase 2DP: at
 * least as good on every measure and better on one. Nothing is tuned to a sample.
 *
 * <p>The engines' versions are measured at once, at most {@link WorkerConcurrency#limit()} at a time. Each writes
 * only under its own folder, and the choice is made afterwards in engine order, so it does not depend on which ends first.
 */
final class PerFileSwap {
    static final String DIRECTORY = "per-file-swap";
    static final String CANDIDATE = "per-file-swap";

    private PerFileSwap() {}

    /** One family's measure in one per-file round trip: classes it produced, and their identical or equivalent bodies. */
    record Measure(int classes, int bodies) {
        boolean dominates(Measure other) {
            return classes >= other.classes && bodies >= other.bodies && (classes > other.classes || bodies > other.bodies);
        }
    }
    /** A family taken whole from {@code engine}: its files and its measure before (selected) and after (that engine's). */
    record Swap(String family, String engine, List<String> files, Measure before, Measure after) {}
    /** One engine's versions to measure: the families tried, their copied {@code sources}, and the folder of the measure. */
    record Trial(String engine, Set<String> families, Path sources, Path work) {}
    /** Measures one trial; null when the originals' release cannot be compiled. */
    interface Meter { PartialRoundTrip.Result measure(Trial trial) throws IOException; }
    record Plan(List<Swap> swaps, TreeMap<String,Path> files, TreeMap<String,String> origins) {}
    /** The selection and per-file round trip the job keeps, and the text recorded in selection.txt and report.txt. */
    /** {@code json}: the stage as report.json records it (Phase 2DV). */
    record Outcome(SelectionResult selection, PartialRoundTrip.Result perFile, boolean kept, String text, Map<String,Object> json) {}

    /**
     * Proposes the swaps for the sources in {@code selected}, whose per-file round trip is {@code base}. {@code candidates}
     * maps engine ids to their source trees; each other engine's versions are measured in {@code work}/{@code <engine>}.
     */
    static Plan propose(Path selected, Map<String,String> provenance, PartialRoundTrip.Result base, Map<String,Path> candidates,
                        Path work, List<ClassInfo> originals, Duration timeout, List<Path> dependencies, Path classes) throws IOException {
        var mix = inventory(selected);
        var families = families(mix.keySet());
        var expected = new HashMap<String,Integer>();
        for (var info : originals) if (!info.name().equals("module-info")) expected.merge(NestingForms.family(info.name() + ".java"), 1, Integer::sum);
        var before = measures(base.classes());
        var perfect = perfect(base.classes(), expected);
        var best = new TreeMap<String,Measure>(); var pick = new TreeMap<String,String>();
        for (var family : families.keySet()) best.put(family, before.getOrDefault(family, new Measure(0, 0)));
        var trees = new TreeMap<String,TreeMap<String,Path>>();
        var trials = new ArrayList<Trial>();
        for (var engine : new TreeMap<>(candidates).entrySet()) {
            var theirs = inventory(engine.getValue());
            trees.put(engine.getKey(), theirs);
            var tried = new TreeMap<String,Path>();
            for (var family : families.entrySet()) {
                if (perfect.contains(family.getKey())) continue;
                var mine = family.getValue();
                if (!sameFiles(mine, theirs, family.getKey())) continue;
                boolean differs = false;
                for (var file : mine) if (Files.mismatch(mix.get(file), theirs.get(file)) != -1) { differs = true; break; }
                if (!differs) continue;
                for (var file : mine) tried.put(file, theirs.get(file));
            }
            if (tried.isEmpty()) continue;
            Path root = Files.createDirectories(work.resolve(engine.getKey()));
            Path sources = root.resolve("sources");
            copy(tried, sources);
            trials.add(new Trial(engine.getKey(), families(tried.keySet()).keySet(), sources, root.resolve("per-file")));
        }
        var results = measureAll(trials, trial -> new PartialRoundTrip().measure(trial.sources(), trial.work(), originals, timeout, dependencies, classes));
        for (int i = 0; i < trials.size(); i++) {
            var measured = results.get(i);
            if (measured == null) continue;
            var after = measures(measured.classes());
            for (var family : trials.get(i).families()) {
                var value = after.getOrDefault(family, new Measure(0, 0));
                if (value.dominates(best.get(family))) { best.put(family, value); pick.put(family, trials.get(i).engine()); }
            }
        }
        var files = new TreeMap<>(mix); var origins = new TreeMap<>(provenance);
        var swaps = new ArrayList<Swap>();
        for (var choice : pick.entrySet()) {
            var theirs = trees.get(choice.getValue());
            var members = families.get(choice.getKey());
            for (var file : members) { files.put(file, theirs.get(file)); origins.put(file, choice.getValue()); }
            swaps.add(new Swap(choice.getKey(), choice.getValue(), members, before.getOrDefault(choice.getKey(), new Measure(0, 0)), best.get(choice.getKey())));
        }
        return new Plan(swaps, files, origins);
    }

    /** The trials measured at once, at most {@link WorkerConcurrency#limit()} at a time; results in the trials' order. */
    static List<PartialRoundTrip.Result> measureAll(List<Trial> trials, Meter meter) throws IOException {
        if (trials.isEmpty()) return List.of();
        var tasks = new ArrayList<Future<PartialRoundTrip.Result>>();
        var results = new ArrayList<PartialRoundTrip.Result>();
        try (var executor = Executors.newFixedThreadPool(Math.min(WorkerConcurrency.limit(), trials.size()))) {
            try {
                for (var trial : trials) tasks.add(executor.submit(() -> meter.measure(trial)));
                for (var task : tasks) results.add(task.get());
            } catch (ExecutionException error) {
                tasks.forEach(task -> task.cancel(true));
                if (error.getCause() instanceof IOException io) throw io;
                if (error.getCause() instanceof RuntimeException runtime) throw runtime;
                throw new IOException("Per-file swap measurement failed", error.getCause());
            } catch (InterruptedException error) {
                tasks.forEach(task -> task.cancel(true));
                Thread.currentThread().interrupt();
                throw new IOException("Per-file swap interrupted");
            }
        }
        return results;
    }

    /**
     * Runs the stage under {@code root} (the selection's own folder: {@code root}/selection, {@code root}/per-file). When
     * the swapped sources are kept they replace {@code root}/selection/sources and {@code root}/per-file; the sources and
     * per-file round trip they replace stay in {@code root}/per-file-swap/.
     */
    static Outcome apply(SelectionResult selection, PartialRoundTrip.Result perFile, Map<String,Path> candidates, Path root,
                         List<ClassInfo> originals, Duration timeout, List<Path> dependencies, Path classes, boolean stubBacked) throws IOException {
        Path work = Files.createDirectories(root.resolve(DIRECTORY));
        Path selected = root.resolve("selection").resolve("sources");
        var plan = propose(selected, selection.provenance(), perFile, candidates, work, originals, timeout, dependencies, classes);
        var text = new StringBuilder("Per-file swap (Phase 2DR): each family the selected sources hold short of perfect, compiled on its own"
            + " against the original classes in every other engine's version; a family is taken whole, from an engine that holds it as the"
            + " same files, when its version is at least as good (classes compiling on their own, bodies identical or equivalent) and better"
            + " on one; behavior not verified.\n");
        if (plan.swaps().isEmpty()) {
            text.append("  no family recovered more in another engine's version; the selection is unchanged\n");
            var json = new TreeMap<String,Object>(); json.put("proposed", 0); json.put("kept", false);
            return record(root, work, new Outcome(selection, perFile, false, text.toString(), json));
        }
        int classesBefore = 0, classesAfter = 0, bodiesBefore = 0, bodiesAfter = 0;
        for (var swap : plan.swaps()) {
            classesBefore += swap.before().classes(); classesAfter += swap.after().classes();
            bodiesBefore += swap.before().bodies(); bodiesAfter += swap.after().bodies();
        }
        text.append("  ").append(plan.swaps().size()).append(" famil").append(plan.swaps().size() == 1 ? "y" : "ies").append(" proposed (");
        var byEngine = new TreeMap<String,Integer>();
        plan.swaps().forEach(swap -> byEngine.merge(swap.engine(), 1, Integer::sum));
        text.append(String.join(", ", byEngine.entrySet().stream().map(item -> item.getValue() + " from " + item.getKey()).toList()))
            .append("): classes compiling on their own ").append(classesBefore).append(" -> ").append(classesAfter)
            .append(", bodies ").append(bodiesBefore).append(" -> ").append(bodiesAfter).append(" when measured apart\n");
        Path sources = work.resolve("sources");
        copy(plan.files(), sources);
        var verification = new CompilerVerifier().verify(sources, work.resolve("check"), originals, timeout, dependencies, classes)
            .withStubBacked(stubBacked);
        var swappedPerFile = verification.status() == VerificationResult.Status.COMPILED ? null
            : new PartialRoundTrip().measure(sources, work.resolve("per-file"), originals, timeout, dependencies, classes);
        var swapped = swappedSelection(selection, plan, verification);
        var with = NeverWorse.score(swapped, swappedPerFile); var without = NeverWorse.score(selection, perFile);
        boolean kept = NeverWorse.keeps(with, without);
        text.append("  with the swaps: ").append(with.text()).append("\n  without them: ").append(without.text()).append('\n')
            .append("  ").append(kept ? "kept: at least as good on every measure and better on one" : "not kept: not at least as good on every measure and better on one")
            .append("; the sources ").append(kept ? "they replaced" : "with the swaps").append(" stay in ").append(DIRECTORY).append("/\n");
        var json = new TreeMap<String,Object>();
        json.put("proposed", plan.swaps().size()); json.put("proposed_by_engine", byEngine);
        var apart = new TreeMap<String,Object>();
        apart.put("classes_before", classesBefore); apart.put("classes_after", classesAfter);
        apart.put("bodies_before", bodiesBefore); apart.put("bodies_after", bodiesAfter);
        json.put("measured_apart", apart);
        json.put("with_swaps", NeverWorse.json(with)); json.put("without_swaps", NeverWorse.json(without)); json.put("kept", kept);
        if (!kept) return record(root, work, new Outcome(selection, perFile, false, text.toString(), json));
        Files.move(selected, work.resolve("sources-before"));
        Files.move(sources, selected);
        Path perFileDirectory = root.resolve("per-file");
        if (Files.isDirectory(perFileDirectory, LinkOption.NOFOLLOW_LINKS)) Files.move(perFileDirectory, work.resolve("per-file-before"));
        if (Files.isDirectory(work.resolve("per-file"), LinkOption.NOFOLLOW_LINKS)) Files.move(work.resolve("per-file"), perFileDirectory);
        for (var swap : plan.swaps())
            text.append("  ").append(swap.family()).append(" (").append(swap.files().size()).append(" file").append(swap.files().size() == 1 ? "" : "s")
                .append(") <- ").append(swap.engine()).append(": classes ").append(swap.before().classes()).append(" -> ").append(swap.after().classes())
                .append(", bodies ").append(swap.before().bodies()).append(" -> ").append(swap.after().bodies()).append('\n');
        json.put("selected", swapped.candidate());
        json.put("families", plan.swaps().stream().map(swap -> {
            var row = new TreeMap<String,Object>();
            row.put("family", swap.family()); row.put("engine", swap.engine()); row.put("files", swap.files());
            row.put("classes_before", swap.before().classes()); row.put("classes_after", swap.after().classes());
            row.put("bodies_before", swap.before().bodies()); row.put("bodies_after", swap.after().bodies());
            return (Object) row; }).toList());
        return record(root, work, new Outcome(swapped, swappedPerFile, true, text.toString(), json));
    }

    /** The selection with the swapped families: their repairs, compositions, idiom rewrites and folds no longer apply. */
    static SelectionResult swappedSelection(SelectionResult selection, Plan plan, VerificationResult verification) {
        var swappedFiles = new HashSet<String>();
        plan.swaps().forEach(swap -> swappedFiles.addAll(swap.files()));
        var tried = new ArrayList<>(selection.tried());
        tried.add(new SelectionResult.Attempt(CANDIDATE, plan.origins(), verification));
        return new SelectionResult(CANDIDATE, verification, plan.origins(), selection.attempts() + 1,
            selection.repairs().stream().filter(edit -> !swappedFiles.contains(edit.file())).toList(),
            selection.methods().stream().filter(splice -> !swappedFiles.contains(splice.file())).toList(), tried,
            selection.folds().stream().filter(fold -> !swappedFiles.contains(fold.enumFile()) && !swappedFiles.contains(fold.bodyFile())).toList(),
            selection.idioms().stream().filter(rewrite -> !swappedFiles.contains(rewrite.file())).toList());
    }

    private static Outcome record(Path root, Path work, Outcome outcome) throws IOException {
        Files.writeString(work.resolve("swap.txt"), outcome.text(), StandardCharsets.UTF_8);
        Path report = root.resolve("selection").resolve("selection.txt");
        if (Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS))
            Files.writeString(report, "\n" + outcome.text(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        return outcome;
    }

    /** Per family: the classes a per-file round trip produced and their identical or equivalent bodies. */
    static Map<String,Measure> measures(List<ClassRoundTrip> classes) {
        var result = new TreeMap<String,Measure>();
        for (var value : classes)
            result.merge(NestingForms.family(value.className() + ".java"), new Measure(1, value.identical() + value.equivalent()),
                (a, b) -> new Measure(a.classes() + b.classes(), a.bodies() + b.bodies()));
        return result;
    }
    /** Families whose every original class was produced with every body identical or equivalent: nothing to gain. */
    private static Set<String> perfect(List<ClassRoundTrip> classes, Map<String,Integer> expected) {
        var produced = new HashMap<String,Integer>(); var flawed = new HashSet<String>();
        for (var value : classes) {
            String family = NestingForms.family(value.className() + ".java");
            produced.merge(family, 1, Integer::sum);
            for (var method : value.methods())
                if (method.outcome() != MethodRoundTrip.Outcome.IDENTICAL && method.outcome() != MethodRoundTrip.Outcome.EQUIVALENT_AFTER_NORMALIZATION)
                    flawed.add(family);
        }
        var result = new HashSet<String>();
        for (var item : produced.entrySet())
            if (!flawed.contains(item.getKey()) && item.getValue().equals(expected.get(item.getKey()))) result.add(item.getKey());
        return result;
    }
    /** Families of the given source files; package-info and module-info declare no class to measure and are left alone. */
    private static TreeMap<String,List<String>> families(Collection<String> files) {
        var result = new TreeMap<String,List<String>>();
        for (var file : files) {
            if (file.matches("(.*/)?(package|module)-info\\.java")) continue;
            result.computeIfAbsent(NestingForms.family(file), ignored -> new ArrayList<>()).add(file);
        }
        result.values().forEach(Collections::sort);
        return result;
    }
    /** True when {@code theirs} holds {@code family} as exactly the files {@code mine} names (the same nesting form). */
    private static boolean sameFiles(List<String> mine, NavigableMap<String,Path> theirs, String family) {
        var their = NestingForms.all(theirs, family);
        return their.size() == mine.size() && their.keySet().containsAll(mine);
    }
    /** The .java files under {@code root}, by path relative to it with '/' separators; links are not followed. */
    static TreeMap<String,Path> inventory(Path root) throws IOException {
        var result = new TreeMap<String,Path>();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return result;
        try (var paths = Files.walk(root)) {
            for (var path : paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && path.toString().endsWith(".java")).toList())
                result.put(root.relativize(path).toString().replace('\\', '/'), path);
        }
        return result;
    }
    private static void copy(Map<String,Path> files, Path target) throws IOException {
        Files.createDirectories(target);
        for (var file : files.entrySet()) {
            Path destination = target.resolve(file.getKey()).normalize();
            if (!destination.startsWith(target)) throw new IOException("Unsafe source path: " + file.getKey());
            Files.createDirectories(destination.getParent());
            Files.copy(file.getValue(), destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
