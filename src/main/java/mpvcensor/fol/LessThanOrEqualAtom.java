package mpvcensor.fol;

import org.jetbrains.annotations.NotNull;

import java.util.List;

public class LessThanOrEqualAtom extends InequalityAtom {
	
	public LessThanOrEqualAtom(@NotNull Term left, @NotNull Term right) {
		super(left, right, "<=", false);
	}
	
	@Override
	public boolean isTautology() {
		if (!(left instanceof DataConstant)) return false;
		if (!(right instanceof DataConstant)) return false;

		DataConstant leftc = (DataConstant) left;
		DataConstant rightc = (DataConstant) right;
		if (leftc.getDatatype() == Datatype.XSD_INTEGER  && rightc.getDatatype() == Datatype.XSD_INTEGER){
			int leftVal = Integer.parseInt(((DataConstant) left).getValue());
			int rightVal = Integer.parseInt(((DataConstant) right).getValue());

			if (leftVal <= rightVal) {
				return true;
			}
		}
		return false;
	}
	
	@Override
	public boolean isContradiction() {
		if (!(left instanceof DataConstant)) return false;
		if (!(right instanceof DataConstant)) return false;

		DataConstant leftc = (DataConstant) left;
		DataConstant rightc = (DataConstant) right;
		if (leftc.getDatatype() == Datatype.XSD_INTEGER  && rightc.getDatatype() == Datatype.XSD_INTEGER){
			int leftVal = Integer.parseInt(leftc.getValue());
			int rightVal = Integer.parseInt(rightc.getValue());
			if (leftVal > rightVal) {
				return true;
			}
		}
		return false;
	}
	
	@Override
	public GreaterThanAtom negate() {
		return new GreaterThanAtom(this.left, this.right);
	}

	@Override
	public ComparisonAtom cloneWithTerms(List<Term> newTerms) {
		return new LessThanOrEqualAtom(newTerms.get(0), newTerms.get(1));
	}

	@Override
	public LessThanOrEqualAtom clone() {
		return (LessThanOrEqualAtom) super.clone();
	}
}
