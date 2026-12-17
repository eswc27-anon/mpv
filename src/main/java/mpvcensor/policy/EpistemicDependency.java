package mpvcensor.policy;

import com.hp.hpl.jena.sparql.core.Var;
import jdk.dynalink.linker.ConversionComparator;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.*;
import mpvcensor.fol.*;

import java.net.URISyntaxException;
import java.util.*;
import java.util.stream.Collectors;

import mpvcensor.util.Utils;
import uk.ac.manchester.cs.owl.owlapi.*;

import static mpvcensor.util.Utils.setIntersection;
import static mpvcensor.util.Utils.unbindList;

public class EpistemicDependency implements Cloneable{
    protected OntologyConjunctiveQuery body;
    protected OntologyConjunctiveQuery head;
    protected ArrayList<Variable> universallyQuantifiedVariables; //unbind
    public static String IND_AUX_PRED_NAME = "IndAux";

    public EpistemicDependency(OntologyConjunctiveQuery body, OntologyConjunctiveQuery head, ArrayList<Variable> universallyQuantifiedVariables){
        checkArgumentsValidity(body, head, universallyQuantifiedVariables);
        checkComparisonAtomsSafety(body);
        this.body = body;
        this.head = head;
        this.universallyQuantifiedVariables = universallyQuantifiedVariables;
        this.universallyQuantifiedVariables = universallyQuantifiedVariables;
        checkVariablesTypeConsistencyAcrossED();
    }

    /**
     * It verifies that every variable has a type (OBJECT/DATA) coherent in both the body and the head.
     * @throws RuntimeException if a variable appears with different types across the epistemic dependency.
     * */
    private void checkVariablesTypeConsistencyAcrossED(){
        Set<Term> objectTerms = new HashSet<>();
        Set<Term> dataTerms = new HashSet<>();

        // take terms from the BODY
        for(OntologyPredicateAtom a: body.getAllPredicateAtoms()){
            a.getTerms().forEach(t -> {if (t.getType() ==  Term.Type.OBJECT) objectTerms.add(t);});
            a.getTerms().forEach(t -> {if (t.getType() ==  Term.Type.DATA) dataTerms.add(t);});
        }

        // take terms from the HEAD
        for(OntologyPredicateAtom a: head.getAllPredicateAtoms()){
            a.getTerms().forEach(t -> {if (t.getType() ==  Term.Type.OBJECT) objectTerms.add(t);});
            a.getTerms().forEach(t -> {if (t.getType() ==  Term.Type.DATA) dataTerms.add(t);});
        }

        // undistinguished non-shared variables may appear both in data and object position
        Set<Term> intersection = objectTerms.stream()
                .filter(t -> !(t instanceof Variable && ((Variable) t).isUndistinguishedNonShared()))
                .filter(objTerm -> dataTerms.stream().anyMatch(dataTerm -> sameTermByName(objTerm, dataTerm)))
                .collect(Collectors.toSet());

        /*System.out.println("The following terms appear both in OBJECT and DATA position: " + intersection
                + "\nBody: " + body
                + "\nHead: " + head
                + "\nobjectTerms: " + objectTerms
                + "\ndataTerms: " + dataTerms);*/

        if(! intersection.isEmpty()){
            throw new RuntimeException("Inconsistent variable types across the ED's body and head. "
                    +"The following terms appear both in OBJECT and DATA position: " + intersection
                    + "\nBody: " + body
                    + "\nHead: " + head);
        }
    }

    private static boolean sameTermByName(Term a, Term b){
        if(a instanceof Variable && b instanceof Variable){
            return ((Variable) a).getName().equals(((Variable) b).getName());
        }
        return a.equals(b);
    }

    /**
     * It verifies the safeness of body comparison atoms.
     * An ed is safe if and only if every variable that appears in a comparison atoms:
     * <li> is quantified universally</li>
     * <li> it appears in at least one positive predicate atom of the body.</li>
     *
     *  @throws IllegalArgumentException if the ed is not safe
     *  */
    private void checkComparisonAtomsSafety(OntologyConjunctiveQuery body) {
        // variables that appear in positive atoms
        Set<String> anchoredVariables = new HashSet<>();
        for(OntologyPredicateAtom atom: body.getAllPredicateAtoms()){
            for(Term t: atom.getTerms()){
                if (t instanceof Variable){
                    anchoredVariables.add(((Variable) t).getName());
                }
            }
        }

        // universally quantified variables
        Set<String> freeVarsNames = body.getFreeVariables().stream().map(Variable::getName).collect(Collectors.toSet());

        // check every variable in the comparison atoms
        for(InequalityAtom ca: body.getInequalities()){
            for(Term t: ca.getTerms()){
                if(!(t instanceof Variable)) continue; //constants are always ok
                String varName = ((Variable) t).getName();
                // condition #1: variable must be universally quantified
                if(! freeVarsNames.contains(varName)){
                    throw new IllegalArgumentException("Unsafe ED: variable '" + varName + "' in comparison atom '"
                    + ca + "' is not universally quantified.");
                }
                // condition #2: variable must appear in at least one positive atom of the body
                if(! anchoredVariables.contains(varName)){
                    throw new IllegalArgumentException("Unsafe ED: variable '" + varName + "' in comparison atom '"
                            + ca + "' does not appear in any positive predicate atom of the body.");
                }

            }
        }
    }

    private void checkArgumentsValidity(ConjunctiveQuery body, ConjunctiveQuery head, ArrayList<Variable> universallyQuantifiedVariables) {
        if (universallyQuantifiedVariables.equals(body.getFreeVariables()) && universallyQuantifiedVariables.equals(head.getFreeVariables()) ){
            return;
        }
        else{
            throw new IllegalArgumentException("Please use the same free variables in body and head.");
        }
    }

    public OntologyConjunctiveQuery getBody(){return this.body.clone();}

    public OntologyConjunctiveQuery getHead(){return this.head.clone();}

    public ArrayList<Variable> getUniversallyQuantifiedVariables(){
        ArrayList<Variable> res = new ArrayList<>();
        res.addAll(this.universallyQuantifiedVariables);
        return res;}

    public boolean isFull() {
        if (getUniversallyQuantifiedVariables().containsAll(Utils.unbindArrayList(getHead().getVariables()))) return true;
        return false;
    }

    public boolean isLinear(){
        if(getBody().getAtoms().size() == 1 /*&& getHead().getAtoms().size()<2*/) return true;
        return false;
    }

    public EpistemicDependency createCorrespondingTGD(String ontologyIri) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        OntologyConjunctiveQuery oldHead = getHead();
        OntologyConjunctiveQuery oldBody = getBody();

        //TGD body
        Collection<Atom> atoms = oldBody.getAtoms();
        for (Variable v : oldBody.getFreeVariables()) {
            List<Variable> terms = new ArrayList<>();
            terms.add(v);
            OntologyPredicateAtom ind = new OntologyPredicateAtom(ontologyIri + "#" + IND_AUX_PRED_NAME, terms);
            atoms.add(ind);
        }

        OntologyConjunctiveQuery newBody = new OntologyConjunctiveQuery(atoms, Utils.unbindArrayList(oldBody.getFreeVariables()));
        return new EpistemicDependency(newBody, oldHead, getUniversallyQuantifiedVariables());
    }

    public Map.Entry<EpistemicDependency, Map<String, mpvcensor.fol.Term>> createCorrespondingTGDMap(String ontologyIri) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        OntologyConjunctiveQuery oldHead = getHead();
        OntologyConjunctiveQuery oldBody = getBody();

        Map<String, mpvcensor.fol.Term> conversionMapping = new LinkedHashMap<>();

        // BODY CONVERSION
        //  convert predicate atoms: data property -> fake object property
        Collection<Atom> newBodyatoms = convertPredicateAtoms(oldBody.getAllPredicateAtoms(), conversionMapping);
        //  convert comparison atoms: DATA -> OBJECT
        Set<ComparisonAtom> newBodyComparisons = convertComparisonAtoms(oldBody.getInequalities(), conversionMapping);
        //  add IndAux for every free variable (they are now all object)
        ArrayList<Variable> newBodyFreeVars = convertFreeVariables(oldBody.getFreeVariables(), conversionMapping);
        addIndAuxAtoms(newBodyFreeVars, ontologyIri, newBodyatoms);

        Set<Atom> allBodyAtoms = new HashSet<>(newBodyatoms);
        allBodyAtoms.addAll(newBodyComparisons);
        OntologyConjunctiveQuery newBody = new OntologyConjunctiveQuery(allBodyAtoms, newBodyFreeVars);
        //System.out.println("Corresponding TGD new body: " + newBody);

        // HEAD CONVERSION
        Collection<Atom> newHeadAtoms = convertPredicateAtoms(oldHead.getAllPredicateAtoms(), conversionMapping);
        Set<ComparisonAtom> newHeadComparisons = convertComparisonAtoms(oldHead.getInequalities(), conversionMapping);
        ArrayList<Variable> newHeadFreeVars = convertFreeVariables(oldHead.getFreeVariables(), conversionMapping);
        Set<Atom> allHeadAtoms = new HashSet<>(newHeadAtoms);
        allHeadAtoms.addAll(newHeadComparisons);
        OntologyConjunctiveQuery newHead = new OntologyConjunctiveQuery(allHeadAtoms, newHeadFreeVars);

        EpistemicDependency tgd = new EpistemicDependency(newBody, newHead, newHeadFreeVars);
        //System.out.println("Corresponding TGD: " + tgd);
        //System.out.println("Conversion mapping: " + conversionMapping);
        return Map.entry(tgd, conversionMapping);
    }

    /**
     * It converts data properties into object properties: the second term is converted into an OBJECT
     * term (either variable or constant)
     * */
    private static Collection<Atom> convertPredicateAtoms(Set<OntologyPredicateAtom> originalAtoms, Map<String, mpvcensor.fol.Term> conversionMapping) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        Collection<Atom> result = new HashSet<>();
        for(OntologyPredicateAtom atom: originalAtoms){
            if(atom.getType() == OntologyPredicateAtom.Type.ATTRIBUTE){
                List<mpvcensor.fol.Term> newTerms = new ArrayList<>();
                newTerms.add(atom.getTerm(0)); // first term
                newTerms.add(converDataTerm(atom.getTerm(1), conversionMapping)); // second term: DATA -> OBJECT
                // recreate the atom as a ROLE
                result.add(new OntologyPredicateAtom(atom.getPredicateIRI(), newTerms, OntologyPredicateAtom.Type.ROLE));
            } else {
                result.add(atom);
            }
        }
        return result;
    }

    /**
     * It converts comparison atoms: if there is a data variable (constant), it is
     * converted into an object variable (constant)
     * */
    private static Set<ComparisonAtom> convertComparisonAtoms(Set<InequalityAtom> originalComparisons, Map<String, mpvcensor.fol.Term> conversionMapping) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        Set<ComparisonAtom> result = new HashSet<>();
        for(ComparisonAtom ca: originalComparisons){
            List<mpvcensor.fol.Term> newTerms = new ArrayList<>();
            for(Term t: ca.getTerms()){
                if (t.getType() == mpvcensor.fol.Term.Type.DATA) newTerms.add(converDataTerm(t, conversionMapping));
                else newTerms.add(t);
            }
           result.add(ca.cloneWithTerms(newTerms));
        }
        return result;
    }

    /**
     * It converts free variables: if there is a data variable, it is
     * converted into an object variable
     * */
    private static ArrayList<Variable> convertFreeVariables(ArrayList<Variable> freeVariables, Map<String, mpvcensor.fol.Term> conversionMapping) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        ArrayList<Variable> result = new ArrayList<>();
        for(Variable v: freeVariables){
            if(v.getType() == mpvcensor.fol.Term.Type.DATA){
                conversionMapping.putIfAbsent(v.getName(), v); // save the original
                Variable newV = new Variable(v.getName());
                newV.setType(Term.Type.OBJECT);
                result.add(newV); // new variable OBJECT
            } else {
                result.add(v);
            }
        }
        return result;
    }

    /**
     * It adds IndAux(v) for every free variable
     * */
    private static void addIndAuxAtoms(ArrayList<Variable> freeVars, String ontologyIri, Collection<Atom> atoms) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        for (Variable v : freeVars) {
            List<Variable> terms = new ArrayList<>();
            terms.add(v);
            OntologyPredicateAtom ind = new OntologyPredicateAtom(ontologyIri + "#" + IND_AUX_PRED_NAME, terms);
            atoms.add(ind);
        }
    }

    /**
     * It converts a single DATA term in OBJECT term:
     * <li> DATA variable → OBJECT variable with the same name </li>
     * <li> DataConstant → ObjectConstant with fake IRI </li>
     * It also updateds the retroconversion mapping.
     */
    private static Term converDataTerm(Term t, Map<String, Term> conversionMapping){
        if (t instanceof DataConstant){
            DataConstant dc = (DataConstant) t;
            String fakeIRI = "http://dataconstant.org/" + dc.getDatatype().getShortForm()
                    + "/" + dc.getValue();
            conversionMapping.putIfAbsent(fakeIRI, dc);
            return new ObjectConstant(fakeIRI);
        }
        if (t instanceof Variable && t.getType() == Term.Type.DATA){
            Variable dataVar = (Variable) t;
            String name = dataVar.getName();
            conversionMapping.putIfAbsent(name, dataVar);
            Variable newV = new Variable(name);
            newV.setType(Term.Type.OBJECT);
            return newV;
        }
        return t; // already OBJECT variable or constant, leave unchanged
    }

    //Takes in input a TGD
    public OWLAxiom toOWLAxiom() {
        OntologyConjunctiveQuery head = getHead();
        if (headContainsRole() && head.getQuantifiedVariables().isEmpty()){ //role inclusion
            if(head.getOntologyPredicateAtoms().iterator().next().getType().equals(OntologyPredicateAtom.Type.ROLE)){
                return turnToSubObjectPropertyAxiom();
            }
            else{
                return turnToSubDataPropertyAxiom();
            }
        }
        else{ //class inclusion
            return turnToSubClassOfAxiom();
        }
    }

    private OWLSubObjectPropertyOfAxiom turnToSubObjectPropertyAxiom() {
        OWLDataFactory dataFactory = OWLManager.getOWLDataFactory();
        OntologyPredicateAtom bodyPredicate = getBody().getOntologyPredicateAtoms().iterator().next();
        OntologyPredicateAtom headPredicate = getHead().getOntologyPredicateAtoms().iterator().next();
        List<Term> bodyTerms = unbindList(bodyPredicate.getTerms());
        List<Term> headTerms = unbindList(headPredicate.getTerms());
        OWLObjectProperty bodyProperty = dataFactory.getOWLObjectProperty(IRI.create(bodyPredicate.getPredicateIRI()));
        OWLObjectProperty headProperty = dataFactory.getOWLObjectProperty(IRI.create(headPredicate.getPredicateIRI()));
        if(bodyTerms.equals(headTerms)){ //R ISA S
            return new OWLSubObjectPropertyOfAxiomImpl(bodyProperty, headProperty, new HashSet<>());
        }
        else{ //R ISA S-
            OWLObjectPropertyExpression superProperty = new OWLObjectInverseOfImpl(headProperty);
            return new OWLSubObjectPropertyOfAxiomImpl(bodyProperty, superProperty, new HashSet<>());
        }
    }

    private OWLSubDataPropertyOfAxiom turnToSubDataPropertyAxiom() {
        OWLDataFactory dataFactory = OWLManager.getOWLDataFactory();
        OntologyPredicateAtom bodyPredicate = getBody().getOntologyPredicateAtoms().iterator().next();
        OntologyPredicateAtom headPredicate = getHead().getOntologyPredicateAtoms().iterator().next();
        OWLDataProperty bodyProperty = dataFactory.getOWLDataProperty(IRI.create(bodyPredicate.getPredicateIRI()));
        OWLDataProperty headProperty = dataFactory.getOWLDataProperty(IRI.create(headPredicate.getPredicateIRI()));
        //R ISA S (R IS S- does not exist for data properties)
        return new OWLSubDataPropertyOfAxiomImpl(bodyProperty, headProperty, new HashSet<>());
    }

    private OWLSubClassOfAxiom turnToSubClassOfAxiom() {
        OWLDataFactory dataFactory = OWLManager.getOWLDataFactory();
        OntologyPredicateAtom bodyPredicate = getBody().getOntologyPredicateAtoms().iterator().next();
        OntologyPredicateAtom headPredicate = getHead().getOntologyPredicateAtoms().iterator().next();
        List<Term> bodyTerms = unbindList(bodyPredicate.getTerms());
        List<Term> headTerms = unbindList(headPredicate.getTerms());
        if (bodyTerms.size() == 1 && headTerms.size() == 1){ //C(x) -> D(x)
            OWLClass subClass = dataFactory.getOWLClass(IRI.create(bodyPredicate.getPredicateIRI()));
            OWLClass superClass = dataFactory.getOWLClass(IRI.create(headPredicate.getPredicateIRI()));
            return new OWLSubClassOfAxiomImpl(subClass, superClass, new HashSet<>());
        }
        else if (bodyTerms.size() == 1 && headTerms.size() == 2 && bodyTerms.get(0).equals(headTerms.get(0))){ //C(x) -> \exists y R(x,y)
            OWLClass subClass = dataFactory.getOWLClass(IRI.create(bodyPredicate.getPredicateIRI()));
            OWLObjectProperty headRole = dataFactory.getOWLObjectProperty(IRI.create(headPredicate.getPredicateIRI()));
            OWLClassExpression superClass = new OWLObjectSomeValuesFromImpl(headRole, dataFactory.getOWLThing());
            return new OWLSubClassOfAxiomImpl(subClass, superClass, new HashSet<>());
        }
        else if (bodyTerms.size() == 1 && headTerms.size() == 2 && bodyTerms.get(0).equals(headTerms.get(1))){ //C(x) -> \exists y R(y,x)
            OWLClass subClass = dataFactory.getOWLClass(IRI.create(bodyPredicate.getPredicateIRI()));
            OWLObjectProperty headRole = dataFactory.getOWLObjectProperty(IRI.create(headPredicate.getPredicateIRI()));
            OWLObjectPropertyExpression inverseOfHeadRole = headRole.getInverseProperty();
            OWLClassExpression superClass = new OWLObjectSomeValuesFromImpl(inverseOfHeadRole, dataFactory.getOWLThing());
            return new OWLSubClassOfAxiomImpl(subClass, superClass, new HashSet<>());
        }
        else if (bodyTerms.size() == 2 && headTerms.size() == 1 && headTerms.get(0).equals(bodyTerms.get(0))){ //\exists y R(x,y) -> C(x)
            OWLClass superClass = dataFactory.getOWLClass(IRI.create(headPredicate.getPredicateIRI()));
            OWLObjectProperty bodyRole = dataFactory.getOWLObjectProperty(IRI.create(bodyPredicate.getPredicateIRI()));
            OWLClassExpression subClass = new OWLObjectSomeValuesFromImpl(bodyRole, dataFactory.getOWLThing());
            return new OWLSubClassOfAxiomImpl(subClass, superClass, new HashSet<>());
        }
        else if (bodyTerms.size() == 2 && headTerms.size() == 1 && headTerms.get(0).equals(bodyTerms.get(1))){ //\exists y R(y,x) -> C(x)
            OWLClass superClass = dataFactory.getOWLClass(IRI.create(headPredicate.getPredicateIRI()));
            OWLObjectProperty bodyRole = dataFactory.getOWLObjectProperty(IRI.create(bodyPredicate.getPredicateIRI()));
            OWLObjectPropertyExpression inverseOfBodyRole = bodyRole.getInverseProperty();
            OWLClassExpression subClass = new OWLObjectSomeValuesFromImpl(inverseOfBodyRole, dataFactory.getOWLThing());
            return new OWLSubClassOfAxiomImpl(subClass, superClass, new HashSet<>());
        }
        ArrayList<Variable> uqvs = getUniversallyQuantifiedVariables();
        Variable uqv = new Variable("Temp");
        for (Variable v : uqvs){
            uqv = v;
        }
        OWLObjectProperty bodyRole = dataFactory.getOWLObjectProperty(IRI.create(bodyPredicate.getPredicateIRI()));
        OWLObjectProperty headRole = dataFactory.getOWLObjectProperty(IRI.create(headPredicate.getPredicateIRI()));
        OWLClassExpressionImpl subClass;
        OWLClassExpressionImpl superClass;
        if (uqv.equals(bodyTerms.get(0))){
            subClass = new OWLObjectSomeValuesFromImpl(bodyRole, dataFactory.getOWLThing());
        }
        else{
            OWLObjectPropertyExpression inverseOfBodyRole = bodyRole.getInverseProperty();
            subClass = new OWLObjectSomeValuesFromImpl(inverseOfBodyRole, dataFactory.getOWLThing());
        }
        if (uqv.equals(headTerms.get(0))){
            superClass = new OWLObjectSomeValuesFromImpl(headRole, dataFactory.getOWLThing());
        }
        else{
            OWLObjectPropertyExpression inverseOfHeadRole = headRole.getInverseProperty();
            superClass = new OWLObjectSomeValuesFromImpl(inverseOfHeadRole, dataFactory.getOWLThing());
        }
        return new OWLSubClassOfAxiomImpl(subClass, superClass, new HashSet<>());
    }

    private Boolean headContainsRole(){
        Set<? extends PredicateAtom> headPredicates = getHead().getPredicateAtoms();
        for (PredicateAtom predicate : headPredicates) {
            if (predicate.getTerms().size() > 1){
                return true;
            }
        }
        return false;
    }

    public EpistemicDependency removePredicateFromBody(String predicateName) throws Term.TermTypeException {
        return new EpistemicDependency(getBody().removePredicate(predicateName), getHead(), getUniversallyQuantifiedVariables());
    }

    public boolean isDenial() {
        if(getHead().containsOnlyFalse()) return true;
        return false;
    }

    @Override
    public EpistemicDependency clone() {
        try {
            super.clone();
        } catch (CloneNotSupportedException e) {
            throw new RuntimeException(e);
        }
        OntologyConjunctiveQuery head = getHead();
        OntologyConjunctiveQuery body = getBody();
        ArrayList<Variable> universallyQuantifiedVariables = getUniversallyQuantifiedVariables();
        return new EpistemicDependency(body, head, universallyQuantifiedVariables);
    }

    public int hashCode(){
        return toString().hashCode();
    }

    public boolean equals(Object o){
        //return super.equals(o);
        if (this == o) return true;
        if(!(o instanceof EpistemicDependency)){ return false;}
        EpistemicDependency o2 = (EpistemicDependency) o;
        return this.toString().equals(o2.toString());

    }

    public EpistemicDependency changeAllVariablesNames(String prefix) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        HashMap<Variable, Term> dict = new HashMap<>();
        if(prefix != null) {
            int i = 0;
            for (Variable v : getVariables()) {
                dict.put(v,new Variable(prefix + i));
                i++;
            }
        }
        else{
            Set<String> alphabet = new HashSet<>();
            for (char letter = 'a'; letter <= 'z'; letter++) {
                String s = "" + letter;
                alphabet.add(s);
            }
            Set<String> reservedNames = new HashSet<>();
            for (Variable v : getVariables()) {
                dict.put(v, Formula.getFreshVariable(alphabet, reservedNames, true));
            }
        }
        Substitution s = new Substitution(dict);
        return s.applyToED(this);
    }

    private ArrayList<Variable> getVariables() {
        ArrayList<Variable> res = new ArrayList<>();
        res.addAll(getUniversallyQuantifiedVariables());
        res.addAll(getExistentialVariables());
        return res;
    }

    public EpistemicDependency changeFreeVariablesNames(String prefix) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        ArrayList<Variable> newNames = new ArrayList<>();
        if(prefix != null) {
            for (int i = 0; i < getUniversallyQuantifiedVariables().size(); i++) {
                newNames.add(new Variable(prefix + i));
            }
        }
        else{
            Set<String> alphabet = new HashSet<>();
            for (char letter = 'a'; letter <= 'z'; letter++) {
                String s = "" + letter;
                alphabet.add(s);
            }
            Set<String> reservedNames = new HashSet<>();
            for (Variable v : getExistentialVariables()){
                reservedNames.add(v.getName());
            }
            for (int i = 0; i < getUniversallyQuantifiedVariables().size(); i++) {
                newNames.add(Formula.getFreshVariable(alphabet, reservedNames, true));
            }
        }
        return changeFreeVariablesNames(newNames);
    }

    private ArrayList<Variable> getExistentialVariables() {
        ArrayList<Variable> res = new ArrayList<>();
        res.addAll(getBody().getQuantifiedVariables());
        res.addAll(getHead().getQuantifiedVariables());
        return res;
    }

    private EpistemicDependency changeFreeVariablesNames(ArrayList<Variable> newNames) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        OntologyConjunctiveQuery newBody = getBody().changeFreeVariablesNames(newNames);
        OntologyConjunctiveQuery newHead = getHead().changeFreeVariablesNames(newNames);
        return new EpistemicDependency(newBody, newHead, newNames);
    }

    public String toString(){
        return "UQV: " + getUniversallyQuantifiedVariables().toString() + " BODY: " + this.body.toString() + " HEAD: " + getHead().toString();
    }

    public boolean isEquivalentTo(EpistemicDependency ed) {
        if (ed == null){return false;}
        int numberOfUQV = getUniversallyQuantifiedVariables().size();
        if (numberOfUQV != ed.getUniversallyQuantifiedVariables().size()) return false;
        ArrayList<Variable> newNames = new ArrayList<>();
        for (int i = 0; i < numberOfUQV; i++){
            newNames.add(new Variable("free" + i));
        }

        EpistemicDependency thatED;
        EpistemicDependency thisCopy;
        try {
            EpistemicDependency thisED = changeAllVariablesNames("this");
            thatED = ed.changeAllVariablesNames("that");
            thisCopy = thisED.changeFreeVariablesNames(newNames);
        } catch (Term.TermTypeException e) {
            throw new RuntimeException(e);
        } catch (PredicateAtom.PredicateArityException e) {
            throw new RuntimeException(e);
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }

        List<List<Variable>> newNamesPermutations = Utils.permutations(newNames);
        for (List<Variable> p : newNamesPermutations){
            ArrayList<Variable> permutation = new ArrayList<>();
            for (Variable v : p) permutation.add(v);
            EpistemicDependency thatCopy = null;
            try {
                thatCopy = thatED.changeFreeVariablesNames(permutation);
            } catch (Term.TermTypeException e) {
                throw new RuntimeException(e);
            } catch (PredicateAtom.PredicateArityException e) {
                throw new RuntimeException(e);
            } catch (URISyntaxException e) {
                throw new RuntimeException(e);
            }

            FlatConjunction thisBody = thisCopy.getBody().getBodyAsFlatConjunction();
            thisBody.unbindVariables();
            FlatConjunction thatBody = thatCopy.getBody().getBodyAsFlatConjunction();
            thatBody.unbindVariables();
            FlatConjunction thisHead = thisCopy.getHead().getBodyAsFlatConjunction();
            thisHead.unbindVariables();
            FlatConjunction thatHead = thatCopy.getHead().getBodyAsFlatConjunction();
            thatHead.unbindVariables();
            ArrayList<FlatConjunction> thisArray = new ArrayList<>();
            thisArray.add(thisBody);
            thisArray.add(thisHead);
            ArrayList<FlatConjunction> thatArray = new ArrayList<>();
            thatArray.add(thatBody);
            thatArray.add(thatHead);
            if (FlatConjunction.impliesUnderSomeSubstitution(thisArray, thatArray) &&
                    FlatConjunction.impliesUnderSomeSubstitution(thatArray, thisArray)){
                return true;
            }
        }
        return false;
    }
}
