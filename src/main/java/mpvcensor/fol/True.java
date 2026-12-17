package mpvcensor.fol;

import mpvcensor.policy.ConjunctiveQuery;

import org.jetbrains.annotations.NotNull;
import java.util.*;

public class True extends Atom {
	
	private static final True emptySet = new True( );
	
	public True() { }
	
	public static True getInstance( ) {
		return emptySet;
	}
	
	@Override
	public boolean isTautology() {
		return true;
	}
	
	@Override
	public boolean isContradiction() {
		return false;
	}
	
	@Override
	public False negate() {
		return False.getInstance();
	}
	
	@Override
	public Set<Term> getTerms() {
		return Collections.emptySet();
	}
	
	@Override
	public Set<Variable> getVariables() {
		return Collections.emptySet();
	}
	
	@Override
	public boolean hasVariable(Variable var) {
		return false;
	}
	
	@Override
	public boolean replaceVariable(Variable oldVar, Term newTerm) {
		return false;
	}
	
	@Override
	public void bindVariablesToQuery(ConjunctiveQuery cq) { }
	
	@Override
	public void unbindVariables() { }
	
	/**
	 * This method overrides the {@link Object#hashCode()} one.<br>
	 * Notice that, since this is a singleton class, the hashcode for its instances is unique.
	 */
	@Override
	public int hashCode() {
		return System.identityHashCode(this);
	}
	
	@Override
	public boolean equals(Object o) {
		return o instanceof True;
	}
	
	@Override
	public String toString() {
		return "TRUE";
	}
	
	@Override
	public True clone() {
		return getInstance();
	}
	
	
	/*===================*
	 * AUXILIARY METHODS *
	 *===================*/
	
	@Override
	protected void replaceVariablesNoChain(Map<Variable, ? extends Term> substitution) {
		// do nothing
	}
	
	@Override
	protected void explicitVariablesAux(@NotNull Set<String> alphabet, @NotNull Set<String> reservedNames) {
		return;
	}
}