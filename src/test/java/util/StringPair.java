package util;

public class StringPair {
	private final String left;
	private final String right;
	
	public StringPair(String left, String right) {
		assert left != null;
		assert right != null;
		
		this.left = left;
		this.right = right;
	}
	
	public String getLeft() { return left; }
	public String getRight() { return right; }
	
	@Override
	public int hashCode() { return left.hashCode() ^ right.hashCode(); }
	
	@Override
	public boolean equals(Object o) {
		if (!(o instanceof StringPair)) return false;
		StringPair pairo = (StringPair) o;
		return this.left.equals(pairo.getLeft()) &&
				this.right.equals(pairo.getRight());
	}
	
}