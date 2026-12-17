package mpvcensor.fol;

import org.jetbrains.annotations.NotNull;

import java.util.List;

public class GreaterThanOrEqualAtom extends InequalityAtom {
	
	public GreaterThanOrEqualAtom(@NotNull Term left, @NotNull Term right) {
		super(left, right, ">=", false);
	}
	
	@Override
	public boolean isTautology() {
		return this.negate().isContradiction();
	}
	
	@Override
	public boolean isContradiction() {
		return this.negate().isTautology();
	}
	
	@Override
	public LessThanAtom negate() {
		return new LessThanAtom(this.left, this.right);
	}

	@Override
	public ComparisonAtom cloneWithTerms(List<Term> newTerms) {
		return new GreaterThanOrEqualAtom(newTerms.get(0), newTerms.get(1));
	}

	@Override
	public GreaterThanOrEqualAtom clone() {
		return (GreaterThanOrEqualAtom) super.clone();
	}
}
