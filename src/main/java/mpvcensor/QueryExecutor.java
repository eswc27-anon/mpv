package mpvcensor;

import mpvcensor.db.DBSchema;
import mpvcensor.db.SQLCompiler;
import mpvcensor.fol.Conjunction;
import mpvcensor.fol.Disjunction;
import mpvcensor.fol.Exist;
import mpvcensor.fol.Variable;
import mpvcensor.policy.OntologyConjunctiveQuery;
import mpvcensor.policy.OntologyConjunctiveQueryWithInequalities;
import mpvcensor.util.OntologyUtils;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Set;
import java.util.stream.Collectors;

import static mpvcensor.util.OntologyUtils.loadOntology;

public class QueryExecutor {
    Configuration configuration;
    String queryFilePath;
    static OWLOntology tbox;

    public QueryExecutor(Configuration config) throws OWLOntologyCreationException {
        this.configuration = config;
        this.queryFilePath = config.prependInputPath(config.queryFilename);

        // Load the OWL ontology
        tbox = loadOntology(config.prependInputPath(config.ontologyFilename));
        OntologyUtils.prepareTBox(tbox);
    }

    /**
     * Rewrites a query with respect to the ontology, compiles it into SQL,
     * executes it over the database, and returns execution time and answers.
     */
    public long[] sqlExecution(Connection conn) throws Exception {

        String query = new String(Files.readAllBytes(Paths.get(queryFilePath)));

        TreeWitnessClient treeWitnessClient = new TreeWitnessClient(this.tbox);
        Set<OntologyConjunctiveQuery> rewritings = treeWitnessClient.rewriteQuery(query,true, true).keySet();


        DBSchema dbSchema = DBSchema.loadSchemaFromConnection(conn);
        SQLCompiler sqlCompiler = new SQLCompiler(dbSchema);

        Disjunction res = new Disjunction();
        for (OntologyConjunctiveQuery cq : rewritings) {
            //System.out.println("REWRITING: " + cq);
            cq.explicitNondistinguishedNonsharedVariables();
            Conjunction body = cq.getBody();
            ArrayList<Variable> existentialVars = cq.getQuantifiedVariables();

            if (!existentialVars.isEmpty()) {
                res.add(new Exist(body, existentialVars));
            } else {
                res.add(body);
            }
        }
        res.unbindVariables();

        String sql = sqlCompiler.sqlify(res, new HashMap<>(), true);
        //Logger.info(sql);

        Statement stmt = conn.createStatement();

        long start = System.nanoTime();
        ResultSet rs = stmt.executeQuery(sql);
        long end = System.nanoTime();

        int counter = 0;
        while (rs.next()) counter++;

        long timeNs = end - start;

        return new long[]{timeNs, counter};
    }
}

