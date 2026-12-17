package mpvcensor;

import com.hp.hpl.jena.sparql.core.VarAlloc;
import jdk.dynalink.linker.ConversionComparator;
import mpvcensor.db.DBSchema;
import mpvcensor.db.SQLCompiler;
import mpvcensor.db.SQLConnection;
import mpvcensor.db.Table;
import mpvcensor.fol.*;
import mpvcensor.parser.ParserException;
import mpvcensor.policy.ConjunctiveQuery;
import mpvcensor.policy.EpistemicDependency;
import mpvcensor.policy.OntologyConjunctiveQuery;
import mpvcensor.policy.OntologyConjunctiveQueryWithInequalities;
import mpvcensor.util.OntologyUtils;
import org.semanticweb.owlapi.model.*;

import javax.xml.crypto.Data;
import java.io.IOException;
import java.net.URISyntaxException;
import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;

import static mpvcensor.QueryChecker.loadEDPolicyFromJson;
import static mpvcensor.policy.EpistemicDependency.IND_AUX_PRED_NAME;
import static mpvcensor.util.OntologyUtils.loadOntology;

public class AMPVCensor {
    Configuration configuration;
    String queryFilePath;
    static OWLOntology tbox;
    static Set<EpistemicDependency> policy;
    private static String ONTOLOGY_IRI;

    private static TreeWitnessClient treeWitnessClient;
    static boolean allowDataProperties;
    static boolean optimize;
    private static String db_suffix = "_clone";

    public AMPVCensor(Configuration config, boolean allowDataProperties, boolean optimize) throws OWLOntologyCreationException, ParserException, Term.TermTypeException, IOException {
        this.configuration = config;
        this.queryFilePath = config.prependInputPath(config.queryFilename);
        ONTOLOGY_IRI = config.ontologyIRI;

        // Load the policy from the JSON file
        policy = loadEDPolicyFromJson(config.prependInputPath(config.policyFilename),
                config.prependInputPath(config.ontologyFilename));
        // Load the OWL ontology
        tbox = loadOntology(config.prependInputPath(config.ontologyFilename));
        AMPVCensor.allowDataProperties = allowDataProperties;
        OntologyUtils.prepareTBox(tbox, allowDataProperties);
        treeWitnessClient = new TreeWitnessClient(tbox);

        AMPVCensor.optimize = optimize;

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
        // Time in minutes
        /*long minutes = (long) (secs / 60);
        double seconds = secs - minutes * 60;
        return minutes + " min " + String.format(Locale.ROOT, "%.3f", seconds) + " sec";*/
        // Time in seconds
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
     * <p>Ground atoms and comparison atoms are left unchanged. Conjunctions are recursively processed,
     * and existential quantifiers are preserved and re-applied to the transformed
     * inner formula.</p>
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

    /** It extracts all comparison atoms from a formula, ignoring structure and quantifiers;
     similarly to ExtractPredicateAtoms */
    public static Set<ComparisonAtom> extractComparisonAtoms(Formula f){
        Set<ComparisonAtom> res = new HashSet<>();
        if (f instanceof ComparisonAtom) {
            res.add((ComparisonAtom) f);
        }
        else if (f instanceof Conjunction) {
            for (Formula sub : ((Conjunction) f).getFormulas()) {
                res.addAll(extractComparisonAtoms(sub));
            }
        }
        else if (f instanceof Disjunction) {
            for (Formula sub : ((Disjunction) f).getFormulas()) {
                res.addAll(extractComparisonAtoms(sub));
            }
        }
        else if (f instanceof Exist) {
            res.addAll(extractComparisonAtoms(((Exist) f).getContent()));
        }
        return res;
    }

    /** It removes comparison atoms from a formula, preserving Exist/Conjunction;
     It returns null if there is no positive atom left (head-variant made ONLY of comparisons)
     */
    public static Formula stripComparisonAtoms(Formula f){
        if(f instanceof ComparisonAtom){
            return null;
        }
        if(f instanceof PredicateAtom){
            return f;
        }
        if(f instanceof Conjunction){
            Conjunction newConj = new Conjunction();
            for(Formula sub: ((Conjunction) f).getFormulas()){
                Formula stripped = stripComparisonAtoms(sub);
                if(stripped != null){
                    if(stripped instanceof Conjunction) newConj.addAll(((Conjunction) stripped).getFormulas());
                    else newConj.add(stripped);
                }
            }
            return  newConj.getFormulas().isEmpty() ? null : newConj;
        }
        if(f instanceof Exist){
            Exist exist = (Exist) f;
            Formula inner = stripComparisonAtoms(exist.getContent());
            return inner == null ? null : new Exist(inner, exist.getQuantifiedVariables());
        }
        if(f instanceof Disjunction){
            // splitHead() has already deleated the disjunctions at this level:
            // if you see one here, there is an error somewhere
            throw new IllegalStateException("Unexpected disjunction inside a head variant: "+ f);
        }
        return f;
    }

    public static String comparisonAtomToSQLCondition(ComparisonAtom atom, String tableAlias){
        return termToSQLCondition(atom.getLeftTerm(), tableAlias) +
                atom.getSqlOperator() + " " +
                termToSQLCondition(atom.getRightTerm(), tableAlias);
    }

    private static String termToSQLCondition(Term t, String tableAlias){
        if(t instanceof Variable){
            return tableAlias + "." + ((Variable) t).getName();
        }
        if(t instanceof DataConstant){
            DataConstant dc = (DataConstant) t;
            if(dc.getDatatype() == Datatype.XSD_STRING) return "\"" + dc.getValue() + "\"";
            else dc.getValue(); // numeric type: no superscripts (") needed
        }
        if(t instanceof ObjectConstant){
            return "\"" + ((ObjectConstant) t).getIRI() + "\"";
        }
        return t.toString();
    }

    public static Connection computeAMPVCensor(Configuration config) throws Exception {
        // cardinality checkpoint: original Abox
        Connection ogConn = new SQLConnection(config).getConnection();
        long originalABoxSize = countTotalAssertions(ogConn, config.dbName);

        long startTotalTime = System.nanoTime();

        // cloneDatabase()
        long startClone = System.nanoTime();
        Connection connCopy = cloneDatabase(config);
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
        expandABoxWithTBox(connCopy, tbox, dbSchema, allowDataProperties);
        long endExpand = System.nanoTime();
        double secsExpand = (endExpand - startExpand) / 1e9;
        System.out.println("expandABoxWithTBox() took " + formatMinutesSeconds(secsExpand));

        // cardinality checkpoint: Abox closure
        long closureABoxSize = countTotalAssertions(connCopy, config.dbName + db_suffix);

        // expandPolicy
        long startExpandPolicy = System.nanoTime();
        ArrayList<EpistemicDependency> expandedED = expandPolicy(policy, tbox, optimize);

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
        /*
        for (EpistemicDependency expanded : activeEDs) {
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
            //Logger.info("ED before expand head: "+ ed);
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

                for(Formula variant: headVariantsCache.get(ed)){
                    Set<ComparisonAtom> variantComparisons = extractComparisonAtoms(variant);
                    //System.out.println("variantComparisons: " + variantComparisons);
                    Formula positiveOnlyVariant = stripComparisonAtoms(variant);
                    //System.out.println("positiveOnlyVariant: " + positiveOnlyVariant);
                    List<String> comparisonConditions = variantComparisons.stream()
                            .map(c -> comparisonAtomToSQLCondition(c, bodyWorkName))
                            .collect(Collectors.toList());
                    //System.out.println("comparisonConditions: " + comparisonConditions);

                    StringBuilder deleteHeadQueryFromBody;
                    if(ed.isDenial()){
                        continue;
                    } else if (variant instanceof False){
                        continue;
                    } else if (positiveOnlyVariant == null){
                        // head-variant made only of comparison atoms: no subquery/join needed
                        // filter only on bodyWorkName columns
                        if(comparisonConditions.isEmpty()) continue;
                        deleteHeadQueryFromBody = new StringBuilder("DELETE FROM " + bodyWorkName + " WHERE " + String.join(" AND ", comparisonConditions));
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
                        if (headHasOnlyExistentialVars(ed)) {
                            headQuery = headQuery.replaceFirst("SELECT .+? \bFROM\b", "SELECT * FROM");
                            deleteHeadQueryFromBody = new StringBuilder("DELETE FROM " + bodyWorkName + " WHERE EXISTS ");
                            deleteHeadQueryFromBody.append("(");
                            deleteHeadQueryFromBody.append(headQuery).append(")");
                        }
                        else {
                            deleteHeadQueryFromBody = new StringBuilder(
                                    "DELETE " + bodyWorkName +
                                            " FROM " + bodyWorkName +
                                            " JOIN (" + headQuery + ") AS myAlias ON " +
                                            buildJoinCondition(bodyWorkName, "myAlias", headVarsOrdered)
                            );
                        }
                        //System.out.println("DELETE FROM QUERY: " + deleteHeadQueryFromBody);

                        if(!comparisonConditions.isEmpty()){
                            deleteHeadQueryFromBody.append(" AND ").append(String.join(" AND ", comparisonConditions));
                        }
                    }

                    //System.out.println("deleteHeadQueryFromBody: " + deleteHeadQueryFromBody);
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

            // For each db table corresponding to each ED body atom,
            // delete tuples contained into the corresponding bodyWork table
            long startSecondFor = System.nanoTime();
            for (EpistemicDependency ed : activeEDs) {
                String bodyWorkName = bodyWorkMap.get(ed);
                int deletedCount = 0;

                for (PredicateAtom bodyAtom : ed.getBody().getPredicateAtoms()) {
                    int deletedCountForAtom = 0;
                    String tableName = bodyAtom.getPredicateName().toLowerCase();
                    Table bodyTable = dbSchema.getTableByName(tableName);
                    if (bodyTable == null) {
                        System.err.println("Table not found for predicate: " + tableName);
                        continue;
                    }

                    // Create a map between the variables of the bodyAtom and the names of the column table
                    List<String> tableCols = bodyTable.getAttributes();

                    StringBuilder deleteQuery = new StringBuilder();
                    deleteQuery.append("DELETE ").append(tableName)
                            .append(" FROM ").append(tableName)
                            .append(" JOIN ").append(bodyWorkName).append(" tmp ON ");

                    List<String> conditions = new ArrayList<>();

                    for (int i = 0; i < bodyAtom.getTerms().size(); i++) {
                        Term term = bodyAtom.getTerms().get(i);
                        String col = tableCols.get(i);

                        if (term instanceof Variable) {
                            String varName = ((Variable) term).getName();
                            conditions.add("tmp." + varName + " = " + tableName + "." + col);
                        } else if (term instanceof ObjectConstant) {
                            String constValue = ((ObjectConstant) term).getIRI();
                            conditions.add(tableName + "." + col + " = \"" + constValue + "\"");
                        } else if (term instanceof DataConstant) {
                            conditions.add(tableName + "." + col + " = \"" + ((DataConstant) term).getValue() + "\"");
                        }
                    }

                    deleteQuery.append(String.join(" AND ", conditions));
                    //System.out.println("FINAL DELETE QUERY: " + deleteQuery);

                    try (Statement delStmt = connCopy.createStatement()) {
                        deletedCountForAtom += delStmt.executeUpdate(deleteQuery.toString());
                    }
                    deletedCount += deletedCountForAtom;
                    // If bodyAtom has deleted some tuples on db, it is an affectedPredicates
                    if (deletedCountForAtom > 0) {
                        affectedPredicates.add(tableName); //tableName is the string name of bodyAtom
                    }
                }

                iterationDeletedCount += deletedCount;

                // If some tuples have been deleted
                if (deletedCount > 0) {
                    changed = true;
                }
            }
            long endSecondFor = System.nanoTime();
            double secsSecondFor = (endSecondFor - startSecondFor) / 1e9;
            System.out.println("AFFECTED: " + affectedPredicates.size() + " ARE: " + affectedPredicates);
            System.out.println("Iteration " + iteration +
                    " - Violations deletion took " +
                    formatMinutesSeconds(secsSecondFor));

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
        System.out.println("computeAMPVCensor() took " + formatMinutesSeconds(secsTotalTime));

        // === cardinality checkpoint 3: final censored ABox  ===
        long censoredABoxSize = countTotalAssertions(connCopy, config.dbName + db_suffix);

        System.out.println("=== ABox CARDINALITIES SUMMARY ===");
        System.out.println("Original ABox size:            " + originalABoxSize);
        System.out.println("Closure of original ABox size: " + closureABoxSize);
        System.out.println("Final censored ABox size:      " + censoredABoxSize);
        System.out.println("===================================");
        return connCopy;
    }

    /**
     * Clones the original database so that censorship mechanisms can be applied
     * without modifying the original database.
     */
    public static Connection cloneDatabase(Configuration config) throws SQLException {
        // Get the original db name from the config
        String originalDbName = config.dbName;

        // Create the name for the cloned db
        String clonedDbName = originalDbName + db_suffix;

        // Base JDBC URL (without selecting a database yet)
        String baseUrl = "jdbc:mysql://localhost:" + config.dbPortNumber + "/";
        String connectionOptions = config.jdbcConnectionOptions != null ? config.jdbcConnectionOptions : "";

        // Connection to the MySQL server (not to a specific db)
        Connection serverConn = DriverManager.getConnection(baseUrl + connectionOptions, config.dbUser, config.dbPassword);
        Statement stmt = serverConn.createStatement();

        // DROP operation on clonedDB if already exists
        stmt.executeUpdate("DROP DATABASE IF EXISTS " + clonedDbName);

        // CREATE operation for clonedDB
        stmt.executeUpdate("CREATE DATABASE " + clonedDbName);

        // Connect to the original database (from which we want to clone tables and data)
        Connection connOriginal = DriverManager.getConnection(baseUrl + originalDbName + connectionOptions, config.dbUser, config.dbPassword);

        // Connect to the cloned (just created) database
        Connection connClone = DriverManager.getConnection(baseUrl + clonedDbName + connectionOptions, config.dbUser, config.dbPassword);

        // Get the list of table names from the original db using information_schema
        List<String> tables = new ArrayList<>();
        ResultSet rs = connOriginal.createStatement().executeQuery(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = '" + originalDbName + "'"
        );
        while (rs.next()) {
            tables.add(rs.getString("table_name"));
        }

        // For each table, copy both its structure (schema) and its data into the cloned database
        for (String table : tables) {
            // Get the CREATE TABLE statement for the table (it is a MySQL query that returns the SQL code to create that table)
            ResultSet createRs = connOriginal.createStatement().executeQuery("SHOW CREATE TABLE " + table);
            createRs.next();
            String createStatement = createRs.getString(2); // The second column contains the CREATE TABLE SQL string

            // Execute the CREATE statement in the cloned db, recreating the same structure of the original one
            connClone.createStatement().execute(createStatement);

            // Copy all table data from the original db to the cloned db
            connClone.createStatement().execute("INSERT INTO " + table + " SELECT * FROM " + originalDbName + "." + table);
        }

        // Close connections
        serverConn.close();
        connOriginal.close();

        // Return the connection to the clonedDB
        return connClone;
    }

    /**
     * Expands the database ABox with logical consequences induced by the TBox.
     */
    public static void expandABoxWithTBox(Connection conn, OWLOntology tbox, DBSchema dbSchema, boolean allowDataProperties) throws Exception {

        AtomRewriter rewriter = new AtomRewriter(tbox, new HashSet<>());
        SQLCompiler sqlCompiler = new SQLCompiler(dbSchema);

        int totalInserted = 0;

        // Classes
        for (OWLClass cls : tbox.getClassesInSignature()) {
            // Filter: ignore owl:Thing
            if (cls.isOWLThing()) {
                continue;
            }
            String localName = cls.getIRI().getShortForm();
            totalInserted += processPredicate(conn, rewriter, sqlCompiler, dbSchema, tbox,
                    cls.getIRI(), localName.toLowerCase().toLowerCase());
        }

        // Object Properties
        for (OWLObjectProperty prop : tbox.getObjectPropertiesInSignature()) {
            String localName = prop.getIRI().getShortForm();
            if (localName.endsWith("Aux")) continue;

            totalInserted += processPredicate(conn, rewriter, sqlCompiler, dbSchema, tbox,
                    prop.getIRI(), localName.toLowerCase());
        }

        if(allowDataProperties){
            // Data Properties
            for(OWLDataProperty prop: tbox.getDataPropertiesInSignature()){
                String localName = prop.getIRI().getShortForm();
                totalInserted += processPredicate(conn, rewriter, sqlCompiler, dbSchema, tbox,
                        prop.getIRI(), localName.toLowerCase());
            }
        }

        System.out.println("NUMBER OF TUPLES ADDED AFTER ABOX EXPANSION: " + totalInserted);
    }

    /**
     * Computes and inserts the TBox-implied tuples for a single predicate table.
     * The predicate (class or property) is rewritten w.r.t. the TBox into a
     * formula, compiled into SQL, and executed as an INSERT ... SELECT statement.
     * A NOT EXISTS condition is added to avoid inserting tuples that are already
     * present in the target table.
     */
    private static int processPredicate(Connection conn,
                                        AtomRewriter rewriter,
                                        SQLCompiler sqlCompiler,
                                        DBSchema dbSchema,
                                        OWLOntology tbox,
                                        IRI iri,
                                        String tableName) throws Exception {
        Table table = dbSchema.getTableByName(tableName);

        // Get table attributes
        List<Term> terms = table.getAttributes().stream()
                .map(Variable::new)
                .collect(Collectors.toList());

        // Build the predicate atom
        OntologyPredicateAtom predicateAtom = new OntologyPredicateAtom(iri.toString(), terms, tbox);
        //System.out.println("OntologyPredicateAtom: " + predicateAtom + ", type: " + predicateAtom.getType());

        // Call the rewrite method on predicateAtom
        Formula rewritten = rewriter.rewrite(predicateAtom);
        //System.out.println("REWRITE OF: " + predicateAtom + " IS: " + rewritten);

        // Create the SQL query
        String sql = sqlCompiler.sqlify(rewritten, new HashMap<>(), true);
        //Logger.info(sql);

        // Build the NOT EXISTS operator
        List<String> columns = table.getAttributes(); // Get table columns
        String alias = "q0"; // Subquery alias
        String notExistsCond;

        // Get the right prefix to insert into the NOT EXISTS condition
        String rightPrefix = sql.trim().toLowerCase().endsWith("as " + alias) ? alias + "." : "";

        notExistsCond = columns.stream()
                .map(c -> "t." + c + " = " + rightPrefix + c)
                .collect(Collectors.joining(" AND "));

        // Build the INSERT query
        String insertSQL = "INSERT INTO " + table + "\n" + sql + "\n" +
                "WHERE NOT EXISTS (\n" +
                "   SELECT 1 FROM " + tableName + " t WHERE " + notExistsCond + "\n" +
                ")";
        //Logger.info(insertSQL);
        int inserted = 0;
        try (Statement stmt = conn.createStatement()) {
            inserted = stmt.executeUpdate(insertSQL);
            //System.out.println("Rows inserted into " + tableName + ": " + inserted);
        }
        return inserted;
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
        //System.out.println("sparqlHead: " + sparqlHead);

        Map<OntologyConjunctiveQuery, Substitution> expandedHeads = treeWitnessClient.rewriteQuery(sparqlHead, false, true);
        //Set<OntologyConjunctiveQuery> expandedHeads = treeWitnessClient.rewriteQuery(sparqlHead, false, true).keySet();

        // Convert expandedHeads into formula
        Set<Formula> expandedHeadFormulas = new HashSet<>();
        //for (OntologyConjunctiveQuery expanded : expandedHeads) {
        for (Map.Entry<OntologyConjunctiveQuery, Substitution> entry : expandedHeads.entrySet()){
            OntologyConjunctiveQuery expanded = entry.getKey();
            Substitution substitution = entry.getValue();

            expanded.removeFromFreeVariables(fake);
            expanded.explicitNondistinguishedNonsharedVariables();

            //apply the substitution to the inequalities
            Set<ComparisonAtom> rewrittenComparisons = substitution.applyToComparisonAtoms(new HashSet<>(originalInequalities));
            //System.out.println("rewrittenComparisons: " + rewrittenComparisons);

            Set<Atom> headAtoms = new HashSet<>(expanded.getPredicateAtoms());
            headAtoms.addAll(rewrittenComparisons);

            // Convert the atoms of expanded head into a conjunction
            //Set<PredicateAtom> headAtoms = new HashSet<>(expanded.getPredicateAtoms());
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
            Set<Atom> headAtoms = new HashSet<>(ed.getHead().getAtoms());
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
    public static ArrayList<EpistemicDependency> expandPolicy(Set<EpistemicDependency> policy, OWLOntology ontology, boolean optimize) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        Set<Map.Entry<EpistemicDependency, Map<String, mpvcensor.fol.Term>>> tgdPolicySet = new HashSet<>();
        //Set<EpistemicDependency> tgdPolicySet = new HashSet<>();
        for (EpistemicDependency ed : policy){
            //System.out.println("tgdPolicySet ed: " + ed);
            tgdPolicySet.add(ed.createCorrespondingTGDMap(ONTOLOGY_IRI));
        }

        //Set<EpistemicDependency> ClosedPolicySet = new HashSet<>();
        List<EpistemicDependency> ClosedPolicySet = new ArrayList<>();
        List<Map<String, mpvcensor.fol.Term>> ClosedPolicySetConversionMapping = new ArrayList<>();
        Variable fake = new Variable("fakeFreeVariable");
        for (Map.Entry<EpistemicDependency, Map<String, mpvcensor.fol.Term>> entryMap : tgdPolicySet) {
        //for (EpistemicDependency ed : tgdPolicySet){
            EpistemicDependency ed = entryMap.getKey();
            Map<String, mpvcensor.fol.Term> conversionMapping = entryMap.getValue();

            //System.out.println("ED: "+ ed);
            //System.out.println("Conversion mapping: "+ conversionMapping);

            String sparql = ed.getBody().toSparqlWithoutInequalities().replace("ASK", "SELECT ?" + fake);
            //System.out.println("ED.getBody().toSparqlWithoutInequalities(): "+ sparql);
            // Produces all versions of the body that are implied by the TBox axioms
            Set<InequalityAtom> originalInequalities = new HashSet<>(ed.getBody().getInequalities());

            Map<OntologyConjunctiveQuery, Substitution> reformulatedQueries = treeWitnessClient.rewriteQuery(sparql, false, true);
            //System.out.println(" REFORMULATED QUERIES: " + reformulatedQueries);

            for (Map.Entry<OntologyConjunctiveQuery, Substitution> entry : reformulatedQueries.entrySet()) {
                //System.out.println(">> Map.Entry: " + entry);
                OntologyConjunctiveQuery inferredCQ = entry.getKey();
                Substitution substitution = entry.getValue();

                // Remove the fake variable from free vars of inferredCQ
                inferredCQ.removeFromFreeVariables(fake);
                // Make unshared variables explicit
                inferredCQ.explicitNondistinguishedNonsharedVariables();

                // Get the free variables from the HEAD
                // Note that in the JSON file ALL the universally quantified variables are specified also for the head (even when they are not shared)
                //ArrayList<Variable> uqv_head = ed.getHead().getFreeVariables(); //The free variables are read from the head because those of the rewriting could have been renamed
                OntologyConjunctiveQuery head = ed.getHead();
                OntologyConjunctiveQuery newHead = substitution.applyToOntologyConjunctiveQuery(head);
                //System.out.println(">> newHead free variables: " + newHead.getFreeVariables());
                //System.out.println(">> body free variables: " + inferredCQ.getFreeVariables());

                //reintroduce inequalities
                Set<ComparisonAtom> rewrittenComparisons = substitution.applyToComparisonAtoms(new HashSet<>(originalInequalities));
                //System.out.println("rewrittenComparisons: " + rewrittenComparisons);

                Set<Atom> allAtoms = new HashSet<>(inferredCQ.getOntologyPredicateAtoms());
                allAtoms.addAll(rewrittenComparisons);
                OntologyConjunctiveQuery newBody = new OntologyConjunctiveQuery(allAtoms, inferredCQ.getFreeVariables());

                // Combines new body, original head, and free head variables
                // Adds the new ED to the extended policy
                EpistemicDependency newED = new EpistemicDependency(newBody, newHead, new ArrayList<>(newBody.getFreeVariables()));
                ClosedPolicySet.add(newED);
                ClosedPolicySetConversionMapping.add(conversionMapping);
            }
        }

        // reconvert fake object properties into data properties
        assert ClosedPolicySet.size() == ClosedPolicySetConversionMapping.size();

        Set<EpistemicDependency> OriginalClosedPolicySet = new HashSet<>();
        for (int i = 0; i < ClosedPolicySet.size(); i++) {
            EpistemicDependency ed = ClosedPolicySet.get(i);
            Map<String, mpvcensor.fol.Term> conversionMapping = ClosedPolicySetConversionMapping.get(i);

            OntologyConjunctiveQuery oldBody = ed.getBody();
            OntologyConjunctiveQuery oldHead = ed.getHead();

            // REMOVAL OF INDAUX
            OntologyConjunctiveQuery newBody = oldBody.removePredicate(IND_AUX_PRED_NAME);
            //System.out.println(">> newBody: " + newBody);
            //System.out.println(">> newBody free variables: " + newBody.getFreeVariables());
            // RETROCONVERSION
            newBody = retroConvert(newBody, conversionMapping);
            //System.out.println(">> newBody after retroConvert: " + newBody);
            //System.out.println(">> body free variables after retroconvert: " + newBody.getFreeVariables());


            //System.out.println("HEAD before retro: " + ed.getHead());
            //System.out.println("HEAD free vars before retro: " + newHead.getFreeVariables());
            OntologyConjunctiveQuery newHead = retroConvert(oldHead, conversionMapping);
            //System.out.println("HEAD after retro: " + newHead);
            //System.out.println("HEAD free vars after retro: " + newHead.getFreeVariables());

            EpistemicDependency newED = new EpistemicDependency(newBody, newHead, new ArrayList<>(newBody.getFreeVariables()));
            OriginalClosedPolicySet.add(newED);
        }

        ArrayList<EpistemicDependency> ClosedPolicySetWithoutContradictions = new ArrayList<>();
        for (EpistemicDependency ed : OriginalClosedPolicySet){
            //System.out.println(">> ED: " + ed);
            boolean contradiction = ed.getBody().getBody().isContradiction();
            //System.out.println(">> is ED body type a contradiction? " + contradiction);
            if (!optimize || !contradiction){
                ClosedPolicySetWithoutContradictions.add(ed);
            }
        }

        return ClosedPolicySetWithoutContradictions;
    }

    /**
     * Retro-conversion of an OntologyConjunctiveQuery:
     * <li> it restores fake object constants into data constants;</li>
     * <li> it restores fake object variables into data variables.</li>
     * */
    public static OntologyConjunctiveQuery retroConvert(OntologyConjunctiveQuery cq, Map<String, Term> conversionMapping) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        // retro convert ontology predicate atoms
        Set<Atom> newAtoms = new HashSet<>();
        for(OntologyPredicateAtom atom: cq.getAllPredicateAtoms()){
            List<Term> newTerms = new ArrayList<>();
            boolean changed = false;
            for(Term t: atom.getTerms()){
                Term restored = retroConvertTerm(t, conversionMapping);
                if(restored != t) changed = true;
                newTerms.add(restored);
            }
            if(changed){
                OntologyPredicateAtom.Type type = atom.getType();
                if(newTerms.size() == 2){
                    Term secondTerm = newTerms.get(1);
                    if(secondTerm.getType() == Term.Type.DATA){
                        type = OntologyPredicateAtom.Type.ATTRIBUTE;
                    } else{
                        type = OntologyPredicateAtom.Type.ROLE;
                    }
                }
                //System.out.println(atom.getPredicateIRI() + " old type=" + atom.getType() + " terms=" + newTerms + " second type=" + newTerms.get(1).getType());
                newAtoms.add(new OntologyPredicateAtom(atom.getPredicateIRI(), newTerms, type));
            } else {
                newAtoms.add(atom);
            }
        }

        // Retro-convert comparison atoms
        Set<ComparisonAtom> newComparisons = new HashSet<>();
        for(ComparisonAtom ca: cq.getInequalities()){
            List<Term> newTerms = ca.getTerms().stream()
                    .map(t -> retroConvertTerm(t, conversionMapping))
                    .collect(Collectors.toList());
            newComparisons.add(ca.cloneWithTerms(newTerms));
        }

        // retro convert free variables
        ArrayList<Variable> newFreeVars = new ArrayList<>();
        for(Variable v: cq.getFreeVariables()){
            Term restored = conversionMapping.get(v.getName());
            if(restored instanceof Variable)
                newFreeVars.add((Variable) restored);
            else
                newFreeVars.add(v);
        }

        Set<Atom> allAtoms = new HashSet<>(newAtoms);
        allAtoms.addAll(newComparisons);

        return new OntologyConjunctiveQuery(allAtoms, newFreeVars);
    }

    /**
     * Retro-conversion of a single term:
     * <li> Object constant with fake IRI -> original Data constant</li>
     * <li> Fake Object variable -> original Data variable</li>
     * <li> Everything else is returned as it is.</li>*/
    private static Term retroConvertTerm(Term t, Map<String, Term> conversionMapping){
        if(t instanceof ObjectConstant){
            String iri = ((ObjectConstant) t).getIRI();
            if(conversionMapping.containsKey(iri)){
                return conversionMapping.get(iri); // i.e. the original data constant
            }
        }
        if(t instanceof Variable){
            String name = ((Variable) t).getName();
            if (conversionMapping.containsKey(name)) {
                return conversionMapping.get(name); // i.e. the original variable
            }
        }
        return t;
    }

    public static long countTotalAssertions(Connection conn, String dbName) throws Exception {
        long total = 0;
        List<String> tables = new ArrayList<>();

        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES " +
                "WHERE TABLE_SCHEMA = ? " +
                "AND TABLE_TYPE = 'BASE TABLE' " +          // it excludes VIEW and TEMPORARY tables
                "AND TABLE_NAME NOT LIKE 'bodyBase%' " +
                "AND TABLE_NAME NOT LIKE 'bodyWork%'")){
            ps.setString(1, dbName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) tables.add(rs.getString("TABLE_NAME"));
            }
        }

        for (String table : tables) {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM `" + table + "`"))
            {
                rs.next();
                long count = rs.getLong(1);
                total += count;
            }
        }
        return total;
    }
}