package mpvcensor.parser;

import mpvcensor.policy.OntologyConjunctiveQueryWithInequalities;
import org.semanticweb.owlapi.model.OWLOntology;
import mpvcensor.Logger;
import mpvcensor.fol.*;
import mpvcensor.fol.ObjectConstant;
import mpvcensor.fol.PredicateAtom.PredicateArityException;
import mpvcensor.fol.Term.TermTypeException;
import mpvcensor.policy.ConjunctiveQuery;
import mpvcensor.policy.OntologyConjunctiveQuery;
import mpvcensor.fol.OntologyPredicateAtom;
import mpvcensor.util.OntologyUtils;
import mpvcensor.util.Utils;

import java.net.URISyntaxException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static mpvcensor.fol.OntologyPredicateAtom.Type.*;
import static mpvcensor.util.OntologyUtils.*;
import static mpvcensor.fol.Datatype.*;

public class DatalogBCQParser extends BCQParser {
	
	private static final Map<Datatype, String> DATA_CONSTANT_PATTERNS = new HashMap<Datatype, String>() {{
		put(XSD_INTEGER, "[-+]?\\d+");
		put(XSD_DECIMAL, "\\d+\\.\\d+");
		put(XSD_BOOLEAN, "(true|false)");
		put(XSD_STRING, STRING_PATTERN);
	}};
	
	private static final String MASTRO_INEQUALITY_PREDICATE = "_not_equal";
	private static final String IRI_PATTERN = "\\b[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s<>\"]+\\b";
	private static final String OBJECT_CONSTANT_PATTERN = String.format("<(%s)>", IRI_PATTERN);
	private static final String DATA_CONSTANT_PATTERN = String.join("|", DATA_CONSTANT_PATTERNS.values());
	private static final String VARIABLE_PATTERN = "_|[a-zA-Z]\\w*";
	private static final String CONSTANT_PATTERN = String.format("(?:%s|%s)", OBJECT_CONSTANT_PATTERN, DATA_CONSTANT_PATTERN);
	private static final String TERM_PATTERN = String.format("(?:%s|%s)", CONSTANT_PATTERN, VARIABLE_PATTERN);
	private static final String GREATER_THAN_PATTERN = String.format("(%s) *> *(%s)", TERM_PATTERN, TERM_PATTERN);
	private static final String GREATER_OR_EQUAL_PATTERN = String.format("(%s) *>= *(%s)", TERM_PATTERN, TERM_PATTERN);
	private static final String LESS_THAN_PATTERN = String.format("(%s) *< *(%s)", TERM_PATTERN, TERM_PATTERN);
	private static final String LESS_OR_EQUAL_PATTERN = String.format("(%s) *<= *(%s)", TERM_PATTERN, TERM_PATTERN);
	/* old version
	private static final String STRICT_INEQUALITY_PATTERN = String.format("(?:%s *\\( *(\\w+) *, *(\\w+) *\\)|not *\\( *(\\w+) *= *(\\w+) *\\)|(\\w+) *[!\\\\]= *(\\w+))", MASTRO_INEQUALITY_PREDICATE);*/
	private static final String STRICT_INEQUALITY_PATTERN = String.format("(?:%s *\\( *(%s) *, *(%s) *\\)|not *\\( *(%s) *= *(%s) *\\)|(%s) *[!\\\\]= *(%s))", MASTRO_INEQUALITY_PREDICATE, TERM_PATTERN, TERM_PATTERN, TERM_PATTERN, TERM_PATTERN, TERM_PATTERN, TERM_PATTERN);
	private static final String EQUALITY_PATTERN = String.format("(%s) *= *(%s)", TERM_PATTERN, TERM_PATTERN);
	private static final String TERMS_SEPARATOR_PATTERN = " *, *";
	private static final String PREDICATE_ATOM_PATTERN = String.format("((?!%s)[^\\s,()]+) *\\( *(%s(?:%s%s)*) *\\)", MASTRO_INEQUALITY_PREDICATE, TERM_PATTERN, TERMS_SEPARATOR_PATTERN, TERM_PATTERN);
	private static final String ATOM_PATTERN = String.format("(?:%s|%s|%s|%s|%s|%s)", PREDICATE_ATOM_PATTERN, STRICT_INEQUALITY_PATTERN, GREATER_THAN_PATTERN, GREATER_OR_EQUAL_PATTERN, LESS_THAN_PATTERN, LESS_OR_EQUAL_PATTERN);
	private static final String CQ_PATTERN = String.format("[Qq] *\\( *(?<variables>%s(?: *, *%s)*)?\\) *:- *(?<atoms>%s(?: *, *%s)*)? *\\.", TERM_PATTERN, TERM_PATTERN, ATOM_PATTERN, ATOM_PATTERN);
	
	public DatalogBCQParser() { super(); }
	public DatalogBCQParser(OWLOntology ontology) { super(ontology); }

	@Override
	public OntologyConjunctiveQueryWithInequalities OntologyConjunctiveQueryWithInequalities(String datalogClause) throws ParserException, TermTypeException {
		if (ontology == null) throw new ParserException("No ontology available. " +
				"The string cannot be parsed as OntologyConjunctiveQuery.");
		Matcher matcher = Pattern.compile("^ *" + CQ_PATTERN + " *$").matcher(datalogClause);
		if (!matcher.find()) {
			Logger.warn("^ *" + CQ_PATTERN + " *$");
			throw new ParserException("query", datalogClause);
		}

		ArrayList<Variable> freeVariables = new ArrayList<>();
		if (matcher.group("variables") != null) {
			for (String s : matcher.group(1).split(" *, *(?![^(]*\\))")) {
				Variable v = new Variable(s);
				if (!freeVariables.contains(v)) freeVariables.add(v);
			}
		}

		Set<Atom> atoms = new HashSet<>();
		Set<ComparisonAtom> comparisonAtoms = new HashSet<>();
		if (matcher.group("atoms") == null) atoms.add(new False());
		else {
			// split by comma and iterate over atoms
			for (String s : matcher.group("atoms").split(" *, *(?!(?:[^(]|\\([^()]*\\))*\\))")) {
				if (canBeParsedAs(s, OntologyPredicateAtom.class)) atoms.add(OntologyPredicateAtom(s));
				else if (canBeParsedAs(s, GreaterThanAtom.class)) comparisonAtoms.add(GreaterThanAtom(s));
				else if (canBeParsedAs(s, GreaterThanOrEqualAtom.class)) comparisonAtoms.add(GreaterThanOrEqualAtom(s));
				else if (canBeParsedAs(s, LessThanAtom.class)) comparisonAtoms.add(LessThanAtom(s));
				else if (canBeParsedAs(s, LessThanOrEqualAtom.class)) comparisonAtoms.add(LessThanOrEqualAtom(s));
				else if (canBeParsedAs(s, StrictInequality.class)) comparisonAtoms.add(StrictInequality(s));
				else
					throw new RuntimeException("String '" + s + "' cant be parsed neither as ontology predicate atom nor as inequality.");
			}
		}
		return new OntologyConjunctiveQueryWithInequalities(atoms, freeVariables, comparisonAtoms);
	}

	@Override
	public OntologyConjunctiveQuery OntologyConjunctiveQuery(String datalogClause) throws ParserException, TermTypeException {
		if (ontology == null) throw new ParserException("No ontology available. " +
				"The string cannot be parsed as OntologyConjunctiveQuery.");
		Matcher matcher = Pattern.compile("^ *" + CQ_PATTERN + " *$").matcher(datalogClause);
		if (!matcher.find()) {
			Logger.warn("^ *" + CQ_PATTERN + " *$");
			throw new ParserException("query", datalogClause);
		}
		
		ArrayList<Variable> freeVariables = new ArrayList<>();
		if (matcher.group("variables") != null) {
			for (String s : matcher.group(1).split(" *, *(?![^(]*\\))")) {
				Variable v = new Variable(s);
				if (!freeVariables.contains(v)) freeVariables.add(v);
			}
		}
		
		Set<Atom> atoms = new HashSet<>();
		if (matcher.group("atoms") == null) atoms.add(new False());
		else {
			// split by comma and iterate over atoms
			for (String s : matcher.group("atoms").split(" *, *(?!(?:[^(]|\\([^()]*\\))*\\))")) {
				if (canBeParsedAs(s, OntologyPredicateAtom.class)) atoms.add(OntologyPredicateAtom(s));
				else if (canBeParsedAs(s, GreaterThanAtom.class)) atoms.add(GreaterThanAtom(s));
				else if (canBeParsedAs(s, GreaterThanOrEqualAtom.class)) atoms.add(GreaterThanOrEqualAtom(s));
				else if (canBeParsedAs(s, LessThanAtom.class)) atoms.add(LessThanAtom(s));
				else if (canBeParsedAs(s, LessThanOrEqualAtom.class)) atoms.add(LessThanOrEqualAtom(s));
				else if (canBeParsedAs(s, StrictInequality.class)) atoms.add(StrictInequality(s));
				else
					throw new RuntimeException("String '" + s + "' cant be parsed neither as ontology predicate atom nor as inequality.");
			}
		}
		return new OntologyConjunctiveQuery(atoms, freeVariables);
	}
	
	@Override
	public ConjunctiveQuery ConjunctiveQuery(String datalogClause) throws ParserException {
		Matcher matcher = Pattern.compile("^ *" + CQ_PATTERN + " *$").matcher(datalogClause);
		if (!matcher.find())
			throw new ParserException("query", datalogClause);
		
		Set<Atom> atoms = new HashSet<>();
		// split by comma and iterate over atoms
		for (String s : matcher.group(1).split(" *, *(?![^(]*\\))")) {
			if (canBeParsedAs(s, PredicateAtom.class))         atoms.add(PredicateAtom(s));
			else if (canBeParsedAs(s, GreaterThanAtom.class)) atoms.add(GreaterThanAtom(s));
			else if (canBeParsedAs(s, GreaterThanOrEqualAtom.class)) atoms.add(GreaterThanOrEqualAtom(s));
			else if (canBeParsedAs(s, LessThanAtom.class)) atoms.add(LessThanAtom(s));
			else if (canBeParsedAs(s, LessThanOrEqualAtom.class)) atoms.add(LessThanOrEqualAtom(s));
			else if (canBeParsedAs(s, StrictInequality.class)) atoms.add(StrictInequality(s));
			else throw new RuntimeException("String '" + s + "' cant be parsed neither as predicate atom nor as inequality.");
		}
		return new ConjunctiveQuery(atoms, new ArrayList<>());
	}
	
	@Override
	public OntologyPredicateAtom OntologyPredicateAtom(String datalogSource) throws ParserException {
		if (ontology == null) throw new ParserException("No ontology available. The string cannot be parsed as OntologyPredicateAtom.");
		PredicateAtom atom = PredicateAtom(explicitIRIPrefix(datalogSource, ontology));
		
		String predicateIRI = atom.getPredicateIdentifier();
		if (!OntologyUtils.isValidIRI(predicateIRI) && !predicateIRI.contains(":")) {
			Logger.warn("Following IRI don't match the standard pattern: " + predicateIRI);
		}
		
		OntologyPredicateAtom.Type atomType = OntologyPredicateAtom.getType(predicateIRI, ontology);
		if (atomType != CONCEPT && atomType != ROLE && atomType != ATTRIBUTE){
			throw new ParserException("No element can be found in the given ontology for the following predicate: " + predicateIRI);
		}
		else {
			try {
				return new OntologyPredicateAtom(predicateIRI, atom.getTerms(), atomType);
			}
			catch (URISyntaxException | PredicateArityException | TermTypeException e) {
				throw new ParserException(e.toString());
			}
		}
	}
	
	@Override
	public PredicateAtom PredicateAtom(String datalogSource) throws ParserException {
		Matcher datalogMatcher = Pattern.compile("^ *" + PREDICATE_ATOM_PATTERN + " *$").matcher(datalogSource);
		if (!datalogMatcher.matches()) {
			throw new ParserException("predicate atom", datalogSource);
		}
		String predicateName = datalogMatcher.group(1);
		List<Term> terms = new ArrayList<>();
		for (String s : datalogMatcher.group(2).split(TERMS_SEPARATOR_PATTERN)) {
			terms.add(Term(s));
		}
		return new PredicateAtom(predicateName, terms);
	}
	
	@Override
	public GreaterThanAtom GreaterThanAtom(String source) throws ParserException {
		Pattern pattern = Pattern.compile("^ *" + GREATER_THAN_PATTERN + " *$");
		Matcher matcher = pattern.matcher(source);
		if (matcher.find()) {
			String left  = Utils.coalesce(matcher.group(1), matcher.group(3), matcher.group(5));
			String right = Utils.coalesce(matcher.group(2), matcher.group(4), matcher.group(6));
			
			return new GreaterThanAtom(Term(left), Term(right));
		} else {
			throw new ParserException(source);
		}
	}
	
	@Override
	public GreaterThanOrEqualAtom GreaterThanOrEqualAtom(String source) throws ParserException {
		Pattern pattern = Pattern.compile("^ *" + GREATER_OR_EQUAL_PATTERN + " *$");
		Matcher matcher = pattern.matcher(source);
		if (matcher.find()) {
			String left  = Utils.coalesce(matcher.group(1), matcher.group(3), matcher.group(5));
			String right = Utils.coalesce(matcher.group(2), matcher.group(4), matcher.group(6));
			
			return new GreaterThanOrEqualAtom(Term(left), Term(right));
		} else {
			throw new ParserException(source);
		}
	}
	
	@Override
	public LessThanAtom LessThanAtom(String source)  throws ParserException {
		Pattern pattern = Pattern.compile("^ *" + LESS_THAN_PATTERN + " *$");
		Matcher matcher = pattern.matcher(source);
		if (matcher.find()) {
			String left  = Utils.coalesce(matcher.group(1), matcher.group(3), matcher.group(5));
			String right = Utils.coalesce(matcher.group(2), matcher.group(4), matcher.group(6));
			
			return new LessThanAtom(Term(left), Term(right));
		} else {
			throw new ParserException(source);
		}
	}
	
	@Override
	public LessThanOrEqualAtom LessThanOrEqualAtom(String source) throws ParserException {
		Pattern pattern = Pattern.compile("^ *" + LESS_OR_EQUAL_PATTERN + " *$");
		Matcher matcher = pattern.matcher(source);
		if (matcher.find()) {
			String left  = Utils.coalesce(matcher.group(1), matcher.group(3), matcher.group(5));
			String right = Utils.coalesce(matcher.group(2), matcher.group(4), matcher.group(6));
			
			return new LessThanOrEqualAtom(Term(left), Term(right));
		} else {
			throw new ParserException(source);
		}
	}
	
	@Override
	public StrictInequality StrictInequality(String source) throws ParserException {
		// local regex with named groups
		String localPattern = String.format(
				"^ *(?:" +
						"%s *\\( *(?<left1>%s) *, *(?<right1>%s) *\\)" +     // _not_equal(x, y)
						"|not *\\( *(?<left2>%s) *= *(?<right2>%s) *\\)" +    // not(x = y)
						"|(?<left3>%s) *[!\\\\]= *(?<right3>%s)" +            // x != y
						") *$",
				MASTRO_INEQUALITY_PREDICATE,
				TERM_PATTERN, TERM_PATTERN,
				TERM_PATTERN, TERM_PATTERN,
				TERM_PATTERN, TERM_PATTERN
		);
		Matcher matcher = Pattern.compile(localPattern).matcher(source);
		if (matcher.find()) {
			String left  = Utils.coalesce(matcher.group("left1"), matcher.group("left2"), matcher.group("left3"));
			String right = Utils.coalesce(matcher.group("right1"), matcher.group("right2"), matcher.group("right3"));
			return new StrictInequality(Term(left), Term(right));
		} else {
			throw new ParserException(source);
		}
	}
	
	@Override
	public Equality Equality(String source) throws ParserException {
		Pattern pattern = Pattern.compile("^ *" + EQUALITY_PATTERN + " *$");
		Matcher matcher = pattern.matcher(source);
		if (matcher.find()) {
			String left  = matcher.group(1);
			String right = matcher.group(5);
			return new Equality(Term(left), Term(right));
		} else {
			throw new ParserException(source);
		}
	}
	
	@Override
	public DataConstant DataConstant(String datalogConstant) throws ParserException {
		for (Map.Entry<Datatype, String> entry : DATA_CONSTANT_PATTERNS.entrySet()) {
			Datatype datatype = entry.getKey();
			String value = Utils.getFirstMatchingGroup(entry.getValue(), datalogConstant);
			if (value != null) {
				if (datatype.equals(XSD_STRING)) {
					value = Utils.unescape(value, datalogConstant.substring(0,1));
				}
				try {
					return new DataConstant(value, datatype);
				} catch (DataConstant.DatatypeNoMatchException e) {
					throw new ParserException(e);
				}
			}
		}
		throw new ParserException(datalogConstant + " is not a valid data constant.");
	}
	
	@Override
	public ObjectConstant ObjectConstant(String datalogConstant) throws ParserException {
		String iri = Utils.getFirstMatchingGroup(OBJECT_CONSTANT_PATTERN, datalogConstant);
		if(OntologyUtils.isValidIRI(iri)) return new ObjectConstant(iri);
		throw new ParserException(iri + " is not a valid object constant.");
	}
	
	/**
	 * This method converts a string representing a datalog CQ into a datalog BCQ.
	 * In other words, it removes the distinguished variables (which are now considered
	 * existentially quantified).<br>Example:
	 * <ul>
	 *  <li> input:  {@code Q(x,y) :- C(x), R(x,y) .}
	 *  <li> output: {@code Q() :- C(x), R(x,y) .}
	 * </ul>
	 * @param datalogCQString the CQ string to convert.
	 * @return A new string without any variable in the query's head.
	 */
	public static String toDatalogBCQ(String datalogCQString) {
		String result = datalogCQString.replaceAll("^(Q *\\()[^()]*(?=\\) *:-)","$1");
		return result;
	}
	
	@Override
	public Variable Variable(String variableString) throws ParserException {
		Matcher matcher = Pattern.compile(VARIABLE_PATTERN).matcher(variableString);
		if (!matcher.matches())
			throw new ParserException("\"" + variableString + "\" is not a valid name for a variable.");
		return new Variable(matcher.group(0));
	}
}
