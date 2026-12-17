package mpvcensor;

import com.hp.hpl.jena.graph.Node;
import com.hp.hpl.jena.query.Query;
import com.hp.hpl.jena.query.QueryFactory;
import com.hp.hpl.jena.sparql.core.TriplePath;
import com.hp.hpl.jena.sparql.expr.E_NotEquals;
import com.hp.hpl.jena.sparql.syntax.Element;
import com.hp.hpl.jena.sparql.syntax.ElementPathBlock;
import com.hp.hpl.jena.sparql.syntax.ElementVisitorBase;
import com.hp.hpl.jena.sparql.syntax.ElementWalker;
import com.hp.hpl.jena.sparql.syntax.ElementFilter;
import com.hp.hpl.jena.sparql.expr.Expr;

import mpvcensor.fol.*;
import mpvcensor.policy.EpistemicDependency;
import mpvcensor.policy.OntologyConjunctiveQueryWithInequalities;
import org.apache.xerces.util.URI;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLOntology;
import mpvcensor.policy.OntologyConjunctiveQuery;
import mpvcensor.util.OntologyUtils;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import uk.ac.bbk.dcs.obda.model.*;
import uk.ac.bbk.dcs.obda.model.Atom;
import uk.ac.bbk.dcs.obda.model.Constant;
import uk.ac.bbk.dcs.obda.model.Term;
import uk.ac.bbk.dcs.obda.model.Variable;
import uk.ac.bbk.dcs.obda.twrewriting.DatalogQueryServices;
import uk.ac.bbk.dcs.obda.twrewriting.MinimalCQProducer;
import uk.ac.bbk.dcs.obda.twrewriting.TreeWitnessReasonerLite;
import uk.ac.bbk.dcs.obda.twrewriting.TreeWitnessRewriter;
import uk.ac.manchester.cs.owl.explanation.ordering.Tree;

import javax.xml.crypto.Data;
import java.net.URISyntaxException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * CREDITS:
 * Adapted from the tw-rewriter interface by Roman Kontchakov
 * https://titan.dcs.bbk.ac.uk/~roman/tw-rewriting/
 **/

public class TreeWitnessClient {
	private static final IRI queryURI = IRI.create("http://q");
	private static final String DATA_CONSTANT_FAKE_PREFIX = "http://dataconstant.org/";

	private final OWLOntology originalOntology;
	private final OWLOntology rewrittenOntology;

	public TreeWitnessClient(OWLOntology ontology){
		this.originalOntology = ontology;
		try {
			this.rewrittenOntology = OntologyUtils.buildDataPropertyCompatibleTBox(ontology);
			OntologyUtils.prepareTBox(rewrittenOntology, false);
		} catch (OWLOntologyCreationException e) {
			throw new RuntimeException("Failed to build data-property-compatible TBox", e);
		}

	}
	public Map<OntologyConjunctiveQuery, Substitution> rewriteQuery(String sparql, boolean importQueryPrefixesFromOntology, boolean rewriteDataProperties) throws PredicateAtom.PredicateArityException, mpvcensor.fol.Term.TermTypeException, URISyntaxException {
		OWLOntology ontology = rewriteDataProperties ? rewrittenOntology : originalOntology;

		if (importQueryPrefixesFromOntology) {
			String sparqlPrefixes = String.join("\n", OntologyUtils.getStringPrefixes(ontology, "PREFIX %s <%s>"));
			sparql = sparqlPrefixes + "\n\n" + sparql;
		}

		if(!rewriteDataProperties){
			return rewriteQueryInternal(sparql, ontology);
		}

		// CASE: data properties need to be rewritten
		// Extract data constants directly from the SPARQL string
		Map<String, DataConstant> dataConstantMapping = extractDataConstantMapping(sparql);
		if(dataConstantMapping.isEmpty()){
			return rewriteQueryInternal(sparql, ontology); // nothing to mask
		}

		// Mask the constants with fresh new variables
		String maskedSpaqrl = maskDataConstants(sparql, dataConstantMapping);
		//System.out.println("MASKED SPARQL: " + maskedSpaqrl);

		// Rewrite the masked SPARQL query
		Map<OntologyConjunctiveQuery, Substitution> rewritten = rewriteQueryInternal(maskedSpaqrl, ontology);

		// Restore the data constants in each rewriting
		Map<OntologyConjunctiveQuery, Substitution> result = new HashMap<>();
		for(Map.Entry<OntologyConjunctiveQuery, Substitution> entry : rewritten.entrySet()){
			OntologyConjunctiveQuery restoredCQ = restoreDataConstants(entry.getKey(), dataConstantMapping);
			result.put(restoredCQ, entry.getValue());
		}
		return result;

	}
	
	private Map<OntologyConjunctiveQuery, Substitution> rewriteQueryInternal(String sparql, OWLOntology ontology) throws mpvcensor.fol.Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
		//System.out.println("REWRITE QUERY > sparql :" + sparql);
		TreeWitnessRewriter twr = new TreeWitnessRewriter();
		Ontology twOntology = new Ontology(ontology);
		twr.setTBox(twOntology);
		CQCUtilities.reasoner = twr.getReasoner();

		List<String> originalHeadVariables = new ArrayList<>();
		CQIE cqie = buildQuery(sparql, twr.getReasoner(), originalHeadVariables);
		//System.out.println("cqie :" + cqie);
		//System.out.println("originalHeadVariables :" + originalHeadVariables);

		DatalogProgram dp = new DatalogProgram();
		dp.appendRule(cqie);
		DatalogProgram nr = (DatalogProgram) twr.rewrite(dp);
		//System.out.println("Datalog Program: " + nr);
		List<CQIE> qp = new LinkedList<>();
		
		for (CQIE q : nr.getRules()) {
			if (q.getHead().getPredicate().getName().equals(queryURI)) {
				qp.add(q);
			}
		}
		
		// Remove redundant queries
		Iterator<CQIE> iterator = qp.iterator();
		while (iterator.hasNext()) {
			CQIE cq = iterator.next();
			for (CQIE q2 : qp) {
				if (cq != q2 && subsumedBy(twr.getReasoner(), cq, q2)) {
					iterator.remove();
					break;
				}
			}
		}
		
		for (CQIE q : qp) {
			for (Atom a : q.getBody()) {
				IRI extName = IRI.create(a.getPredicate().getName().toString() + "_EXT");
				Predicate ext = OBDADataFactory.getInstance().getPredicate(extName, a.getArity(), null);
				List<CQIE> rules = nr.getRules(ext);
				if (!rules.isEmpty()) {
					a.getPredicate().setName(extName);
				}
			}
		}
		
		DatalogProgram dp2 = new DatalogProgram();
		dp2.appendRule(qp);
		DatalogProgram output = DatalogQueryServices.plugInDefinitions(dp2, nr);
		//System.out.println("#rewritten queries: " + output.getRules().size());
		
		Map<OntologyConjunctiveQuery, Substitution> result = new HashMap<>();
		for (CQIE qr : output.getRules()) {
			//System.out.println("rewritten queries > qr: " + qr);
			if(qr.toString().contains(OntologyUtils.INVERSE_AUX_SUFFIX)) continue;

			/* mapping<original_head_variable, rewritten_variable> to restore original naming after the rewriting step
			* since positions do not change, they can be matched based on it */
			Map<mpvcensor.fol.Variable, mpvcensor.fol.Term> mapping = new HashMap<>();
			List<Term> rewrittenHeadTerms = qr.getHead().getTerms();
			for (int i = 0; i < originalHeadVariables.size(); i++) {
				mpvcensor.fol.Variable originalVar = new mpvcensor.fol.Variable(originalHeadVariables.get(i));
				mpvcensor.fol.Term rewrittenTerm = convertTermList(List.of(rewrittenHeadTerms.get(i))).get(0);
				mapping.put(originalVar, rewrittenTerm);
			}
			//System.out.println("variables mapping: " + mapping);
			Substitution substitution = new Substitution(mapping);

			List<OntologyPredicateAtom> atoms = new ArrayList<>();
			//int i= 0;
			for (Atom twAtom : qr.getBody()) {

				String predicateName = twAtom.getPredicate().getName().toString();

				if (predicateName.equals("http://EQ")) {
					List<Term> terms = twAtom.getTerms();
					if (terms.size() == 2 && terms.get(0).equals(terms.get(1))) {
						continue; // it deletes only EQ(a,a)
					}
				}

				//System.out.println("rewritten atom #"+ i + ": " + twAtom);
				atoms.add(new OntologyPredicateAtom(
						predicateName,
						convertTermList(twAtom.getTerms()),
						ontology
				));
				//i++;

			}

			OntologyConjunctiveQuery finalOntologyCQ = new OntologyConjunctiveQuery(
					atoms,
					convertTermList(qr.getHead().getTerms()).stream()
							.filter(t -> t instanceof mpvcensor.fol.Variable)
							.map(t->(mpvcensor.fol.Variable)t)
							.distinct() // add to address the case in which [x,y] -> [y,y] -.distinct-> [y]
							.collect(Collectors.toList())
			);
			//System.out.println("finalOntologyCQ: " + finalOntologyCQ);

			result.put(finalOntologyCQ, substitution);
		}
		return result;
	}
	
	private static List<mpvcensor.fol.Term> convertTermList(List<Term> twTerms) {
		List<mpvcensor.fol.Term> terms = new ArrayList<>();
		for (Term twTerm : twTerms) {
			if (twTerm instanceof Constant) {
				terms.add(new ObjectConstant(twTerm.toString()));
			}
			else {
				terms.add(new mpvcensor.fol.Variable(twTerm.toString()));
			}
		}
		return terms;
	}
	
	private static boolean subsumedBy(TreeWitnessReasonerLite twr, CQIE cq, CQIE q2) {
		Iterator<Atom> atomIterator = q2.getBody().iterator();
		
		boolean found;
		do {
			if (!atomIterator.hasNext()) {
				return true;
			}
			
			Atom q2a = atomIterator.next();
			found = false;
			for (Atom cqa : cq.getBody()) {
				if (twr.isMoreSpecific(cqa, q2a)) {
					found = true;
					break;
				}
			}
		} while (found);
		
		return false;
	}
	
	private static CQIE buildQuery(String queryString, final TreeWitnessReasonerLite reasoner, List<String> originalHeadVariables) {
		Query queryObject = QueryFactory.create(queryString);
		if (queryObject.getQueryType() != 111) {
			System.out.println("treewitness/ERROR: NOT A SELECT QUERY");
		}
		
		Element qp = queryObject.getQueryPattern();
		final MinimalCQProducer body = new MinimalCQProducer(reasoner);
		ElementVisitorBase elementVisitor = new ElementVisitorBase() {
			public void visit(ElementPathBlock el) {
				Atom a;
				for(ListIterator<TriplePath> iterator = el.getPattern().iterator(); iterator.hasNext(); body.add(a)) {
					TriplePath triplePath = iterator.next();
					a = null;
					
					try {
						String ps = triplePath.getPredicate().getURI();
						if (!ps.equals("http://www.w3.org/1999/02/22-rdf-syntax-ns#type")) {
							String psi = reasoner.getNamedInverse(ps);
							if (psi == null) {
								a = new Atom(IRI.create(ps), getTerm(triplePath.getSubject()), getTerm(triplePath.getObject()));
							} else {
								a = new Atom(IRI.create(psi), getTerm(triplePath.getObject()), getTerm(triplePath.getSubject()));
							}
						} else {
							a = new Atom(IRI.create(triplePath.getObject().getURI()), getTerm(triplePath.getSubject()));
						}
					} catch (URI.MalformedURIException e) {
						e.printStackTrace();
					}
				}
				
			}

		};
		ElementWalker.walk(qp, elementVisitor);
		List<Term> ans = new LinkedList<>();
		for (String ansv : queryObject.getResultVars()) {
			ans.add(new Variable(ansv));
			originalHeadVariables.add(ansv);
		}
		
		return new CQIE(new Atom(queryURI, ans), body.getAtoms());
	}
	
	private static Term getTerm(Node n) throws URI.MalformedURIException {
		if (n.isVariable()) {
			return new Variable(n.getName());
		} else {
			return n.isURI() ? new Constant(IRI.create(n.getURI())) : null;
		}
	}

	/*
	 * the following methods handle the temporary substitution of data constants with fresh new variables for
	 * handling the TreeWitness rewriting step
	 */

	/**
	 * It extracts data constants from the SPARQL string and it maps them
	 * to fresh new object constants
	 * Ex: "17"^^xsd:integer -> http://dataconstant.org/integer/17
	 * */
	private static Map<String, DataConstant> extractDataConstantMapping(String sparql) {
		Map<String, DataConstant> mapping = new LinkedHashMap<>();
		Map<String, String> literalToFakeIRI = new LinkedHashMap<>(); // map DataConstat -> already assigned fresh variable

		java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\"([^\"]*)\"\\^\\^xsd:(\\w+)");
		java.util.regex.Matcher matcher = pattern.matcher(sparql);

		while(matcher.find()){
			String fullLiteral = matcher.group(0); 	//ex: "17"^^xsd:integer
			if(literalToFakeIRI.containsKey(fullLiteral)) continue;

			String value = matcher.group(1); 		//ex: 17
			String xsdType = matcher.group(2); 		//ex: integer

			Datatype datatype = Datatype.getDatatypeFromIRI("xsd:" + xsdType);
			if (datatype == null) continue; // data type not supported

			try{
				DataConstant dc = new DataConstant(value, datatype);
				// fake IRI base on value and type
				String fakeIRI = DATA_CONSTANT_FAKE_PREFIX + xsdType + "/" + value;
				literalToFakeIRI.put(fullLiteral, fakeIRI);
				mapping.put(fakeIRI, dc);
			} catch (Exception e){
				// If type is not recognized, do nothing
			}


		}
		return mapping;
	}

	/**
	 * It substitutes the data constants in the SPARQL QUERY with the fresh object constant
	 * so that TreeWitness can treat the atoms as object properties
	 * Ex: ?x hasage "17"^^xsd:integer -> ?x hasage <http://dataconstant.org/integer/17>
	 * */
	private static String maskDataConstants(String sparql, Map<String, DataConstant> mapping){
		String masked = sparql;
		for(Map.Entry<String, DataConstant> entry : mapping.entrySet()){
			DataConstant dc = entry.getValue();
			String fakeIRI = entry.getKey();
			String literal = dc.toSparql(); // ex: "17"^^xsd:integer
			masked = masked.replace(literal, "<" + fakeIRI + ">");
		}

		return masked;
	}

	/**
	 * It restores the data constants in a OntologyConjunctiveQuery
	 * by applying the inverse substitution (ObjectConstant -> dataConstant) */
	private static OntologyConjunctiveQuery restoreDataConstants(OntologyConjunctiveQuery inferredCQ, Map<String, DataConstant> restoreMap) throws mpvcensor.fol.Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {

		// restore predicate atoms
		Set<OntologyPredicateAtom> newAtoms = new HashSet<>();
		for(OntologyPredicateAtom atom : inferredCQ.getAllPredicateAtoms()){
			List<mpvcensor.fol.Term> newTerms = new ArrayList<>();
			boolean changed = false;
			for(mpvcensor.fol.Term t : atom.getTerms()){
				if(t instanceof ObjectConstant){
					String iri = ((ObjectConstant) t).getIRI();
					if(restoreMap.containsKey(iri)){
						newTerms.add(restoreMap.get(iri));
						changed = true;
						continue;
					}
				}
				newTerms.add(t);
			}
			if(changed){
				// if changes were made to the atom it means that it was a DataProperty, hence the type is always ATTRIBUTE
				newAtoms.add(new OntologyPredicateAtom(atom.getPredicateIRI(), newTerms, OntologyPredicateAtom.Type.ATTRIBUTE));
			} else {
				newAtoms.add(atom);
			}
		}

		return new OntologyConjunctiveQuery(newAtoms, inferredCQ.getFreeVariables());
	}

}
