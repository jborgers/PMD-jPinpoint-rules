package com.jpinpoint.perf.tools;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Merger tool for merging categories and company specific custom rules with the generic jpinpoint rules.
 */
@SuppressWarnings("java:S106") // Standard outputs should not be used directly to log anything -
// - considered not applicable for this command-line tool
public class RulesetMerger {
    private static final String LSEP = System.lineSeparator();
    public static final String J_PINPOINT = "jPinpoint";

    public static final String JPINPOINT_JAVA_RULES = "jpinpoint-java-rules";

    public static final String JPINPOINT_KOTLIN_RULES = "jpinpoint-kotlin-rules";

    private enum Language {
        JAVA("Java", "java"), KOTLIN("Kotlin", "kotlin");
        private final String name;
        private final String dir;

        Language(String name, String dir) {
            this.name = name;
            this.dir = dir;
        }

        public String getName() {
            return name;
        }
        public String getDir() {
            return dir;
        }
    }

    // parameters likely to have to change for a different company
    private static final String COMPANY_SPECIFIC = J_PINPOINT;
    private static final Map<Language, String> RESULT_COMPANY_RULES_NAMES;
    private static final Map<Language, String> RESULT_ALL_RULES_NAMES;

    static {
        Map<Language, String> map = new EnumMap<>(Language.class);
        map.put(Language.JAVA, JPINPOINT_JAVA_RULES);
        map.put(Language.KOTLIN, JPINPOINT_KOTLIN_RULES);
        RESULT_COMPANY_RULES_NAMES = Collections.unmodifiableMap(map);
        // same for now, can also be different?
        RESULT_ALL_RULES_NAMES = RESULT_COMPANY_RULES_NAMES;
    }

    private static final String PATH_TO_CAT_RULES = "src/main/resources/category/%s/";
    private static final String COMPANY_DOC_ROOT = "https://github.com/jborgers/PMD-jPinpoint-rules/tree/pmd7/docs";
    private static final boolean IS_ADD_TAG_TO_DESCRIPTION_AND_DOC = true;

    // "nextgen" source files (e.g. category/kotlin/commonnextgen.xml) hold rewrites of existing rules that require
    // a newer PMD version (e.g. new Kotlin type-resolution XPath functions from PMD 7.28.0). They are excluded from
    // the regular merged ruleset (so that one keeps working on older PMD versions), and instead published as a
    // separate, self-contained "-nextgen" ruleset: it holds the nextgen rules plus all rules of the regular ruleset
    // inlined, except the ones the nextgen rules replace.
    private static final String NEXTGEN_MARKER = "nextgen";
    private static final String NEXTGEN_OUTPUT_SUFFIX = "-nextgen";
    private static final String NEXTGEN_RULE_SET_LINE_TEMPLATE = "<ruleset name=\"%s\" %n" +
            "         xmlns=\"http://pmd.sourceforge.net/ruleset/2.0.0\" %n"  +
            "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" %n" +
            "         xsi:schemaLocation=\"http://pmd.sourceforge.net/ruleset/2.0.0 http://pmd.sourceforge.net/ruleset_2_0_0.xsd\"> ";
    private static final String NEXTGEN_DESC_LINE_TEMPLATE = "<description>%n" +
            "    jPinpoint \"nextgen\" overlay for %s. Replaces select rules with versions that use newer PMD%n" +
            "    language-module features (see each rule's description for its minimum PMD version). Requires a%n" +
            "    PMD version compatible with those features.%n" +
            "</description>";

    // constants unlikely to have to change
    private static final String MERGED_RULESETS_DIR = "rulesets/%s";
    private static final String RESULT_START_LINE = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>";
    private static final String RESULT_END_LINE = "</ruleset>";
    private static final String DESCRIPTION_END_TAG = "</description>";
    private static final String TAGGED_DESCRIPTION_END = String.format("(%s)%s", "jpinpoint-rules", DESCRIPTION_END_TAG);
    private static final String RESULT_RULE_SET_LINE_TEMPLATE = "<ruleset name=\"%s\" %n" +
            "         xmlns=\"http://pmd.sourceforge.net/ruleset/2.0.0\" %n"  +
            "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" %n" +
            "         xsi:schemaLocation=\"http://pmd.sourceforge.net/ruleset/2.0.0 http://pmd.sourceforge.net/ruleset_2_0_0.xsd\"> ";
    private static final String MERGED_WITH_TEMPLATE = "merged with the %s ";
    private static final String RESULT_DESC_LINE_TEMPLATE = "<description>%n         %s rules %sfor responsible %s coding, sponsored by Rabobank. Uses PMD-7.%n</description>";
    private static final String BEGIN_INCLUDED_FILE_COMMENT_TEMPLATE = "<!-- BEGIN Included file '%s' -->";
    private static final String END_INCLUDED_FILE_COMMENT_TEMPLATE = "<!-- END Included file '%s' -->";
    private static final String DESCRIPTION_END_TAG_PATTERN = DESCRIPTION_END_TAG.replace('<','.').replace('>', '.');
    private static final Pattern TAGGED_DESCRIPTION_END_TAG_PATTERN = Pattern.compile("\\(.*\\)\\s*" + DESCRIPTION_END_TAG_PATTERN);

    public static void main(String[] args) {

        Language language = getLanguageFromInput(args);

        // Find our project base working directory (differs when running from jar or using your IDE to run this main)
        File repositoryBaseDir = getRepositoryBaseDir();

        // validity check: also another RulesetMerger code base with different constant values exists
        if (COMPANY_SPECIFIC.equals(J_PINPOINT) &&
                (RESULT_COMPANY_RULES_NAMES.get(Language.JAVA).equals(JPINPOINT_JAVA_RULES) && RESULT_ALL_RULES_NAMES.get(Language.JAVA).equals(JPINPOINT_JAVA_RULES)) ||
                (RESULT_COMPANY_RULES_NAMES.get(Language.KOTLIN).equals(JPINPOINT_KOTLIN_RULES) && RESULT_ALL_RULES_NAMES.get(Language.KOTLIN).equals(JPINPOINT_KOTLIN_RULES))
        ) {
            // valid, merge only in jpinpoint-rules.xml or jpinpoint-kotlin-rules.xml
        }
        else if (!COMPANY_SPECIFIC.equals(J_PINPOINT) && !RESULT_COMPANY_RULES_NAMES.get(language).equals(RESULT_ALL_RULES_NAMES.get(language))) {
            //valid, merge into company-rules.xml and company-jpinpoint-rules.xml
        }
        else {
            System.out.println(String.format("ERROR: invalid combination of COMPANY_SPECIFIC=%s, RESULT_COMPANY_RULES_NAME=%s RESULT_ALL_RULES_NAME=%s", COMPANY_SPECIFIC, RESULT_COMPANY_RULES_NAMES, RESULT_ALL_RULES_NAMES));
            System.exit(1);
        }

        if (COMPANY_SPECIFIC.equals(J_PINPOINT)) {
            //merge once for one file: jpinpoint-rules.xml or jpinpoint-kotlin-rules.xml
            mergeRuleFiles(repositoryBaseDir, null, null, RESULT_ALL_RULES_NAMES.get(language), language);
        }
        else {
            File optionalExtRulesFile;
            String mergeWithRepoName;
            if (args.length >= 4) {
                mergeWithRepoName = args[1];
                String repoRelativeRulesDir = args[2];
                String repoRulesFilename = args[3];
                optionalExtRulesFile = new MergeWithExternalHelper(mergeWithRepoName, repoRelativeRulesDir, repoRulesFilename, repositoryBaseDir).lookupRulesFileMustBeThere();
            } else { // default
                mergeWithRepoName = "PMD-jPinpoint-rules";
                MergeWithExternalHelper helper = new MergeWithExternalHelper(mergeWithRepoName, "rulesets/" + language.getDir(), RESULT_ALL_RULES_NAMES.get(language), repositoryBaseDir);
                optionalExtRulesFile = helper.lookupRulesFileMayBeThere(); // may be null
            }
            //merge company specific into company-rules.xml
            mergeRuleFiles(repositoryBaseDir, null, mergeWithRepoName, RESULT_COMPANY_RULES_NAMES.get(language), language);

            if (optionalExtRulesFile != null) {
                // merge all into company-jpinpoint-rules.xml
                mergeRuleFiles(repositoryBaseDir, optionalExtRulesFile, mergeWithRepoName, RESULT_ALL_RULES_NAMES.get(language), language);
            }
        }
    }

    private static Language getLanguageFromInput(String[] args) {
        if (args.length < 1) {
            System.out.println("ERROR: specify 'java' or 'kotlin' as first argument");
            System.exit(1);
        }
        String languageArg = args[0];
        Language language = Language.JAVA;
        try {
            language = Language.valueOf(languageArg.toUpperCase());
        } catch (IllegalArgumentException e) {
            System.out.printf("ERROR: specify 'java' or 'kotlin' as first argument, now: '%s'%n", languageArg);
            System.exit(1);
        }
        return language;
    }

    private static void mergeRuleFiles(File repositoryBaseDir, File optionalExtRulesFile, String mergeWithRepoName, String resultRulesName, Language language) {
        // Get rule files
        File ourProjectRulesDir = new File(repositoryBaseDir, String.format(PATH_TO_CAT_RULES, language.getDir()));
        String[] allRulesFiles = ourProjectRulesDir.list((dir, name) -> name.endsWith(".xml"));
        File outputDir = new File(repositoryBaseDir, String.format(MERGED_RULESETS_DIR, language.getDir()));
        File resultFile = new File(outputDir, resultRulesName + ".xml");
        System.out.println("INFO: start on '" + resultFile.getName() + "'");
        checkIfValid(ourProjectRulesDir, allRulesFiles, outputDir, resultFile);

        // "nextgen" files are excluded from the regular merge, they get their own overlay ruleset (see below)
        String[] ourRulesFiles = Arrays.stream(allRulesFiles)
                .filter(name -> !isNextgenFileName(name))
                .toArray(String[]::new);
        String[] nextgenRulesFiles = Arrays.stream(allRulesFiles)
                .filter(RulesetMerger::isNextgenFileName)
                .toArray(String[]::new);

        // this should not occur anymore?
        if ((optionalExtRulesFile != null) && (optionalExtRulesFile.equals(resultFile))) {
            System.out.println(String.format("INFO: skipping processing '%s' to prevent we get double entries in our output!", optionalExtRulesFile.getName()));
            optionalExtRulesFile = null;
            mergeWithRepoName = null;
        }
        Arrays.sort(ourRulesFiles);
        try {
            List<String> headerLines = new ArrayList<>();
            headerLines.add(RESULT_START_LINE);
            headerLines.add(String.format(RESULT_RULE_SET_LINE_TEMPLATE, resultRulesName));
            String mergeWithText = mergeWithRepoName == null ? "" : String.format(MERGED_WITH_TEMPLATE, mergeWithRepoName);
            String resultDescription = String.format(RESULT_DESC_LINE_TEMPLATE, COMPANY_SPECIFIC, mergeWithText, language.getName());
            headerLines.add("");
            headerLines.add(resultDescription);
            headerLines.add("");
            headerLines.add("<!-- IMPORTANT NOTICE: The content of this file is generated. Do not edit this file directly since changes may be lost when this file is regenerated! -->");
            headerLines.add("");

            List<String> mergedFileLines = new ArrayList<>();
            if (optionalExtRulesFile != null) {
                mergeFileIntoLines(optionalExtRulesFile, mergedFileLines);
            }
            for (String eachFileName: ourRulesFiles) {
                mergeFileIntoLines(new File(ourProjectRulesDir, eachFileName), mergedFileLines);
            }
            if (IS_ADD_TAG_TO_DESCRIPTION_AND_DOC) {
                mergedFileLines = addTagToDescriptionAndDoc(mergedFileLines, TAGGED_DESCRIPTION_END);
            }
            mergedFileLines.add(RESULT_END_LINE);

            List<String> allLines = new ArrayList<>(headerLines);
            allLines.addAll(mergedFileLines);
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(resultFile.toPath()))) {
                IOUtils.writeLines(allLines, LSEP, out, Charset.defaultCharset());
            } // closing flushes
            System.out.println(String.format("INFO: merged files into '%s'.", resultFile.getPath()));
        }
        catch(IOException e) {
            System.out.println(String.format("Error while trying to merge rules into '%s'.", resultFile.getPath()));
            System.out.println(e);
        }

        if (nextgenRulesFiles.length > 0) {
            Arrays.sort(nextgenRulesFiles);
            mergeNextgenOverlay(ourProjectRulesDir, ourRulesFiles, nextgenRulesFiles, optionalExtRulesFile, outputDir, resultFile.getName(), resultRulesName);
        }
    }

    private static boolean isNextgenFileName(String fileName) {
        return fileName.toLowerCase(Locale.ROOT).contains(NEXTGEN_MARKER);
    }

    /**
     * Builds the "-nextgen" overlay ruleset. It used to reference the regular merged ruleset via
     * {@code <rule ref="jpinpoint-kotlin-rules.xml"><exclude .../></rule>} (a same-directory relative file
     * reference), which PMD's CLI/Maven integration resolves fine, but the IntelliJ PMD plugin fails to resolve
     * that bare-filename ref when the nextgen file is loaded directly from disk (confirmed by user testing).
     * To make the file fully self-contained (and so robust against any ruleset loader's ref-resolution
     * quirks), all of the base ruleset's rules are inlined here directly (minus the ones redefined by the
     * nextgen source file(s)), instead of being referenced.
     */
    private static void mergeNextgenOverlay(File ourProjectRulesDir, String[] ourRulesFiles, String[] nextgenRulesFiles, File optionalExtRulesFile,
                                             File outputDir, String baseResultFileName, String resultRulesName) {
        String nextgenResultRulesName = resultRulesName + NEXTGEN_OUTPUT_SUFFIX;
        File nextgenResultFile = new File(outputDir, nextgenResultRulesName + ".xml");
        System.out.println("INFO: start on '" + nextgenResultFile.getName() + "'");
        try {
            List<String> nextgenFileLines = new ArrayList<>();
            List<String> overriddenRuleNames = new ArrayList<>();
            for (String eachFileName : nextgenRulesFiles) {
                File nextgenFile = new File(ourProjectRulesDir, eachFileName);
                overriddenRuleNames.addAll(extractRuleNames(nextgenFile));
                mergeFileIntoLines(nextgenFile, nextgenFileLines);
            }

            List<String> headerLines = new ArrayList<>();
            headerLines.add(RESULT_START_LINE);
            headerLines.add(String.format(NEXTGEN_RULE_SET_LINE_TEMPLATE, nextgenResultRulesName));
            headerLines.add("");
            headerLines.add(String.format(NEXTGEN_DESC_LINE_TEMPLATE, baseResultFileName));
            headerLines.add("");
            headerLines.add("<!-- IMPORTANT NOTICE: The content of this file is generated. Do not edit this file directly since changes may be lost when this file is regenerated! -->");
            headerLines.add("");

            List<String> baseRulesLines = new ArrayList<>();
            // same as the regular ruleset: the external (company) rules first, then ours
            if (optionalExtRulesFile != null) {
                mergeFileIntoLinesExcluding(optionalExtRulesFile, baseRulesLines, overriddenRuleNames);
            }
            for (String eachFileName : ourRulesFiles) {
                mergeFileIntoLinesExcluding(new File(ourProjectRulesDir, eachFileName), baseRulesLines, overriddenRuleNames);
            }

            if (IS_ADD_TAG_TO_DESCRIPTION_AND_DOC) {
                nextgenFileLines = addTagToDescriptionAndDoc(nextgenFileLines, TAGGED_DESCRIPTION_END);
                baseRulesLines = addTagToDescriptionAndDoc(baseRulesLines, TAGGED_DESCRIPTION_END);
            }

            List<String> allLines = new ArrayList<>(headerLines);
            allLines.addAll(nextgenFileLines);
            allLines.addAll(baseRulesLines);
            allLines.add(RESULT_END_LINE);
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(nextgenResultFile.toPath()))) {
                IOUtils.writeLines(allLines, LSEP, out, Charset.defaultCharset());
            }
            System.out.printf("INFO: merged nextgen overlay into '%s'.%n", nextgenResultFile.getPath());
        }
        catch (IOException e) {
            System.out.printf("Error while trying to merge nextgen overlay into '%s'.%n", nextgenResultFile.getPath());
            System.out.println(e);
        }
    }

    private static List<String> extractRuleNames(File file) throws IOException {
        try (InputStream is = Files.newInputStream(file.toPath())) {
            List<String> fileLines = IOUtils.readLines(is, Charset.defaultCharset());
            List<List<String>> ruleLinesList = parseSortIntoRuleLinesList(fileLines);
            List<String> ruleNames = new ArrayList<>();
            for (List<String> ruleLines : ruleLinesList) {
                String firstLine = ruleLines.get(0);
                ruleNames.add(StringUtils.substringBetween(firstLine, "\""));
            }
            return ruleNames;
        }
    }

    private static void mergeFileIntoLines(File file, List<String> mergedFileLines) throws IOException {
        mergeFileIntoLinesExcluding(file, mergedFileLines, Collections.emptyList());
    }

    /**
     * Merges the rule blocks of the file into the lines, but skips rule blocks whose name is in
     * {@code excludedRuleNames} (used by the nextgen overlay to omit rules it redefines, since those are
     * already inlined separately from the nextgen source file(s)).
     */
    private static void mergeFileIntoLinesExcluding(File file, List<String> mergedFileLines, List<String> excludedRuleNames) throws IOException {
        try (InputStream is1 = Files.newInputStream(file.toPath())) { //NOPMD //NOSONAR - suppressed BufferFilesNewStream - IOUtils.readLines already buffers
            System.out.printf("INFO: processing '%s'", file.getName());
            if (!excludedRuleNames.isEmpty()) {
                System.out.printf(" (excluding %d nextgen-overridden rule(s))", excludedRuleNames.size());
            }
            List<String> file1Lines = IOUtils.readLines(is1, Charset.defaultCharset()); // uses a BufferedReader

            List<List<String>> ruleLinesList1 = parseSortIntoRuleLinesList(file1Lines);
            mergedFileLines.add(String.format(BEGIN_INCLUDED_FILE_COMMENT_TEMPLATE, file.getName()));
            int includedCount = 0;
            for (List<String> ruleLines : ruleLinesList1) {
                String ruleName = StringUtils.substringBetween(ruleLines.get(0), "\"");
                if (excludedRuleNames.contains(ruleName)) {
                    continue;
                }
                mergedFileLines.addAll(ruleLines);
                mergedFileLines.add("");
                includedCount++;
            }
            mergedFileLines.add(String.format(END_INCLUDED_FILE_COMMENT_TEMPLATE, file.getName()));
            System.out.println(" - merged " + includedCount + " rules");
        }
    }

    private static void checkIfValid(File ourProjectRulesDir, String[] ourRulesFiles, File outputDir, File resultFile) {
        if (!ourProjectRulesDir.exists() || !ourProjectRulesDir.isDirectory()) {
            System.out.println(String.format("ERROR: expected the rules to be present in '%s'", ourProjectRulesDir.getAbsolutePath()));
            System.exit(1);
        }
        if (ourRulesFiles.length == 0) {
            System.out.println(String.format("ERROR: no rules files (*.xml) found in '%s'", ourProjectRulesDir.getAbsolutePath()));
            System.exit(1);
        }
        if (!outputDir.exists() || !outputDir.isDirectory()) {
            System.out.println(String.format("ERROR: expected the output directory ('%s') for storing merged results to be exist", outputDir.getAbsolutePath()));
            System.exit(1);
        }
        if (resultFile.exists()) {
            if (resultFile.canWrite()) {
                System.out.println(String.format("INFO: merging will overwrite the existing rules file at '%s'", resultFile.getAbsolutePath()));
            } else {
                System.out.println(String.format("ERROR: expected the output file ('%s') for storing merged results to be writable", resultFile.getAbsolutePath()));
                System.exit(1);
            }
        }
    }

    private static File getRepositoryBaseDir() {
        File currentWorkingDir = new File(".").getAbsoluteFile().getParentFile();
        assert(currentWorkingDir != null);
        File repositoryBaseDirCandidate = currentWorkingDir;
        while ((repositoryBaseDirCandidate != null) && !(new File(repositoryBaseDirCandidate, "README.md").exists())) {
            repositoryBaseDirCandidate = repositoryBaseDirCandidate.getParentFile();
        }
        if (repositoryBaseDirCandidate == null) {
            System.out.println(String.format("WARNING: expected current working directory ('%s') to contain the base of this project", currentWorkingDir.getAbsolutePath()));
            // don't return null!!!
            repositoryBaseDirCandidate = currentWorkingDir;
        }
        return repositoryBaseDirCandidate;
    }

    /**
     * Tag rule descriptions with some clear reference such that it will look like the following:
     * <pre>
     *     - rule ...
     *       - ...
     *       - description
     *           ...
     *           (jpinpoint-rules)
     * </pre>
     * @param mergedFileLines to cleanup
     * @param taggedDescriptionEndTag
     * @return cleanedup lines
     */
    private static List<String> addTagToDescriptionAndDoc(List<String> mergedFileLines, String taggedDescriptionEndTag) {

        List<String> fileLinesWithReplaced = new ArrayList<>(mergedFileLines.size());
        String previousNonBlankLine = "";
        // the tag to add, like (jpinpoint-rules) or a company tag, without the description end tag
        Pattern tagEndedLinePattern = Pattern.compile(".*" + Pattern.quote(taggedDescriptionEndTag.replace(DESCRIPTION_END_TAG, "")) + "\\s*");
        for(String line : mergedFileLines) {
            Matcher matcher = TAGGED_DESCRIPTION_END_TAG_PATTERN.matcher(line);
            // a tag at the end of the line before the end tag (on its own line or after text) also counts as already tagged
            boolean alreadyTagged = matcher.find() || (line.trim().equals(DESCRIPTION_END_TAG) && tagEndedLinePattern.matcher(previousNonBlankLine).matches());
            if (!alreadyTagged) {
                // not yet tag so add our tag
                line = line.replace(DESCRIPTION_END_TAG, taggedDescriptionEndTag);
            }
            if (!line.isBlank()) {
                previousNonBlankLine = line;
            }
            // TODO replace externalInfoUrl="..."
            line = line.replace("${doc_root}", COMPANY_DOC_ROOT);
            fileLinesWithReplaced.add(line);
        }
        return fileLinesWithReplaced;
    }

    private static List<List<String>> parseSortIntoRuleLinesList(List<String> fileLines) {
        Map<String, List<String>> nameToLines = new TreeMap<>();
        boolean ruleStarted = false;
        boolean pmd7Rule = true; // assumption until proven otherwise
        List<String> currentRuleLines = new ArrayList<>();
        String currentRuleName = "<none>";
        for(String line : fileLines) {
            if (line.contains("<rule name")) {
                currentRuleLines = new ArrayList<>();
                currentRuleLines.add(line);
                currentRuleName = StringUtils.substringBetween(line, "\"");
                ruleStarted = true;
            }
            else if (line.contains("</rule>")) {
                if (pmd7Rule) {
                    currentRuleLines.add(line);
                    nameToLines.put(currentRuleName, currentRuleLines);
                }
                else {
                    pmd7Rule = true;
                }
                ruleStarted = false;
            }
            else if (ruleStarted) {
                currentRuleLines.add(line);
                if (line.contains("<property name=\"version\" value=\"2.0\"/>")) { // in pmd7 this is removed, default=3.0
                    pmd7Rule = false;
                }
            }
        }
        return new ArrayList<>(nameToLines.values());
    }

    private static class MergeWithExternalHelper {
        private final String mergeWithRepoName;
        private final String repoRelativeRulesDir;
        private final String repoRulesFilename;
        private final File repoBaseDir;

        public MergeWithExternalHelper(String mergeWithRepoName, String repoRelativeRulesDir, String repoRulesFilename, File repoBaseDir) {
            this.mergeWithRepoName = mergeWithRepoName;
            this.repoRelativeRulesDir = repoRelativeRulesDir;
            this.repoRulesFilename = repoRulesFilename;
            this.repoBaseDir = repoBaseDir;
        }

        /**
         * Returns the rules file based on the fields, error message and exit if not available
         * @return the rules file based on the fields, error message and exit if not available
         */
        public File lookupRulesFileMustBeThere() {
            // Check if the other project we use for merging the rules is present, must be there to continue
            System.out.println("INFO: arguments (3) are specified. Looking for: ");
            System.out.println(String.format("\t repository directory name:           %s", mergeWithRepoName)); // PMD-jPinpoint-rules
            System.out.println(String.format("\t repository relative rules directory: %s", repoRelativeRulesDir)); // rulesets/java
            System.out.println(String.format("\t repository rules file name:          %s", repoRulesFilename)); // jpinpoint-rules.xml

            File projectDir = repoBaseDir.getParentFile();
            File githubProjectDir = new File(projectDir, mergeWithRepoName);
            if (!githubProjectDir.exists() || !githubProjectDir.isDirectory()) {
                System.out.println(String.format("ERROR: expected the external rules project to be available at '%s'", githubProjectDir.getAbsolutePath()));
                System.exit(1);
            }
            File githubProjectRulesDir = new File(githubProjectDir, repoRelativeRulesDir);
            if (!githubProjectRulesDir.exists() || !githubProjectRulesDir.isDirectory()) {
                System.out.println(String.format("ERROR: expected the external rules project to have the following directory structure present '%s'", githubProjectRulesDir.getAbsolutePath()));
                System.exit(1);
            }
            File rulesFile = new File(githubProjectRulesDir, repoRulesFilename);
            if (!rulesFile.exists()) {
                System.out.println(String.format("ERROR: Cannot find rules file '%s'", rulesFile.getAbsolutePath()));
                System.exit(1);
            }
            return rulesFile;
        }

        /**
         * Lookup the rules file based on the fields.
         * @return the rules file based on the fields, null if not available
         */
        public File lookupRulesFileMayBeThere() {
            // Check if the other project we use for merging the rules is present, if not: return null

            File projectDir = repoBaseDir.getParentFile();
            File githubProjectDir = new File(projectDir, mergeWithRepoName);
            if (!githubProjectDir.exists() || !githubProjectDir.isDirectory()) {
                //unavailable
            }
            else {
                File githubProjectRulesDir = new File(githubProjectDir, repoRelativeRulesDir);
                if (!githubProjectRulesDir.exists() || !githubProjectRulesDir.isDirectory()) {
                    // unavailable
                } else {
                    File rulesFile = new File(githubProjectRulesDir, repoRulesFilename);
                    if (!rulesFile.exists()) {
                        //unavailable
                    } else {
                        //available
                        System.out.println(String.format("INFO: Found external rules for merging: %s/%s/%s", mergeWithRepoName, repoRelativeRulesDir, repoRulesFilename)); // jpinpoint-rules.xml
                        return rulesFile;
                    }
                }
            }
            return null;
        }
    }
}
