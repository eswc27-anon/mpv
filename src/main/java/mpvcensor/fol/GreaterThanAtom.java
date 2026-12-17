package mpvcensor.fol;

import org.jetbrains.annotations.NotNull;

import java.util.List;

public class GreaterThanAtom extends InequalityAtom {
	
	public GreaterThanAtom(@NotNull Term left, @NotNull Term right) {
		super(left, right, ">", false);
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
	public LessThanOrEqualAtom negate() {
		return new LessThanOrEqualAtom(this.left, this.right);
	}

	@Override
	public ComparisonAtom cloneWithTerms(List<Term> newTerms) {
		return new GreaterThanAtom(newTerms.get(0), newTerms.get(1));
	}

	@Override
	public GreaterThanAtom clone() {
		return (GreaterThanAtom) super.clone();
	}
}
