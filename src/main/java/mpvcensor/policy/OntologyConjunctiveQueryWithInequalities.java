package mpvcensor.policy;

import jdk.dynalink.linker.ConversionComparator;
import mpvcensor.fol.*;

import java.net.URISyntaxException;
import java.util.*;
import java.util.stream.Collectors;

//nuova classe OntologyConjuctiveQueryWithInequalities (atoms, inequalities, freeVariables)
public class OntologyConjunctiveQueryWithInequalities extends OntologyConjunctiveQuery{
    private final Set<ComparisonAtom> comparisonAtoms;

    public OntologyConjunctiveQueryWithInequalities(Collection<? extends Atom> atoms, List<Variable> freeVariables, Set<ComparisonAtom> comparisonAtoms) throws Term.TermTypeException {
        super(atoms, freeVariables);
        this.comparisonAtoms = comparisonAtoms;

    }

    public OntologyConjunctiveQuery getOntologyCQ() throws Term.TermTypeException {
        return new OntologyConjunctiveQuery(this.getAtoms(), this.getFreeVariables());
    }

    public Set<ComparisonAtom> getComparisonAtoms(){
        return this.comparisonAtoms;
    }

    @Override
    public OntologyConjunctiveQueryWithInequalities changeFreeVariablesNames(String prefix) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        ArrayList<Variable> newNames = new ArrayList<>();
        int i=0;
        for(Variable v: getFreeVariables()){
            newNames.add(new Variable(prefix+i));
            i++;
        }

        Map<Variable, Term> map = new HashMap();
        i=0;
        for(Variable v: getFreeVariables()){
            v.unbind();
            map.put(v, newNames.get(i));
            i++;
        }

        Substitution s = new Substitution(map);
        // predicate atoms
        Set<OntologyPredicateAtom> newOntologyPredicateAtoms = s.applyToSetOfOntologyPredicateAtoms(getAllPredicateAtoms());
        // comparison atoms
        Set<ComparisonAtom> newComparisonAtoms = s.applyToComparisonAtoms(getComparisonAtoms());

        return new OntologyConjunctiveQueryWithInequalities(newOntologyPredicateAtoms, new ArrayList<>(newNames), newComparisonAtoms);

    }

    @Override
    public OntologyConjunctiveQueryWithInequalities changeFreeVariablesNames(ArrayList<Variable> newFreeVars) throws Term.TermTypeException, PredicateAtom.PredicateArityException, URISyntaxException {
        if(containsOnlyFalse()) {
            Set<Atom> arg1 = new HashSet<>();
            arg1.add(new False());
            return new OntologyConjunctiveQueryWithInequalities(arg1, newFreeVars, new HashSet<>());
        }
        Set<String> alphabet = new HashSet<>();
        for (char letter = 'a'; letter <= 'z'; letter++) {
            String s = "" + letter;
            alphabet.add(s);
        }
        Set<String> reservedNames = new HashSet<>();
        for (Variable v : getQuantifiedVariables()){
            reservedNames.add(v.getName());
        }
        // avoid clashes between quantified and free vars
        for (Variable qv : getQuantifiedVariables()){
            for (Variable fv : newFreeVars){
                if (qv.getName().equals(fv.getName())){
                    Variable newqv = Formula.getFreshVariable(alphabet,reservedNames,true);
                    newqv.bindToQuery(this);
                    qv.bindToQuery(this);
                    this.replaceVariable(qv, newqv);
                }
            }
        }
        Map<Variable, Term> map = new HashMap<>();
        int i = 0;
        for (Variable v : getFreeVariables()){
            v.unbind();
            map.put(v,newFreeVars.get(i));
            i = i+1;
        }
        Substitution s = new Substitution(map);
        // substitution for predicate atoms
        Set<OntologyPredicateAtom> newOntologyPredicateAtoms = s.applyToSetOfOntologyPredicateAtoms(getAllPredicateAtoms());
        // substitution for comparison atoms
        Set<ComparisonAtom> newComparisonAtoms = s.applyToComparisonAtoms(getComparisonAtoms());
        return new OntologyConjunctiveQueryWithInequalities(newOntologyPredicateAtoms, newFreeVars, newComparisonAtoms);
    }

    @Override
    public OntologyConjunctiveQueryWithInequalities removePredicate(String predicateName) throws Term.TermTypeException {
        Set<PredicateAtom> newPredicates = new HashSet<>();
        for (PredicateAtom predicate : getPredicateAtoms()){
            if (!predicate.getPredicateName().equals(predicateName)){
                newPredicates.add(predicate);
            }
        }
        return new OntologyConjunctiveQueryWithInequalities(newPredicates, getFreeVariables(), getComparisonAtoms());
    }

    @Override
    public Formula toFormula(){
        // transform predicate atoms
        Set<Formula> allFormulas = new HashSet<>();
        for (PredicateAtom a: getPredicateAtoms()){
            a.unbindVariables();
            allFormulas.add(a);
        }
        // add comparison atoms to the Conjunction
        for(ComparisonAtom ca: getComparisonAtoms()){
            allFormulas.add(ca);
        }

        if (getQuantifiedVariables().isEmpty()){
            return new Conjunction(allFormulas);
        }
        else{
            return new Exist(new Conjunction(allFormulas), getQuantifiedVariables());
        }
    }

    @Override
    public String toString(){
        // string containing the ontology conjunctive query without comparison atoms
        String base = super.toString();
        if(comparisonAtoms.isEmpty()){
            return base;
        }
        String comparisonString = comparisonAtoms.stream()
                .map(ComparisonAtom::toString)
                .collect(Collectors.joining(", "));

        //remove final point from the CQ if present
        if(base.endsWith(".")){
            base = base.substring(0, base.length() - 1);
        }
        return base + ", " + comparisonString + ".";
    }

    @Override
    public OntologyConjunctiveQueryWithInequalities clone(){
        Collection<Atom> atoms = super.clone().getAtoms();
        ArrayList<Variable> freeVariables = super.clone().getFreeVariables();
        atoms.forEach(Formula::unbindVariables);
        Set<ComparisonAtom> clonedComparisons = new HashSet<>(comparisonAtoms);
        try {
            return new OntologyConjunctiveQueryWithInequalities(atoms, freeVariables, clonedComparisons);
        } catch (Term.TermTypeException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public boolean equals(Object o){
        if (this == o) return true;
        if (!(o instanceof OntologyConjunctiveQueryWithInequalities)) return false;
        if (! super.equals(o)) return false;
        OntologyConjunctiveQueryWithInequalities o2 = (OntologyConjunctiveQueryWithInequalities) o;
        return Objects.equals(this.comparisonAtoms, o2.comparisonAtoms);
    }

    @Override
    public int hashCode(){
        return Objects.hash(super.hashCode(), comparisonAtoms);
    }


}
