package ampvcensor;

import mpvcensor.*;
import mpvcensor.db.DBSchema;
import mpvcensor.db.SQLConnection;
import mpvcensor.policy.EpistemicDependency;
import mpvcensor.util.OntologyUtils;
import org.junit.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.*;

import java.sql.*;
import java.util.*;

import static mpvcensor.AMPVCensor.cloneDatabase;
import static mpvcensor.AMPVCensor.expandABoxWithTBox;
import static mpvcensor.QueryChecker.loadEDPolicyFromJson;
import static mpvcensor.util.OntologyUtils.loadOntology;
import static org.junit.Assert.*;

public class AMPVCensorTest {


    @Test
    public void testExpandABoxWithTBox_config() throws Exception {
        // Load configuration file
        Configuration config = new Configuration("src/test/resources/test-ontology/configTest.ini");
        Connection conn = new SQLConnection(config).getConnection();
        Statement stmt = conn.createStatement();

        // Insert initial tuples
        stmt.execute("INSERT INTO PhDStudent VALUES ('Student1')");
        stmt.execute("INSERT INTO hasAlumnus VALUES ('Student2', 'U1')");
        stmt.close();

        // Print content of the person table before expansion
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("SELECT x FROM Student")) {
            while (rs.next()) {
                Logger.info("Student table BEFORE expansion contains: " + rs.getString("x"));
            }
        }

        // Create ontology
        OWLOntologyManager manager = OWLManager.createOWLOntologyManager();
        OWLOntology tbox = manager.createOntology();

        OWLDataFactory df = manager.getOWLDataFactory();
        OWLClass studentCls = df.getOWLClass(IRI.create("http://example.org/Student"));
        OWLClass phdStudentCls = df.getOWLClass(IRI.create("http://example.org/PhDStudent"));
        OWLObjectProperty hasAlumnusProp = df.getOWLObjectProperty(IRI.create("http://example.org/hasAlumnus"));

        // Add axioms to tbox
        manager.addAxiom(tbox, df.getOWLSubClassOfAxiom(phdStudentCls, studentCls)); // PhDStudent ⊑ Student
        manager.addAxiom(tbox, df.getOWLObjectPropertyDomainAxiom(hasAlumnusProp, studentCls));

        // Open the DB connection using config and get schema (ABox)
        DBSchema dbSchema = DBSchema.loadSchemaFromConnection(conn);

        Connection connCopy = cloneDatabase(config);

        //expandAbox(connCopy, tbox, dbSchema, config.ontologyIRI);
        boolean allowDataProperties = false;
        expandABoxWithTBox(connCopy, tbox, dbSchema, allowDataProperties);

        // Print content of the person table after expansion
        try (Statement s = connCopy.createStatement();
             ResultSet rs = s.executeQuery("SELECT x FROM Student ORDER BY x")) {
            while (rs.next()) {
                Logger.info("Student table AFTER expansion contains: " + rs.getString("x"));
            }
        }

        // Verify that axioms have added any missing tuples
        try (Statement stmt2 = connCopy.createStatement()) {
            // Check Student1
            try (ResultSet rs = stmt2.executeQuery("SELECT x FROM Student WHERE x='Student1'")) {
                assertTrue("Student1 should now appear in student table", rs.next());
            }

            // Check Student2
            try (ResultSet rs = stmt2.executeQuery("SELECT x FROM Student WHERE x='Student2'")) {
                assertTrue("Student2 should now appear in student table", rs.next());
            }
        }

    }

    @Test
    public void testExpandABoxWithTBox() throws Exception {
        // Load configuration file
        //Configuration config = new Configuration("src/test/resources/test-ontology/configTest.ini");
        Configuration config = new Configuration("config.ini");
        Connection conn = new SQLConnection(config).getConnection();

        // Load the OWL ontology
        OWLOntology tbox = loadOntology(config.prependInputPath(config.ontologyFilename));
        OntologyUtils.prepareTBox(tbox);

        // Open the DB connection using config and get schema (ABox)
        DBSchema dbSchema = DBSchema.loadSchemaFromConnection(conn);

        Connection connCopy = cloneDatabase(config);

        boolean allowDataProperties = false;
        expandABoxWithTBox(connCopy, tbox, dbSchema, allowDataProperties);

    }

    @Test
    public void testExpandPolicy() throws Exception {
        // Load configuration file
        //Configuration config = new Configuration("src/test/resources/test-ontology/configTest.ini");
        Configuration config = new Configuration("config.ini");

        // Load the policy from the JSON file
        Set<EpistemicDependency> policy = loadEDPolicyFromJson(config.prependInputPath(config.policyFilename),
                config.prependInputPath(config.ontologyFilename));
        // Load the OWL ontology
        OWLOntology tbox = loadOntology(config.prependInputPath(config.ontologyFilename));
        //OntologyUtils.prepareTBox(tbox);

        //System.out.println(tbox);
        // Expansion
        ArrayList<EpistemicDependency> expanded = AMPVCensor.expandPolicy(policy, tbox, false);
        System.out.println("EDs EXPANDED ARE: " +  expanded.size());
        /*for (EpistemicDependency ed : expanded) {
            System.out.println(ed);
        }*/

        ArrayList<EpistemicDependency> run1 = AMPVCensor.expandPolicy(policy, tbox, false);

        ArrayList<EpistemicDependency> run2 = AMPVCensor.expandPolicy(policy, tbox, false);

        System.out.println("Run1 size: " + run1.size());
        //System.out.println(run1);
        System.out.println("Run2 size: " + run2.size());
        //System.out.println(run2);

        // Debug
        /*System.out.println("Expanded EDs:");
        for (EpistemicDependency e : expanded) {
            System.out.println(e);
        }*/

        // Asserts
        assertFalse("Expanded policy should not be empty", expanded.isEmpty());

        /*boolean containsPerson = expanded.stream().anyMatch(
                e -> e.getBody().toString().contains("Person(x)")
                        && e.getHead().toString().contains("Employee(x)")
        );
        assertTrue("Expanded policy should contain Person(x) -> Employee(x)", containsPerson);*/
    }

    @Test
    public void printNumberAssertionDB() throws Exception {
        // Load configuration file
        Configuration config = new Configuration("config.ini");
        String dbName = config.dbName;
        Connection conn = new SQLConnection(config).getConnection();

        System.out.println("=== INFO DB: " + dbName + " ===");

        long total = 0;

        List<String> tables = new ArrayList<>();

        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = ?")) {
            ps.setString(1, dbName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) tables.add(rs.getString("TABLE_NAME"));
            }
        }

        System.out.println("TABLE,ROWS");
        for (String table : tables) {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM `" + table + "`")) {

                rs.next();
                long count = rs.getLong(1);
                total += count;

                //System.out.println(table + "," + count);
            }
        }

        System.out.println("\n Total DB assertions = " + total);
    }













}
