package mpvcensor;

import mpvcensor.db.DBSchema;
import mpvcensor.db.SQLCompiler;
import mpvcensor.db.SQLConnection;
import mpvcensor.db.Table;
import mpvcensor.fol.*;
import mpvcensor.parser.ParserException;
import mpvcensor.policy.EpistemicDependency;
import mpvcensor.policy.OntologyConjunctiveQuery;
import mpvcensor.util.OntologyUtils;
import org.semanticweb.owlapi.model.*;

import java.io.IOException;
import java.net.URISyntaxException;
import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;

import static mpvcensor.QueryChecker.loadEDPolicyFromJson;
import static mpvcensor.policy.EpistemicDependency.IND_AUX_PRED_NAME;
import static mpvcensor.util.OntologyUtils.loadOntology;

public class MPVCensor {
    Configuration configuration;
    String queryFilePath;
    static OWLOntology tbox;
    static Set<EpistemicDependency> policy;
    private static String ONTOLOGY_IRI;
    private static final String SEP = "\u001F";
    private static TreeWitnessClient treeWitnessClient;
    static boolean allowDataProperties;
    static boolean optimize;
    private static String db_suffix = "_clone";

    public MPVCensor(Configuration config, boolean allowDataProperties,boolean optimize) throws OWLOntologyCreationException, ParserException, Term.TermTypeException, IOException {
        this.configuration = config;
        this.queryFilePath = config.prependInputPath(config.queryFilename);
        ONTOLOGY_IRI = config.ontologyIRI;
        MPVCensor.allowDataProperties = allowDataProperties;
        MPVCensor.optimize = optimize;

        // Load the policy from the JSON file
        policy = loadEDPolicyFromJson(config.prependInputPath(config.policyFilename),
                config.prependInputPath(config.ontologyFilename));
        // Load the OWL ontology
        tbox = loadOntology(config.prependInputPath(config.ontologyFilename));
        OntologyUtils.prepareTBox(tbox, MPVCensor.allowDataProperties);
        treeWitnessClient = new TreeWitnessClient(tbox);

        // Type of Policy
        if (isLinearPolicy(policy)) {
            Logger.info("LINEAR POLICY OF SIZE: " +  policy.size());
        }
        else {
            Logger.info("GENERAL POLICY OF SIZE: " + policy.size());
        }
    }

    // Check the policy
    private boolean isLinearPolicy(Set<EpistemicDependency> policy) {
        for (EpistemicDependency ed : policy){
            if(!ed.isLinear()) return false;
        }
        return true;
    }

    private boolean isDenial(Set<EpistemicDependency> policy) {
        for (EpistemicDependency ed : policy){
            if(!ed.isDenial()) return false;
        }
        return true;
    }

    private static String formatMinutesSeconds(double secs) {
        return String.format(Locale.ROOT, "%.3f sec", secs);
    }

    public static void ensureIndexes(Connection conn, DBSchema schema) {
        for (Table t : schema.getTables()) {
            List<String> attrs = t.getAttributes();
            for (int i = 0; i < attrs.size(); i++) {
                String col = attrs.get(i);
                String idxName = "idx_" + t.getTableName() + "_" + col;
                try (Statement s = conn.createStatement()) {
                    s.executeUpdate("ALTER TABLE " + t.getTableName() +
                            " ADD INDEX " + idxName + " (" + col + ")");
                } catch (SQLException ignored) {}
            }
        }
    }

    /**
     * Extracts all atomic predicates from a formula by recursively
     * flattening conjunctions and removing existential quantifiers.
     */
    public static Set<Atom> flattenAtoms(Formula f) {
        Set<Atom> atoms = new HashSet<>();
        if (f instanceof Atom) {
            // If the formula is a single atom, add it directly to the set
            atoms.add((Atom) f);
        } else if (f instanceof Conjunction) {
            // If the formula is a conjunction, recursively flatten each subformula
            for (Formula sub : ((Conjunction) f).getFormulas()) {
                atoms.addAll(flattenAtoms(sub));
            }
        } else if (f instanceof Exist) {
            // If the formula is an existential quantifier, ignore the quantifier
            // and recursively flatten the inner formula (remove existential)
            Exist e = (Exist) f;
            atoms.addAll(flattenAtoms(e.getContent()));
        }
        return atoms;
    }

    private static String buildJoinCondition(String leftAlias, String rightAlias, List<String> joinVars) {
        return joinVars.stream()
                .map(v -> leftAlias + "." + v + " = " + rightAlias + "." + v)
                .collect(Collectors.joining(" AND "));
    }

    /**
     * Normalizes a head formula by splitting disjunctions into separate
     * head variants, preserving existential quantifiers when present.
     */
    private static List<Formula> splitHead(Formula newHead) {
        List<Formula> headVariants = new ArrayList<>();

        if (newHead instanceof Exist) {
            Exist exist = (Exist) newHead;
            Formula inner = exist.getContent();

            if (inner instanceof Disjunction) {
                Disjunction disj = (Disjunction) inner;

                Collection<Variable> existVarsColl = exist.getQuantifiedVariables();
                ArrayList<Variable> existVarsList = new ArrayList<>(existVarsColl);

                for (Formula f : disj.getFormulas()) {
                    headVariants.add(new Exist(f, existVarsList));
                }
            } else {
                headVariants.add(newHead);
            }
        } else if (newHead instanceof Disjunction) {
            Disjunction disj = (Disjunction) newHead;
            headVariants.addAll(disj.getFormulas());
        } else {
            headVariants.add(newHead);
        }
        return headVariants;
    }

    /**
     * Recursively explodes predicate atoms in a formula by expanding variable
     * occurrences, while preserving the logical structure of the formula.
     *
     * <p>Ground atoms are left unchanged. Comparison atoms are left unchanged as well.
     * Conjunctions are recursively processed,and existential quantifiers are preserved
     * and re-applied to the transformed inner formula.</p>
     */
    private static Formula explodeFormulaAtoms(Formula formula,
                                               Set<String> variablesAlphabet,
                                               Set<String> reservedNames) {
        if(formula instanceof ComparisonAtom){
            return formula;
        }
        if (formula instanceof PredicateAtom) {
            PredicateAtom atom = (PredicateAtom) formula;

            boolean hasConstants = atom.getTerms().stream().anyMatch(t -> t instanceof ObjectConstant);

            // Ground atom -> no explode
            if (hasConstants || atom.getVariablesNames().isEmpty()) {
                return atom;
            }
            return atom.explode(variablesAlphabet, reservedNames, true);
        }

        if (formula instanceof Conjunction) {
            Conjunction conj = (Conjunction) formula;
            Conjunction newConj = new Conjunction();

            for (Formula f : conj.getFormulas()) {
                Formula exploded = explodeFormulaAtoms(f, variablesAlphabet, reservedNames);

                if (exploded instanceof Conjunction) {
                    Conjunction c2 = (Conjunction) exploded;
                    newConj.addAll(c2.getFormulas());
                } else {
                    newConj.add(exploded);
                }
            }
            return newConj;
        }

        if (formula instanceof Exist) {
            Exist exist = (Exist) formula;
            // Explode the internal formula
            Formula inner = explodeFormulaAtoms(
                    exist.getContent(),
                    variablesAlphabet,
                    reservedNames
            );
            // Keep the existential variable
            return new Exist(inner, exist.getQuantifiedVariables());
        }

        throw new IllegalArgumentException("Unsupported formula type: " + formula.getClass());
    }

    // Extracts all predicate atoms from a formula, ignoring structure and quantifiers
    private static Set<PredicateAtom> extractPredicateAtoms(Formula f) {
        Set<PredicateAtom> res = new HashSet<>();

        if (f instanceof PredicateAtom) {
            res.add((PredicateAtom) f);
        }
        else if (f instanceof Conjunction) {
            for (Formula sub : ((Conjunction) f).getFormulas()) {
                res.addAll(extractPredicateAtoms(sub));
            }
        }
        else if (f instanceof Disjunction) {
            for (Formula sub : ((Disjunction) f).getFormulas()) {
                res.addAll(extractPredicateAtoms(sub));
            }
        }
        else if (f instanceof Exist) {
            res.addAll(extractPredicateAtoms(((Exist) f).getContent()));
        }
        return res;
    }

    public static Connection computeMPVCensor(Configuration config) throws Exception {
        // cardinality checkpoint: original Abox
        Connection ogConn = new SQLConnection(config).getConnection();
        long originalABoxSize = AMPVCensor.countTotalAssertions(ogConn, config.dbName);

        long startTotalTime = System.nanoTime();

        // cloneDatabase()
        long startClone = System.nanoTime();
        Connection connCopy = AMPVCensor.cloneDatabase(config);
        long endClone = System.nanoTime();
        double secsClone = (endClone - startClone) / 1e9;
        System.out.println("cloneDatabase() took " + formatMinutesSeconds(secsClone));

        // loadSchemaFromConnection
        long startLoad = System.nanoTime();
        DBSchema dbSchema = DBSchema.loadSchemaFromConnection(connCopy);
        long endLoad = System.nanoTime();
        double secsLoad = (endLoad - startLoad) / 1e9;
        System.out.println("loadSchemaFromConnection() took " + formatMinutesSeconds(secsLoad));

        // ensureIndexes
        long startIndexes = System.nanoTime();
        ensureIndexes(connCopy, dbSchema);
        long endIndexes = System.nanoTime();
        double secsIndexes = (endIndexes - startIndexes) / 1e9;
        System.out.println("ensureIndexes() took " + formatMinutesSeconds(secsIndexes));

        // expandABoxWithTBox
        long startExpand = System.nanoTime();
        AMPVCensor.expandABoxWithTBox(connCopy, tbox, dbSchema, false);
        long endExpand = System.nanoTime();
        double secsExpand = (endExpand - startExpand) / 1e9;
        System.out.println("expandABoxWithTBox() took " + formatMinutesSeconds(secsExpand));

        // cardinality checkpoint: Abox closure
        long closureABoxSize = AMPVCensor.countTotalAssertions(connCopy, config.dbName + db_suffix);

        // expandPolicy
        long startExpandPolicy = System.nanoTime();
        ArrayList<EpistemicDependency> expandedED = expandPolicy(policy, tbox);
        long endExpandPolicy = System.nanoTime();
        double secsExpandPolicy = (endExpandPolicy - startExpandPolicy) / 1e9;
        System.out.println("expandPolicy() took " + formatMinutesSeconds(secsExpandPolicy));

        SQLCompiler sqlCompiler = new SQLCompiler(dbSchema);
        boolean changed;
        int iteration = 0;

        // Map each head predicate to the EDs that contain it
        Map<String, Set<EpistemicDependency>> headToEDs = new HashMap<>();

        // EDs to be checked for violations
        Set<EpistemicDependency> activeEDs = new HashSet<>(expandedED);
        /*for (EpistemicDependency expanded : activeEDs) {
            System.out.println("\"body\": \"" + expanded.getBody() + "\"");
            System.out.println("\"head\": \"" + expanded.getHead() + "\"\n");
        }*/

        Map<EpistemicDependency, String> bodyWorkMap = new HashMap<>();
        Map<EpistemicDependency, String> bodyBaseMap = new HashMap<>();
        int edIndex = 0; // index for building the body_temp table
        Map<Formula, String> headSQLCache = new HashMap<>(); // Map each head expansion to its SQL version

        Map<EpistemicDependency, List<Formula>> headVariantsCache = new HashMap<>();

        long start5 =  System.nanoTime();
        for (EpistemicDependency ed : activeEDs) {
            Formula newHead = expandHead(ed, tbox);  // Once for each ED
            //Logger.info("New head: " + newHead);
            List<Formula> headVariants = splitHead(newHead);
            //Logger.info(headVariants);
            headVariantsCache.put(ed, headVariants);

            for (Formula variant : headVariants) {
                Set<PredicateAtom> atoms = extractPredicateAtoms(variant);

                for (PredicateAtom atom : atoms) {
                    String pred = atom.getPredicateName().toLowerCase();
                    headToEDs
                            .computeIfAbsent(pred, k -> new HashSet<>())
                            .add(ed);
                }
            }
            // Create body temp tables (bodyBase never change)
            String bodyBaseName;
            bodyBaseName = "bodyBase_" + edIndex++;
            bodyBaseMap.put(ed, bodyBaseName);

            Formula bodyFormula = ed.getBody().toFormula();
            Set<String> reservedNames = ed.getBody().getBody().getVariablesNames();
            reservedNames.addAll(ed.getHead().getBody().getVariablesNames());
            Set<String> variablesAlphabet = new HashSet<>(reservedNames);
            Formula explodedBodyFormula = explodeFormulaAtoms(bodyFormula, variablesAlphabet, reservedNames);
            Set<Atom> explodedAtoms = flattenAtoms(explodedBodyFormula);
            Formula finalBodyFormula = new Conjunction(explodedAtoms);
            //System.out.println("BODY FORMULA: " + finalBodyFormula);
            String bodyQuery = sqlCompiler.sqlify(finalBodyFormula, new HashMap<>(), false);
            //Logger.info(bodyQuery);
            try (Statement stmt = connCopy.createStatement()) {
                // Create a temporary table for the body of that ED (before drops it if already exists)
                String dropIfExists = "DROP TABLE IF EXISTS " + bodyBaseName;
                stmt.executeUpdate(dropIfExists);
                String createView = "CREATE TEMPORARY TABLE " + bodyBaseName + " AS " + bodyQuery;

                //System.out.println("[TEMPORARY TABLE]: " + createView);
                stmt.executeUpdate(createView);

            } catch (SQLException e) {
                throw new RuntimeException("Error during the creation of temp table " + bodyBaseName + ": " + e.getMessage(), e);
            }

        }
        long end5 = System.nanoTime();
        double secs5 = (end5 - start5) / 1e9;
        System.out.println("head splitting and bodyBase creation took " + formatMinutesSeconds(secs5));

        // Set of all the violations found so far (across all iterations),
        // corresponding to the set I of Algorithm 3 of [MMR ISWC26].
        Set<Set<String>> allViolations = new HashSet<>();

        long start6 = System.nanoTime();
        do {
            changed = false;
            iteration++;
            Set<String> affectedPredicates = new HashSet<>();
            int iterationDeletedCount = 0;

            if (iteration == 1) {
                System.out.println("Initially the active EDs to check are = " + activeEDs.size());
            }

            for (EpistemicDependency ed : activeEDs) {
                String bodyBaseName = bodyBaseMap.get(ed);

                String bodyWorkName;
                if (bodyWorkMap.containsKey(ed)) {
                    bodyWorkName = bodyWorkMap.get(ed);
                } else {
                    bodyWorkName = "bodyWork_" + edIndex++;
                    bodyWorkMap.put(ed, bodyWorkName);
                }
                try (Statement stmt = connCopy.createStatement()) {
                    stmt.executeUpdate("DROP TEMPORARY TABLE IF EXISTS " + bodyWorkName);
                    stmt.executeUpdate(
                            "CREATE TEMPORARY TABLE " + bodyWorkName +
                                    " AS SELECT * FROM " + bodyBaseName
                    );
                }
            }

            //connCopy.setAutoCommit(false);
            long startFirstFor = System.nanoTime();
            // Build the temporary table for the body of each ED
            for (EpistemicDependency ed : activeEDs) {

                String bodyWorkName = bodyWorkMap.get(ed);

                for (Formula variant : headVariantsCache.get(ed)) {
                    //Logger.info("ED: " + ed + " HEAD VARIANT: " + variant);

                    Set<ComparisonAtom> variantComparisons = AMPVCensor.extractComparisonAtoms(variant);
                    Formula positiveOnlyVariant = AMPVCensor.stripComparisonAtoms(variant);
                    List<String> comparisonConditions = variantComparisons.stream()
                            .map(c -> AMPVCensor.comparisonAtomToSQLCondition(c, bodyWorkName))
                            .collect(Collectors.toList());

                    StringBuilder deleteHeadQueryFromBody;

                    if(ed.isDenial()){
                        continue;
                    } else if (variant instanceof False){
                        continue;
                    }
                    else if (positiveOnlyVariant == null){
                        // head variant made only of comparison atoms: no subquery/join needed
                        // filter only on bodyWorkName columns
                        if(comparisonConditions.isEmpty()) continue;
                        deleteHeadQueryFromBody = new StringBuilder("DELETE FROM " + bodyWorkName + " WHERE "
                                    + String.join(" AND ", comparisonConditions));
                    } else {
                        List<String> headVarsOrdered = ed.getBody().getFreeVariables().stream()
                                .filter(positiveOnlyVariant.getFreeVariables()::contains)
                                .map(Variable::getName)
                                .collect(Collectors.toList());

                        // Get the SQL query for the head variant
                        //String headQuery = sqlCompiler.sqlify(variant, new HashMap<>(), false);
                        String headQuery = headSQLCache.computeIfAbsent(positiveOnlyVariant,
                                v -> {
                                    try {
                                        return sqlCompiler.sqlify(v, new HashMap<>(), false);
                                    } catch (SQLCompiler.SQLificationException e) {
                                        throw new RuntimeException(e);
                                    }
                                });

                        // Build the DELETE query from bodyWorkName
                        if (headHasOnlyExistentialVars(ed) && !ed.isDenial()) {
                            headQuery = headQuery.replaceFirst("SELECT [^F]+FROM", "SELECT * FROM");
                            deleteHeadQueryFromBody = new StringBuilder("DELETE FROM " + bodyWorkName + " WHERE EXISTS ");
                            deleteHeadQueryFromBody.append("(");
                            deleteHeadQueryFromBody.append(headQuery).append(")");
                        } else if (ed.isDenial()) continue;
                        else {
                            deleteHeadQueryFromBody = new StringBuilder(
                                    "DELETE " + bodyWorkName +
                                            " FROM " + bodyWorkName +
                                            " JOIN (" + headQuery + ") AS myAlias ON " +
                                            buildJoinCondition(bodyWorkName, "myAlias", headVarsOrdered)
                            );
                        }

                        if(!comparisonConditions.isEmpty()){
                            deleteHeadQueryFromBody.append(" AND ").append(String.join(" AND ", comparisonConditions));
                        }
                    }
                    //System.out.println("DELETE FROM BODY_TEMP: " + deleteHeadQueryFromBody);

                    int affected;
                    try (Statement delStmt = connCopy.createStatement()) {
                        delStmt.executeUpdate(deleteHeadQueryFromBody.toString());
                    }
                }
            }
            long endFirstFor = System.nanoTime();
            double secsFirstFor = (endFirstFor - startFirstFor) / 1e9;
            System.out.println("Iteration " + iteration +
                    " - Violation identification took " +
                    formatMinutesSeconds(secsFirstFor));


            // Violations found for the first time in this iteration
            // Each set corresponds to one body assignment (violation)
            List<Set<String>> newViolations = new ArrayList<>();

            long start4 = System.nanoTime();
            for (EpistemicDependency ed : activeEDs) {
                String bodyWorkName = bodyWorkMap.get(ed);

                // All body vars
                List<String> vars = ed.getBody().getVariables().stream()
                        .map(Variable::getName)
                        .distinct()
                        .collect(Collectors.toList());

                // SQL query retrieving all violating body assignments
                String sql = "SELECT " + String.join(", ", vars) + " FROM " + bodyWorkName;
                //Logger.info(sql);

                try (Statement st = connCopy.createStatement()) {
                    try (ResultSet rs = st.executeQuery(sql)) {
                        while (rs.next()) {
                            // Body violations set
                            Set<String> violationAtoms = new HashSet<>();

                            // For each predicateAtom of the body, get the image of the violation
                            for (PredicateAtom bodyAtom : ed.getBody().getPredicateAtoms()) {
                                String pred = bodyAtom.getPredicateName().toLowerCase();

                                // First term
                                Term t1 = bodyAtom.getTerm(0);
                                String v1 = stringValue(t1, rs);

                                if (bodyAtom.getArity() == 1) {
                                    violationAtoms.add(pred + SEP + v1);
                                } else {
                                    // Second term
                                    Term t2 = bodyAtom.getTerm(1);
                                    String v2 = stringValue(t2, rs);
                                    violationAtoms.add(pred + SEP + v1 + SEP + v2);
                                }

                            }
                            //Logger.info("VIOLATION ATOMS: " + violationAtoms);

                            // Store the violation if it has not been found before
                            if (allViolations.add(violationAtoms)) {
                                newViolations.add(violationAtoms);
                            }
                        }
                    }
                }
            }

            // Set of the subset-minimal violations of this iteration.
            // The minimality is checked w.r.t. ALL the violations found so far.
            // Only new violations must be checked: old non-minimal ones remain
            // non-minimal, while old minimal ones have already been deleted.
            Set<Set<String>> minimalViolations = new HashSet<>();
            for (Set<String> viol : newViolations) {
                if (isMinimal(allViolations, viol)) {
                    minimalViolations.add(viol);
                }
            }

            // tuplesToDeleteByPred contains for each predicate (involved in a violation)
            // the violating tuples which must be deleted from the db
            Map<String, Set<List<String>>> tuplesToDeleteByPred = new HashMap<>();

            // For each minimal violation
            for (Set<String> viol : minimalViolations) {
                // Get the involved predicate
                for (String s : viol) {
                    String[] parts = s.split(SEP, -1);
                    String pred = parts[0];

                    List<String> tuple = new ArrayList<>();
                    tuple.add(parts[1]);
                    if (parts.length > 2) tuple.add(parts[2]);

                    tuplesToDeleteByPred.computeIfAbsent(pred, k -> new HashSet<>()).add(tuple);
                }

            }
            //Logger.info(tuplesToDeleteByPred);
            long end4 = System.nanoTime();
            double secs4 = (end4 - start4) / 1e9;
            System.out.println("Iteration " + iteration +
                    " - Check minimality took " +
                    formatMinutesSeconds(secs4));

            long start7 = System.nanoTime();
            for (Map.Entry<String, Set<List<String>>> entry : tuplesToDeleteByPred.entrySet()) {
                // Get the name of the database table from which violating tuples must be removed
                // (key of the map tuplesToDeleteByPred)
                String tableName = entry.getKey();
                // Get the set of tuples we must remove from db
                // (values of the Map tuplesToDeleteByPred)
                Set<List<String>> tuples = entry.getValue();
                if (tuples.isEmpty()) continue;

                Table t = dbSchema.getTableByName(tableName);
                if (t == null) continue;

                // Get the column names of the involved db table (order matters)
                List<String> cols = t.getAttributes();
                // Name of the temporary table that will store minimal violating tuples
                String minTable = tableName + "_min";

                // Create (if not exists) and reset a temporary table that will contain
                // ONLY the minimal violating tuples for the current predicate
                try (Statement st = connCopy.createStatement()) {
                    st.executeUpdate("CREATE TEMPORARY TABLE IF NOT EXISTS " + minTable + " LIKE " + tableName);
                    st.executeUpdate("TRUNCATE TABLE " + minTable);
                }

                // Build an INSERT statement for batch insertion
                // One placeholder is used for each column of the table
                String placeholders = String.join(",", Collections.nCopies(cols.size(), "?"));
                String insertSql = "INSERT INTO " + minTable + " VALUES (" + placeholders + ")";

                // Bind tuple values to the placeholder ('?') of the prepared INSERT
                // and execute the same statement in batch for all minimal violating tuples
                try (PreparedStatement ps = connCopy.prepareStatement(insertSql)) {
                    for (List<String> tuple : tuples) {
                        for (int i = 0; i < cols.size(); i++) {
                            ps.setString(i + 1, tuple.get(i));
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                // Build the join conditions between the original table and the temporary table
                List<String> joinConds = new ArrayList<>();
                for (String col : cols) {
                    joinConds.add(tableName + "." + col + " = " + minTable + "." + col);
                }

                // Delete from the original table only those tuples that appear
                // in the temporary table of minimal violations
                String deleteSql = "DELETE " + tableName + " FROM " + tableName +
                        " JOIN " + minTable + " ON " + String.join(" AND ", joinConds);
                //Logger.info(deleteSql);

                // Execute the delete operation
                int deleted;
                try (Statement st = connCopy.createStatement()) {
                    deleted = st.executeUpdate(deleteSql);
                }

                iterationDeletedCount += deleted;
                if (deleted > 0) {
                    affectedPredicates.add(tableName);
                }
            }
            long end7 = System.nanoTime();
            double secs7 = (end7 - start7) / 1e9;
            System.out.println("Iteration " + iteration +
                    " - Violations deletion took " +
                    formatMinutesSeconds(secs7));

            if (iterationDeletedCount > 0) changed = true;

            // Re-set activeEDs: only EDs whose heads are in the affected predicates
            Set<EpistemicDependency> nextEDs = new HashSet<>();
            for (String pred : affectedPredicates) {
                if (headToEDs.containsKey(pred)) {
                    nextEDs.addAll(headToEDs.get(pred));
                }
            }
            activeEDs = nextEDs;
            System.out.println(
                    "Iteration " + iteration +
                            ": Deleted tuples = " + iterationDeletedCount +
                            " | Active EDs to check = " + activeEDs.size()
            );

        } while (changed);
        long end6 = System.nanoTime();
        double secs6 = (end6 - start6) / 1e9;
        System.out.println("The entire iteration phase took " +
                formatMinutesSeconds(secs6));

        long endTotalTime = System.nanoTime();
        double secsTotalTime = (endTotalTime - startTotalTime) / 1e9;
        System.out.println("computeMPVCensor() took " + formatMinutesSeconds(secsTotalTime));

        // === cardinality checkpoint 3: final censored ABox  ===
        long censoredABoxSize = AMPVCensor.countTotalAssertions(connCopy, config.dbName + db_suffix);

        System.out.println("=== ABox CARDINALITIES SUMMARY ===");
        System.out.println("Original ABox size:            " + originalABoxSize);
        System.out.println("Closure of original ABox size: " + closureABoxSize);
        System.out.println("Final censored ABox size:      " + censoredABoxSize);
        System.out.println("===================================");

        return connCopy;
    }

    /**
     * Checks whether a violation is subset-minimal w.r.t. all the violations found so far.
     *
     * In DL-Lite_R each image of a body has at most k atoms (k = number of body atoms),
     * so instead of comparing the candidate with every other violation (quadratic cost),
     * we enumerate the 2^k - 2 proper non-empty subsets of the candidate and look them up
     * in the hash set of violations (linear cost in the number of violations).
     */
    private static boolean isMinimal(Set<Set<String>> allViolations, Set<String> candidate) {
        List<String> atoms = new ArrayList<>(candidate);
        int k = atoms.size();

        // A single atom is always minimal (violations are never empty)
        if (k <= 1) return true;

        // In case of (untypical) large bodies, compare with every violation
        if (k > 20) {
            for (Set<String> m : allViolations) {
                if (m.size() < k && candidate.containsAll(m)) return false;
            }
            return true;
        }

        // Build the subsets of the candidate incrementally, starting from the empty set
        // and adding each atom to every subset built so far.
        // Each new subset is checked as soon as it is built.
        List<Set<String>> subsets = new ArrayList<>();
        subsets.add(new HashSet<>());
        for (String atom : atoms) {
            int n = subsets.size();
            for (int i = 0; i < n; i++) {
                Set<String> s = new HashSet<>(subsets.get(i));
                s.add(atom);

                // Candidate is not minimal if one of its proper subsets is a violation
                if (s.size() < k && allViolations.contains(s)) return false;
                subsets.add(s);
            }
        }
        return true;
    }


    public static boolean headHasOnlyExistentialVars(EpistemicDependency ed) {
        ArrayList<Variable> headTotalVar = ed.getHead().getVariables();
        ArrayList<Variable> headFreeVar = ed.getHead().getFreeVariables();
        boolean headHasOnlyExistentials = true;
        for (Variable v : headFreeVar) {
            v.unbind();
        }
        for (Variable v : headTotalVar) {
            v.unbind();
        }

        for (Variable v : headTotalVar) {
            if (headFreeVar.contains(v)) {
                headHasOnlyExistentials = false;
                break;
            }
        }
        return headHasOnlyExistentials;
    }

    /**
     * Expands the head of an epistemic dependency using TreeWitness rewriting
     * and converts the result into a logical formula with conjunctions,
     * disjunctions, and existential quantifiers.
     */
    public static Formula expandHead(EpistemicDependency ed, OWLOntology ontology)
            throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {

        Set<InequalityAtom> originalInequalities = ed.getHead().getInequalities();

        // Expand the head using TreeWitnessClient
        Variable fake = new Variable("fakeFreeVariable");
        String sparqlHead = ed.getHead().toSparqlWithoutInequalities().replace("ASK", "SELECT ?" + fake);
        Map<OntologyConjunctiveQuery, Substitution> expandedHeadsMap = treeWitnessClient.rewriteQuery(sparqlHead, false, MPVCensor.allowDataProperties);

        // Convert expandedHeads into formula
        Set<Formula> expandedHeadFormulas = new HashSet<>();
        for (Map.Entry<OntologyConjunctiveQuery, Substitution> entry : expandedHeadsMap.entrySet()) {
            OntologyConjunctiveQuery expanded = entry.getKey();
            Substitution substitution = entry.getValue();

            expanded.removeFromFreeVariables(fake);
            expanded.explicitNondistinguishedNonsharedVariables();

            // apply the substitution to the inequalities
            Set<ComparisonAtom> rewrittenComparisons = substitution.applyToComparisonAtoms(new HashSet<>(originalInequalities));

            // Convert the atoms of expanded head into a conjunction
            Set<Atom> headAtoms = new HashSet<>(expanded.getPredicateAtoms());
            headAtoms.addAll(rewrittenComparisons);
            Formula newHead = new Conjunction(headAtoms);

            boolean contradiction = newHead.isContradiction();
            if(contradiction){
                //System.out.println("CONTRADICTION: " + newHead);
                expandedHeadFormulas.add(new False());
            } else {
                expandedHeadFormulas.add(newHead);
            }
        }

        // Build the expanded head formula
        Formula expandedHeadFormula;
        boolean allTrue = expandedHeadFormulas.stream().allMatch(f -> f.toString().equals("TRUE"));
        if (expandedHeadFormulas.isEmpty() || allTrue) {
            // fallback: if there are no expansions, use the original head
            Set<PredicateAtom> headAtoms = new HashSet<>(ed.getHead().getPredicateAtoms());
            expandedHeadFormula = new Conjunction(headAtoms);
        } else if (expandedHeadFormulas.size() == 1) { // only 1 expansion means no disjunctions
            expandedHeadFormula = expandedHeadFormulas.iterator().next();
        } else {
            // More than one expansion: create disjunction
            expandedHeadFormula = new Disjunction(expandedHeadFormulas);
        }

        // Compute existential vars
        ArrayList<Variable> freeVars = ed.getHead().getFreeVariables();
        expandedHeadFormula.unbindVariables();
        Collection<Variable> allVars = expandedHeadFormula.getVariables();
        ArrayList<Variable> existentialVars = new ArrayList<>(allVars);
        existentialVars.removeAll(freeVars);

        //Formula with Exists;
        if (!existentialVars.isEmpty()) {
            expandedHeadFormula = new Exist(expandedHeadFormula, existentialVars);
        }
        return expandedHeadFormula;
    }

    /**
     * Expands an epistemic policy by rewriting the bodies of its dependencies
     * with respect to the ontology and generating all implied dependencies.
     */
    public static ArrayList<EpistemicDependency> expandPolicy(Set<EpistemicDependency> policy, OWLOntology ontology) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        Set<Map.Entry<EpistemicDependency, Map<String, mpvcensor.fol.Term>>> tgdPolicySet = new HashSet<>();
        for (EpistemicDependency ed : policy){
            tgdPolicySet.add(ed.createCorrespondingTGDMap(ONTOLOGY_IRI));
        }
        //Set<EpistemicDependency> ClosedPolicySet = new HashSet<>();
        List<EpistemicDependency> ClosedPolicySet = new ArrayList<>();
        List<Map<String, mpvcensor.fol.Term>> ClosedPolicySetConversionMapping = new ArrayList<>();
        Variable fake = new Variable("fakeFreeVariable");
        for (Map.Entry<EpistemicDependency,  Map<String, mpvcensor.fol.Term>> entryMap : tgdPolicySet) {
            EpistemicDependency ed = entryMap.getKey();
            //System.out.println(ed);
            //Logger.info("ED: " + ed);
            Map<String, mpvcensor.fol.Term> conversionMapping = entryMap.getValue();

            String sparql = ed.getBody().toSparqlWithoutInequalities().replace("ASK", "SELECT ?" + fake);
            //System.out.println(sparql);
            Set<InequalityAtom> originalInequalities = new HashSet<>(ed.getBody().getInequalities());

            // Produces all versions of the body that are implied by the TBox axioms
            Map<OntologyConjunctiveQuery, Substitution> reformulatedQueries = treeWitnessClient.rewriteQuery(sparql, false, MPVCensor.allowDataProperties);
            //System.out.println(reformulatedQueries);

            for (Map.Entry<OntologyConjunctiveQuery, Substitution> entry : reformulatedQueries.entrySet()) {
                OntologyConjunctiveQuery inferredCQ = entry.getKey();
                //Logger.info("inferredCQ: " + inferredCQ);
                Substitution substitution = entry.getValue();

                // Remove the fake variable from free vars of inferredCQ
                inferredCQ.removeFromFreeVariables(fake);
                // Make unshared variables explicit
                inferredCQ.explicitNondistinguishedNonsharedVariables();
                // Get the free variables from the head
                // Note that in the JSON file ALL the universally quantified variables are specified also for the head (even when they are not shared)
                //ArrayList<Variable> uqv = ed.getHead().getFreeVariables(); //The free variables are read from the head because those of the rewriting could have been renamed
                // See which variables are free in the new body and rename them to match those in the head (uqv)
                //Logger.info(uqv);

                OntologyConjunctiveQuery head = ed.getHead();
                OntologyConjunctiveQuery newHead = substitution.applyToOntologyConjunctiveQuery(head);

                // reintroduce inequalities
                Set<ComparisonAtom> rewrittenComparisons = substitution.applyToComparisonAtoms(new HashSet<>(originalInequalities));

                //OntologyConjunctiveQuery newBody = inferredCQ.changeFreeVariablesNames(uqv);
                Set<Atom> allAtoms = new HashSet<>(inferredCQ.getOntologyPredicateAtoms());
                allAtoms.addAll(rewrittenComparisons);
                OntologyConjunctiveQuery newBody = new OntologyConjunctiveQuery(allAtoms, inferredCQ.getFreeVariables());

                // Combines new body, original head, and free head variables
                // Adds the new ED to the extended policy
                EpistemicDependency newED = new EpistemicDependency(newBody, newHead, new ArrayList<>(newBody.getFreeVariables()));
                ClosedPolicySet.add(newED);
                //Logger.info("\u001B[36mnewED: " + newED + "\u001B[0m");
                ClosedPolicySetConversionMapping.add(conversionMapping);
            }
        }

        // Reconvert fake object properties back to data properties
        assert ClosedPolicySet.size() == ClosedPolicySetConversionMapping.size();

        Set<EpistemicDependency> OriginalClosedPolicySet = new HashSet<>();
        for(int i=0; i < ClosedPolicySet.size(); i++){
            EpistemicDependency ed = ClosedPolicySet.get(i);
            Map<String, mpvcensor.fol.Term> conversionMapping = ClosedPolicySetConversionMapping.get(i);
            OntologyConjunctiveQuery oldBody = ed.getBody();
            OntologyConjunctiveQuery oldHead = ed.getHead();

            // removal of IndAux
            OntologyConjunctiveQuery newBody = oldBody.removePredicate(IND_AUX_PRED_NAME);
            // retro-conversion
            newBody = AMPVCensor.retroConvert(newBody, conversionMapping);
            OntologyConjunctiveQuery newHead = AMPVCensor.retroConvert(oldHead, conversionMapping);

            EpistemicDependency newED = new EpistemicDependency(newBody, newHead, new ArrayList<>(newBody.getFreeVariables()));
            OriginalClosedPolicySet.add(newED);
        }

        ArrayList<EpistemicDependency> ClosedPolicySetWithoutContradictions = new ArrayList<>();
        for (EpistemicDependency ed : OriginalClosedPolicySet){
            boolean contradiction = ed.getBody().getBody().isContradiction();
            if(!optimize || !contradiction){
                ClosedPolicySetWithoutContradictions.add(ed);
            }
        }
        return ClosedPolicySetWithoutContradictions;
    }

    private static String stringValue(Term t, ResultSet rs) throws SQLException {
        if(t instanceof Variable) return rs.getString(((Variable) t ).getName());
        if(t instanceof DataConstant) return ((DataConstant) t).getValue();
        if(t instanceof ObjectConstant) return ((ObjectConstant) t).getIRI();
        return t.toString();
    }
}